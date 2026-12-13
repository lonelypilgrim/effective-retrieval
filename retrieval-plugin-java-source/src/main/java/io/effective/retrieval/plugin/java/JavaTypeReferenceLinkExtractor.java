package io.effective.retrieval.plugin.java;

import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.ImportDeclaration;
import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.body.AnnotationMemberDeclaration;
import com.github.javaparser.ast.body.BodyDeclaration;
import com.github.javaparser.ast.body.CallableDeclaration;
import com.github.javaparser.ast.body.ConstructorDeclaration;
import com.github.javaparser.ast.body.EnumConstantDeclaration;
import com.github.javaparser.ast.body.FieldDeclaration;
import com.github.javaparser.ast.body.MethodDeclaration;
import com.github.javaparser.ast.body.Parameter;
import com.github.javaparser.ast.body.RecordDeclaration;
import com.github.javaparser.ast.body.TypeDeclaration;
import com.github.javaparser.ast.body.VariableDeclarator;
import com.github.javaparser.ast.expr.LambdaExpr;
import com.github.javaparser.ast.expr.ObjectCreationExpr;
import com.github.javaparser.ast.expr.TypePatternExpr;
import com.github.javaparser.ast.nodeTypes.NodeWithTypeParameters;
import com.github.javaparser.ast.stmt.LocalClassDeclarationStmt;
import com.github.javaparser.ast.stmt.LocalRecordDeclarationStmt;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.ArtifactIds;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.EvidencePrecision;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.LinkContext;
import io.effective.retrieval.core.api.plugin.LinkExtractor;
import io.effective.retrieval.core.api.plugin.LinkFacetFields;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Consumer;

/**
 * Feature 490: the {@code references_type} link — a type that writes the name of an in-repo type, aggregated to one
 * link per (source, target) with the site kinds as {@code sites}.
 *
 * <p>Feature 492 (research R1, R2): the source is the innermost named, non-local type declaring the site's member
 * (or the type itself, for header and initializer sites); the members that held the sites are the {@code members}
 * facet, and every non-import link is {@code defaultWalk: leaf}, so the unscoped reverse walk reports the dependent
 * type without expanding from it.
 *
 * <p>Resolution is {@link JavaCallResolver#resolveTypeTiered}, the calls resolver's own JLS tiers (FR-004), with two
 * refusals calls does not make: the project-wide simple-name fallback is never a link ({@code unresolved}), and
 * more than one candidate at the deciding tier is {@code ambiguous}. Off by default (FR-019): with the setting off
 * the extractor returns no links, records no keys and emits no diagnostic.
 */
final class JavaTypeReferenceLinkExtractor implements LinkExtractor {

    static final String LINK_TYPE = "references_type";
    static final String REASON = "java-source:" + LINK_TYPE;
    static final String COUNT = "count";
    static final String IMPORT_ONLY = "importOnly";
    static final String REFUSED = "java.references_type.refused";
    static final String OBSCURED = "java.references_type.obscured";
    static final String EXTRACTION_FAILURE = "java.references_type.extraction_failure";
    static final int SAMPLE_CAP = 10;

    private static final String PRODUCER = "java-source";
    private static final String DEFAULT_GENERATION = "graph-1";
    private static final int SNIPPET_CAP = 200;

    private final JavaSourceRootResolver rootResolver = new JavaSourceRootResolver();

    /** Bounded exactly when the calls extractor is: its closure covers every name this one resolves. */
    @Override
    public boolean boundedRelinkSafe(LinkContext context) {
        return !SymbolSolverActivation.resolve(context.projectProfile(), diagnostic -> { });
    }

    @Override
    public Set<String> boundedOwnedLinkTypes(LinkContext context) {
        return Set.of(LINK_TYPE);
    }

    @Override
    public List<Link> extract(LinkContext context) {
        ProjectProfile profile = context.projectProfile();
        // The calls extractor already reports a malformed value; reading it again here must not repeat that.
        if (!JavaSourceSettings.from(profile, diagnostic -> { }).referencesType()) {
            return List.of();
        }
        String generationId = profile.profileHash() == null || profile.profileHash().isBlank()
                ? DEFAULT_GENERATION : profile.profileHash();
        JavaSourceRootResolver.JavaSourceRootResolution roots = rootResolver.resolve(profile.projectRoot(), profile);
        Run run = new Run(context, generationId);
        io.effective.retrieval.javaparse.ParseService parseService =
                io.effective.retrieval.javaparse.ParseService.forRun(context);
        for (JavaSourceRootResolver.JavaSourceRoot root : roots.roots()) {
            for (Path file : javaFiles(root.path(), roots.projectRoot(), context)) {
                try {
                    io.effective.retrieval.javaparse.ParsedUnit parsed = parseService.parse(file);
                    // Too large or unparseable: the calls extractor reports it once; this one stays silent.
                    if (parsed.skippedTooLarge() || !parsed.success() || parsed.compilationUnit().isEmpty()) {
                        continue;
                    }
                    new FileRun(run, roots.projectRoot(), file, parsed.compilationUnit().get()).extract();
                } catch (IOException | RuntimeException ex) {
                    run.failed(JavaSourceRootResolver.relativize(roots.projectRoot(), file), ex);
                }
            }
        }
        run.emitDiagnostics();
        return run.links.values().stream().sorted(Comparator.comparing(Link::id)).toList();
    }

    private List<Path> javaFiles(Path root, Path projectRoot, LinkContext context) {
        if (!Files.exists(root)) {
            return List.of();
        }
        try (var stream = Files.walk(root)) {
            return stream.filter(Files::isRegularFile)
                    .filter(path -> path.toString().endsWith(".java"))
                    .filter(path -> !rootResolver.isGeneratedPath(root.relativize(path)))
                    .filter(path -> context.accepts(JavaSourceRootResolver.relativize(projectRoot, path)))
                    .sorted(Comparator.comparing(Path::toString))
                    .toList();
        } catch (IOException ex) {
            return List.of();
        }
    }

    /** Per-run state: the index, the emitted links and the refusal tallies. */
    private static final class Run {
        final LinkContext context;
        final String generationId;
        final JavaCallProjectIndex index;
        final JavaCallResolver resolver;
        final Set<String> artifactIds = new HashSet<>();
        /** Static member names per type: fields, enum constants and methods (research R4). */
        final Map<String, Set<String>> memberNames = new HashMap<>();
        final Map<String, Link> links = new LinkedHashMap<>();
        final Map<String, Integer> refused = new TreeMap<>(Map.of("ambiguous", 0, "external", 0, "unresolved", 0));
        final List<Map<String, Object>> refusedSamples = new ArrayList<>();
        int obscured;
        final List<Map<String, Object>> obscuredSamples = new ArrayList<>();
        int failures;
        final List<Map<String, Object>> failureSamples = new ArrayList<>();

        Run(LinkContext context, String generationId) {
            this.context = context;
            this.generationId = generationId;
            this.index = JavaCallProjectIndex.from(context.artifacts());
            this.resolver = new JavaCallResolver(index);
            for (Artifact artifact : context.artifacts()) {
                artifactIds.add(artifact.id());
                String kind = artifact.kind();
                if ("java.field".equals(kind) || "java.enum_constant".equals(kind) || "java.method".equals(kind)) {
                    String owner = JavaCallProjectIndex.containingTypeOf(artifact)
                            .orElseGet(() -> JavaCallProjectIndex.typeOfMember(artifact));
                    memberNames.computeIfAbsent(owner, ignored -> new HashSet<>())
                            .add(JavaCallProjectIndex.memberNameOf(artifact));
                }
            }
        }

        void refuse(String reason, String path, Node node, String name) {
            refused.merge(reason, 1, Integer::sum);
            if (refusedSamples.size() < SAMPLE_CAP) {
                refusedSamples.add(sample(path, node, name, reason));
            }
        }

        void obscured(String path, Node node, String name) {
            obscured++;
            if (obscuredSamples.size() < SAMPLE_CAP) {
                obscuredSamples.add(sample(path, node, name, "obscured"));
            }
        }

        /** A file whose extraction threw: its links and keys are lost, so the run must say so (diff gate). */
        void failed(String path, Exception ex) {
            failures++;
            if (failureSamples.size() < SAMPLE_CAP) {
                Map<String, Object> sample = new LinkedHashMap<>();
                sample.put("path", path);
                sample.put("error", ex.getClass().getSimpleName());
                failureSamples.add(sample);
            }
        }

        private static Map<String, Object> sample(String path, Node node, String name, String reason) {
            Map<String, Object> sample = new LinkedHashMap<>();
            sample.put("path", path);
            sample.put("line", node.getBegin().map(position -> position.line).orElse(0));
            sample.put("name", name);
            sample.put("reason", reason);
            return sample;
        }

        void emitDiagnostics() {
            int refusals = refused.values().stream().mapToInt(Integer::intValue).sum();
            if (refusals > 0) {
                Map<String, Object> details = new LinkedHashMap<>(refused);
                details.put("samples", List.copyOf(refusedSamples));
                context.emit(new Diagnostic(REFUSED, DiagnosticSeverity.INFO,
                        "references_type refused " + refusals + " type names (ambiguous, unresolved or external).",
                        List.of(), "", List.of(), "No action: a refused name is not linked, by design (FR-004).",
                        generationId, PRODUCER, details));
            }
            if (obscured > 0) {
                Map<String, Object> details = new LinkedHashMap<>();
                details.put("count", obscured);
                details.put("samples", List.copyOf(obscuredSamples));
                context.emit(new Diagnostic(OBSCURED, DiagnosticSeverity.INFO,
                        "references_type skipped " + obscured + " expression names a variable obscures (JLS 6.4.2).",
                        List.of(), "", List.of(), "No action: a variable in scope wins over a type (FR-005).",
                        generationId, PRODUCER, details));
            }
            if (failures > 0) {
                Map<String, Object> details = new LinkedHashMap<>();
                details.put("count", failures);
                details.put("samples", List.copyOf(failureSamples));
                context.emit(new Diagnostic(EXTRACTION_FAILURE, DiagnosticSeverity.WARN,
                        "references_type extraction failed for " + failures + " files; their type references are "
                                + "missing, so impact under-reports their dependents.",
                        List.of(), "", List.of(), "Report the sampled files: this is an extractor defect.",
                        generationId, PRODUCER, details));
            }
        }
    }

    /** Where a site attaches (FR-002) and the scope its name is read in. */
    private record Attribution(String sourceId, String typeId, List<String> memberIds, TypeDeclaration<?> owner,
            String ownerFqn, boolean header, String topFqn, Node scopeNode) {
    }

    /** One (source type, target) link being folded. */
    private static final class Fold {
        final String sourceId;
        final Artifact target;
        final TreeSet<String> sites = new TreeSet<>();
        /** Feature 492: the source's members holding a folded site, in artifact-id order. */
        final TreeSet<String> members = new TreeSet<>();
        int count;
        Confidence confidence = Confidence.INFERRED;
        int[] firstSite;
        String firstKind;
        int firstImportLine = -1;
        String firstImportKind;
        final Set<String> importsUsed = new TreeSet<>();

        Fold(String sourceId, Artifact target) {
            this.sourceId = sourceId;
            this.target = target;
        }

        void site(String kind, Node node, Confidence siteConfidence, List<String> memberIds) {
            members.addAll(memberIds);
            sites.add(kind);
            count++;
            if (siteConfidence == Confidence.EXACT) {
                confidence = Confidence.EXACT;
            }
            int line = node.getBegin().map(position -> position.line).orElse(Integer.MAX_VALUE);
            int column = node.getBegin().map(position -> position.column).orElse(Integer.MAX_VALUE);
            if (firstSite == null || line < firstSite[0] || line == firstSite[0] && column < firstSite[1]) {
                firstSite = new int[] {line, column};
                firstKind = kind;
            }
        }

        void importSite(String kind, int line, Confidence siteConfidence, String importKey, List<String> memberIds) {
            members.addAll(memberIds); // a static-import identifier's member, even when the import is folded already
            if (importKey != null && !importsUsed.add(importKey)) {
                return; // one import folds into one link once
            }
            sites.add(kind);
            count++;
            if (siteConfidence == Confidence.EXACT) {
                confidence = Confidence.EXACT;
            }
            if (firstImportLine < 0 || line < firstImportLine) {
                firstImportLine = line;
                firstImportKind = kind;
            }
        }
    }

    /** One compilation unit. */
    private static final class FileRun {
        private final Run run;
        private final Path file;
        private final CompilationUnit unit;
        private final String sourcePath;
        private final String packageName;
        private final JavaCallResolver.FileContext base;
        private final Set<String> keys = new TreeSet<>();
        private final Consumer<String> keySink = keys::add;
        private final Map<String, Fold> folds = new LinkedHashMap<>();
        /** Single-type import fqn → the fold keys of links that resolved a name through it. */
        private final Map<String, Set<String>> importUses = new HashMap<>();
        private final Map<Node, JavaVisibleVariables> variables = new IdentityHashMap<>();
        private List<String> lines;

        FileRun(Run run, Path projectRoot, Path file, CompilationUnit unit) {
            this.run = run;
            this.file = file;
            this.unit = unit;
            this.sourcePath = JavaCallEvidenceFactory.sourcePath(projectRoot, file);
            this.packageName = unit.getPackageDeclaration().map(declaration -> declaration.getName().asString())
                    .orElse("");
            this.base = JavaCallResolver.fileContext(packageName, unit.getImports());
        }

        void extract() {
            for (ImportDeclaration declaration : unit.getImports()) {
                importedType(declaration).ifPresent(type -> keySink.accept(JavaResolutionKeys.type(type)));
            }
            JavaTypeReferenceSites.Collected collected = JavaTypeReferenceSites.collect(unit);
            for (JavaTypeReferenceSites.TypeSite site : collected.types()) {
                typeSite(site);
            }
            for (JavaTypeReferenceSites.ChainSite chain : collected.chains()) {
                chainSite(chain);
            }
            for (ImportDeclaration declaration : unit.getImports()) {
                if (declaration.isStatic()) {
                    staticImport(declaration, collected.identifiers());
                } else if (!declaration.isAsterisk()) {
                    singleTypeImport(declaration);
                }
            }
            for (Fold fold : folds.values()) {
                Link link = link(fold);
                run.links.putIfAbsent(link.id(), link);
            }
            run.context.recordResolutionKeys(sourcePath, keys);
        }

        /** The type an import names: {@code p.T} for {@code p.T}, {@code p.T.m} and {@code p.T.*} (static). */
        private static Optional<String> importedType(ImportDeclaration declaration) {
            String name = declaration.getNameAsString();
            if (!declaration.isStatic()) {
                return declaration.isAsterisk() ? Optional.empty() : Optional.of(name);
            }
            if (declaration.isAsterisk()) {
                return Optional.of(name);
            }
            int dot = name.lastIndexOf('.');
            return dot <= 0 ? Optional.empty() : Optional.of(name.substring(0, dot));
        }

        private void typeSite(JavaTypeReferenceSites.TypeSite site) {
            Attribution at = attribute(site.node());
            if (at == null || typeVariable(site.name(), site.node())) {
                return;
            }
            JavaCallResolver.TypeResolution resolution = run.resolver.resolveTypeTiered(site.name(),
                    base.withEnclosingType(at.ownerFqn()), keySink, at.header());
            accept(at, site.kind(), site.node(), site.name(), resolution, true);
        }

        private void chainSite(JavaTypeReferenceSites.ChainSite chain) {
            Attribution at = attribute(chain.node());
            String head = chain.segments().getFirst();
            if (at == null || typeVariable(head, chain.node())) {
                return;
            }
            if (variablesAt(at).isVariable(head, keySink)) {
                // FR-005: a variable wins over a type. Counted only where a type of that name exists.
                if (!run.index.typesBySimpleName(head).isEmpty()) {
                    run.obscured(sourcePath, chain.node(), head);
                }
                return;
            }
            JavaCallResolver.FileContext scope = base.withEnclosingType(at.ownerFqn());
            for (int length = chain.maxTypePrefix(); length >= 1; length--) {
                String name = String.join(".", chain.segments().subList(0, length));
                // Feature 492 (US4): a header chain (a class annotation's argument) resolves like a header type site.
                JavaCallResolver.TypeResolution resolution = run.resolver.resolveTypeTiered(name, scope, keySink,
                        at.header());
                JavaCallResolver.Tier tier = resolution.tier();
                if (length > 1 && (tier == JavaCallResolver.Tier.NONE || tier == JavaCallResolver.Tier.FALLBACK)) {
                    continue; // not a type at this length: the next shorter prefix may be one
                }
                // An expression name no tier knows is a variable or a package this index cannot see, not a refusal.
                if (tier != JavaCallResolver.Tier.NONE) {
                    accept(at, JavaTypeReferenceSites.STATIC_MEMBER, chain.node(), name, resolution, false);
                }
                return;
            }
        }

        private void accept(Attribution at, String kind, Node node, String name,
                JavaCallResolver.TypeResolution resolution, boolean countUnresolved) {
            List<String> candidates = resolution.candidates();
            switch (resolution.tier()) {
                case NONE, FALLBACK -> {
                    if (resolution.tier() == JavaCallResolver.Tier.FALLBACK) {
                        run.refuse("unresolved", sourcePath, node, name);
                    } else if (countUnresolved) {
                        // A package-qualified name no tier knows names a type outside the index.
                        run.refuse(packageQualified(name) ? "external" : "unresolved", sourcePath, node, name);
                    }
                    return;
                }
                case JAVA_LANG, EXTERNAL -> {
                    run.refuse("external", sourcePath, node, name);
                    return;
                }
                default -> {
                    if (candidates.size() != 1) {
                        run.refuse("ambiguous", sourcePath, node, name);
                        return;
                    }
                }
            }
            String targetFqn = candidates.getFirst();
            if (selfReference(at.topFqn(), targetFqn)) {
                return;
            }
            Optional<Artifact> target = run.index.type(targetFqn);
            if (target.isEmpty()) {
                return;
            }
            Confidence confidence = resolution.tier() == JavaCallResolver.Tier.ON_DEMAND
                    ? Confidence.INFERRED : Confidence.EXACT;
            String foldKey = fold(at.typeId(), target.get()).sourceId + "\u0000" + target.get().id();
            folds.get(foldKey).site(kind, node, confidence, at.memberIds());
            if (resolution.tier() == JavaCallResolver.Tier.SINGLE_IMPORT) {
                importUses.computeIfAbsent(targetFqn, ignored -> new HashSet<>()).add(foldKey);
            } else if (resolution.tier() == JavaCallResolver.Tier.PARTIAL && name.indexOf('.') > 0) {
                // Outer.Inner through `import p.Outer;` uses that import, though the link's target is Outer.Inner.
                String holder = name.substring(0, name.indexOf('.'));
                String imported = base.importsBySimpleName().get(holder);
                // Only when the head really resolved through the import, not an enclosing member type that
                // shadows it (FR-002: import-used folds into each link whose site resolved through the import).
                if (imported != null && targetFqn.startsWith(imported + ".")) {
                    importUses.computeIfAbsent(imported, ignored -> new HashSet<>()).add(foldKey);
                }
            }
        }

        private static boolean packageQualified(String name) {
            int dot = name.indexOf('.');
            return dot > 0 && Character.isLowerCase(name.charAt(0));
        }

        private Fold fold(String sourceId, Artifact target) {
            return folds.computeIfAbsent(sourceId + "\u0000" + target.id(), ignored -> new Fold(sourceId, target));
        }

        private static boolean selfReference(String topFqn, String targetFqn) {
            return targetFqn.equals(topFqn) || targetFqn.startsWith(topFqn + ".");
        }

        private void singleTypeImport(ImportDeclaration declaration) {
            String fqn = declaration.getNameAsString();
            Optional<Artifact> target = run.index.type(fqn);
            if (target.isEmpty()) {
                return; // an external import is no site
            }
            int line = declaration.getBegin().map(position -> position.line).orElse(0);
            Set<String> uses = importUses.get(fqn);
            if (uses != null) {
                for (String foldKey : uses) {
                    folds.get(foldKey).importSite(JavaTypeReferenceSites.IMPORT_USED, line, Confidence.EXACT, fqn,
                            List.of());
                }
                return;
            }
            unusedImport(target.get(), line, Confidence.EXACT);
        }

        /** FR-002: an unused import is attributed to every top-level type of the unit. */
        private void unusedImport(Artifact target, int line, Confidence confidence) {
            for (TypeDeclaration<?> top : unit.getTypes()) {
                String topFqn = JavaCallLinkExtractor.qualifiedTypeName(top, packageName);
                String sourceId = JavaCallLinkExtractor.typeArtifactId(top, topFqn);
                if (!run.artifactIds.contains(sourceId) || selfReference(topFqn, target.qualifiedName())) {
                    continue;
                }
                fold(sourceId, target).importSite(JavaTypeReferenceSites.IMPORT_UNUSED, line, confidence, null,
                        List.of());
            }
        }

        /** Research R4: per-identifier member probes; used iff a candidate identifier names a member. */
        private void staticImport(ImportDeclaration declaration, List<JavaTypeReferenceSites.Identifier> identifiers) {
            Optional<String> typeFqn = importedType(declaration);
            Optional<Artifact> target = typeFqn.flatMap(run.index::type);
            if (target.isEmpty() || unit.getTypes().stream().anyMatch(top -> selfReference(
                    JavaCallLinkExtractor.qualifiedTypeName(top, packageName), target.get().qualifiedName()))) {
                return;
            }
            String type = target.get().qualifiedName();
            String member = declaration.isAsterisk() ? null : declaration.getName().getIdentifier();
            if (member != null) {
                memberProbes(type, member);
            }
            Set<String> members = run.memberNames.getOrDefault(type, Set.of());
            int line = declaration.getBegin().map(position -> position.line).orElse(0);
            Confidence confidence = declaration.isAsterisk() ? Confidence.INFERRED : Confidence.EXACT;
            String importKey = "static " + declaration.getNameAsString() + (declaration.isAsterisk() ? ".*" : "");
            Set<String> probed = new HashSet<>();
            boolean used = false;
            for (JavaTypeReferenceSites.Identifier identifier : identifiers) {
                String name = identifier.name();
                if (member != null && !member.equals(name)) {
                    continue;
                }
                Attribution at = attribute(identifier.node());
                if (at == null || identifier.variable() && variablesAt(at).isVariable(name, keySink)) {
                    continue;
                }
                if (member == null && probed.add(name)) {
                    memberProbes(type, name);
                }
                if (member != null || members.contains(name)) {
                    used = true;
                    fold(at.typeId(), target.get()).importSite(JavaTypeReferenceSites.IMPORT_USED, line,
                            confidence, importKey, at.memberIds());
                }
            }
            if (!used) {
                unusedImport(target.get(), line, confidence);
            }
        }

        private void memberProbes(String type, String name) {
            keySink.accept(JavaResolutionKeys.fieldPresence(type, name));
            keySink.accept(JavaResolutionKeys.methodAllArity(type, name));
        }

        /** A simple name declared as a type variable in scope is not a type reference. */
        private static boolean typeVariable(String name, Node node) {
            if (name.indexOf('.') >= 0) {
                return false;
            }
            for (Node current = node; current != null; current = current.getParentNode().orElse(null)) {
                if (current instanceof NodeWithTypeParameters<?> generic && generic.getTypeParameters().stream()
                        .anyMatch(parameter -> parameter.getNameAsString().equals(name))) {
                    return true;
                }
            }
            return false;
        }

        /**
         * FR-002: the nearest enclosing declaration that is an indexed artifact. A site in a member of an anonymous
         * or local class does not source a link from that member (feature 492); it climbs to the enclosing member.
         */
        private Attribution attribute(Node site) {
            Node child = site;
            for (Node current = site.getParentNode().orElse(null); current != null;
                    child = current, current = current.getParentNode().orElse(null)) {
                if (current instanceof BodyDeclaration<?> member && !(current instanceof TypeDeclaration<?>)
                        && member.getParentNode().filter(parent -> parent instanceof ObjectCreationExpr).isPresent()) {
                    continue; // an anonymous class member
                }
                Optional<TypeDeclaration<?>> owner = ownerOf(current);
                if (owner.isEmpty()) {
                    continue;
                }
                String ownerFqn = JavaCallLinkExtractor.qualifiedTypeName(owner.get(), packageName);
                String id = memberId(current, child, owner.get(), ownerFqn);
                String typeId = JavaCallLinkExtractor.typeArtifactId(owner.get(), ownerFqn);
                if (id != null && run.artifactIds.contains(id) && run.artifactIds.contains(typeId)) {
                    boolean header = current == owner.get() && !(child instanceof BodyDeclaration<?>);
                    return new Attribution(id, typeId, memberIds(id, typeId, current, child, ownerFqn), owner.get(),
                            ownerFqn, header, topFqn(owner.get()), current);
                }
            }
            return null;
        }

        /**
         * Feature 492 (research R1): the members a site attributes to. None for a site of the type itself; every
         * variable of a field whose declared type (or modifiers and annotations) holds the site, since one written
         * name types them all; otherwise the attributed member alone.
         */
        private List<String> memberIds(String id, String typeId, Node node, Node child, String ownerFqn) {
            if (id.equals(typeId)) {
                return List.of();
            }
            FieldDeclaration field = null;
            if (node instanceof FieldDeclaration declaration && !(child instanceof VariableDeclarator)) {
                field = declaration;
            } else if (node instanceof VariableDeclarator variable && child == variable.getType()
                    && variable.getParentNode().orElse(null) instanceof FieldDeclaration declaration) {
                field = declaration;
            }
            if (field == null) {
                return List.of(id);
            }
            return field.getVariables().stream()
                    .map(variable -> ArtifactIds.javaField(ownerFqn, variable.getNameAsString()))
                    .filter(run.artifactIds::contains).toList();
        }

        /** The named, non-local type that declares {@code node} (itself, for a type declaration). */
        private static Optional<TypeDeclaration<?>> ownerOf(Node node) {
            Node candidate = node instanceof TypeDeclaration<?> ? node
                    : node instanceof Parameter && node.getParentNode().filter(p -> p instanceof RecordDeclaration)
                            .isPresent() ? node.getParentNode().get()
                    : node instanceof VariableDeclarator ? node.getParentNode().flatMap(Node::getParentNode).orElse(null)
                    : node.getParentNode().orElse(null);
            if (!(candidate instanceof TypeDeclaration<?> type)) {
                return Optional.empty();
            }
            Optional<Node> parent = type.getParentNode();
            if (parent.isPresent() && (parent.get() instanceof LocalClassDeclarationStmt
                    || parent.get() instanceof LocalRecordDeclarationStmt)) {
                return Optional.empty();
            }
            return Optional.of(type);
        }

        private static String memberId(Node node, Node child, TypeDeclaration<?> owner, String ownerFqn) {
            if (node instanceof TypeDeclaration<?> type) {
                return JavaCallLinkExtractor.typeArtifactId(type, ownerFqn);
            }
            if (node instanceof VariableDeclarator variable && node.getParentNode().orElse(null) instanceof FieldDeclaration) {
                return ArtifactIds.javaField(ownerFqn, variable.getNameAsString());
            }
            if (node instanceof FieldDeclaration field && !(child instanceof VariableDeclarator)) {
                return ArtifactIds.javaField(ownerFqn, field.getVariable(0).getNameAsString());
            }
            if (node instanceof Parameter component && owner instanceof RecordDeclaration) {
                return ArtifactIds.javaRecordComponent(ownerFqn, component.getNameAsString());
            }
            if (node instanceof MethodDeclaration method) {
                return ArtifactIds.javaMethod(ownerFqn, method.getNameAsString(), signature(method));
            }
            if (node instanceof ConstructorDeclaration constructor) {
                return ArtifactIds.javaConstructor(ownerFqn, signature(constructor));
            }
            if (node instanceof EnumConstantDeclaration constant) {
                return ArtifactIds.javaEnumConstant(ownerFqn, constant.getNameAsString());
            }
            if (node instanceof AnnotationMemberDeclaration member) {
                return ArtifactIds.javaAnnotationMember(ownerFqn, member.getNameAsString());
            }
            return null;
        }

        private static List<String> signature(CallableDeclaration<?> callable) {
            return callable.getParameters().stream().map(JavaCallLinkExtractor::parameterTypeForSignature).toList();
        }

        private String topFqn(TypeDeclaration<?> type) {
            TypeDeclaration<?> top = type;
            for (Node current = type; current != null; current = current.getParentNode().orElse(null)) {
                if (current instanceof TypeDeclaration<?> declaration) {
                    top = declaration;
                }
            }
            return JavaCallLinkExtractor.qualifiedTypeName(top, packageName);
        }

        /** The variables visible at a site, for FR-005: inherited and own fields, then the callable's names. */
        private JavaVisibleVariables variablesAt(Attribution at) {
            Node key = at.scopeNode();
            return variables.computeIfAbsent(key, ignored -> {
                JavaVisibleVariables visible = new JavaVisibleVariables(run.index);
                JavaCallLinkExtractor.seedInheritedFields(visible, at.ownerFqn(), run.resolver,
                        base.withEnclosingType(at.ownerFqn()), keySink);
                for (FieldDeclaration field : at.owner().getFields()) {
                    field.getVariables().forEach(variable -> visible.putDeclared(variable.getNameAsString(),
                            variable.getType().asString()));
                }
                Node body = key instanceof CallableDeclaration<?> || key instanceof LambdaExpr ? key
                        : key.findAncestor(CallableDeclaration.class).map(callable -> (Node) callable).orElse(key);
                if (!(body instanceof TypeDeclaration<?>)) {
                    body.findAll(Parameter.class).forEach(parameter -> visible.removeDeclared(parameter.getNameAsString()));
                    body.findAll(VariableDeclarator.class)
                            .forEach(variable -> visible.removeDeclared(variable.getNameAsString()));
                    body.findAll(TypePatternExpr.class)
                            .forEach(pattern -> visible.removeDeclared(pattern.getNameAsString()));
                }
                return visible;
            });
        }

        private Link link(Fold fold) {
            Map<String, Object> fields = new LinkedHashMap<>();
            fields.put(LinkFacetFields.SITES, List.copyOf(fold.sites));
            fields.put(COUNT, fold.count);
            boolean importOnly = fold.sites.equals(Set.of(JavaTypeReferenceSites.IMPORT_UNUSED));
            fields.put(IMPORT_ONLY, importOnly);
            fields.put(LinkFacetFields.MEMBERS, List.copyOf(fold.members));
            fields.put(LinkFacetFields.DEFAULT_WALK,
                    importOnly ? LinkFacetFields.DEFAULT_WALK_EXCLUDE : LinkFacetFields.DEFAULT_WALK_LEAF);
            int line = fold.firstSite != null ? fold.firstSite[0] : fold.firstImportLine;
            String kind = fold.firstSite != null ? fold.firstKind : fold.firstImportKind;
            Evidence evidence = new Evidence(PRODUCER, sourcePath, line, line, snippet(line), REASON + ":" + kind,
                    fold.confidence, EvidencePrecision.EXACT_RANGE);
            String id = fold.sourceId + ":" + LINK_TYPE + ":" + fold.target.id();
            return new Link(id, fold.sourceId, fold.target.id(), LINK_TYPE, fold.confidence, REASON, Map.copyOf(fields),
                    PRODUCER, run.generationId, List.of(evidence));
        }

        private String snippet(int line) {
            if (lines == null) {
                try {
                    lines = Files.readAllLines(file, StandardCharsets.UTF_8);
                } catch (IOException | RuntimeException ex) {
                    lines = List.of();
                }
            }
            if (line < 1 || line > lines.size()) {
                return LINK_TYPE;
            }
            String text = lines.get(line - 1).trim();
            return text.length() > SNIPPET_CAP ? text.substring(0, SNIPPET_CAP) : text;
        }
    }
}
