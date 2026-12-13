package io.effective.retrieval.plugin.annotationentrypoint;

import com.github.javaparser.JavaParser;
import com.github.javaparser.ParseResult;
import com.github.javaparser.ParserConfiguration;
import com.github.javaparser.Range;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration;
import com.github.javaparser.ast.body.MethodDeclaration;
import com.github.javaparser.ast.expr.AnnotationExpr;
import com.github.javaparser.ast.expr.ArrayInitializerExpr;
import com.github.javaparser.ast.expr.Expression;
import com.github.javaparser.ast.expr.MemberValuePair;
import com.github.javaparser.ast.expr.NormalAnnotationExpr;
import com.github.javaparser.ast.expr.SingleMemberAnnotationExpr;
import io.effective.retrieval.core.api.model.ArchitecturalRole;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.EvidencePrecision;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.model.ProjectProfileRootKinds;
import io.effective.retrieval.core.api.model.ProjectProfileRootResolver;
import io.effective.retrieval.core.api.plugin.ExtractionContext;
import io.effective.retrieval.javaparse.constant.FoldResult;
import io.effective.retrieval.javaparse.constant.JavaConstantTable;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Predicate;

/**
 * Feature 249 (D8, FR-010/FR-011/FR-013/FR-014, M-3) — the framework-agnostic annotation-entrypoint
 * extractor. Mirrors {@code SpringEndpointArtifactExtractor}'s AST detection
 * ({@code findAll(ClassOrInterfaceDeclaration)} → {@code getMethods()} → {@code getAnnotations()} →
 * {@code getName().getIdentifier()} simple-name match), but the trigger annotation set is read from the
 * project profile ({@link AnnotationEntrypointConfig}) — NO framework name is hardcoded.
 *
 * <p>Matching (FR-013, M-3): a method is minted as one {@code entrypoint.annotated} artifact if EITHER the
 * method carries a configured annotation (method-level) OR its enclosing TYPE carries a configured
 * class-level annotation AND the method is public (type-level; the Alfresco
 * {@code @EntityResource}(class)+{@code @WebApiDescription}(method) pattern). One artifact per matched
 * public method (the model stays method-centric for the {@code calls} walk). Matching is by SIMPLE name (a
 * configured FQN is reduced to its last {@code .}-segment); the evidence {@code reason} surfaces the matched
 * simple name and whether it matched method-level or type-level (M-2, since simple names collide across
 * packages). The artifact carries {@code architecturalRole=role.entry}, mapped {@code urlPatterns}/
 * {@code httpMethods} fields when {@code attributeMapping} resolves attribute values, and INFERRED
 * annotation-site evidence (1-based method range). Parse failures never crash extraction (try/catch).
 *
 * <p>Feature 517 (plan D8): a mapped attribute written as a constant folds through the run's shared constant
 * table to the value a literal would give; for an array every element must fold, then the first is kept. A
 * mapped attribute that does not fold stays absent and one {@code annotation-entrypoint.attribute_unresolved}
 * diagnostic names the operand. Attributes no {@code attributeMapping} entry names are never read.
 */
public class AnnotationEntrypointArtifactExtractor {

    static final String KIND = "entrypoint.annotated";
    static final String PRODUCER = "annotation-entrypoint";
    static final String DEFAULT_GENERATION = "artifacts-1";
    /** Feature 517 (D8): a mapped attribute that does not fold to a constant; the attribute is absent. */
    static final String ATTRIBUTE_UNRESOLVED = "annotation-entrypoint.attribute_unresolved";

    private static final JavaConstantTable.Folder WITHOUT_TABLE =
            (expression, declaringType, file) -> JavaConstantTable.foldWithoutTable(expression, "");

    private final ParserConfiguration parserConfiguration;
    private io.effective.retrieval.javaparse.ParseService parseService;
    // Feature 517: the run's constant folder and diagnostic sink, transient per extract call like the
    // ParseService above. The standalone path folds name-free values only.
    private JavaConstantTable.Folder constants = WITHOUT_TABLE;
    private Consumer<Diagnostic> sink = diagnostic -> { };

    public AnnotationEntrypointArtifactExtractor() {
        this(new ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17));
    }

    AnnotationEntrypointArtifactExtractor(ParserConfiguration parserConfiguration) {
        this.parserConfiguration = parserConfiguration;
    }

    public List<Artifact> extract(Path projectRoot, ProjectProfile profile, Predicate<String> accept,
            java.util.function.Consumer<io.effective.retrieval.core.api.model.Diagnostic> sink) {
        return extract(projectRoot, profile, accept, sink, null);
    }

    /**
     * Feature 517: the indexing path. Parsing goes through the run's ParseService, mapped attributes fold
     * through the run's shared constant table, and diagnostics go to {@code context}.
     */
    public List<Artifact> extract(Path projectRoot, ExtractionContext context) {
        this.constants = JavaConstantTable.folder(projectRoot, context);
        try {
            return extract(projectRoot, context.projectProfile(), context::accepts, context::emit,
                    io.effective.retrieval.javaparse.ParseService.forRun(context));
        } finally {
            this.constants = WITHOUT_TABLE;
        }
    }

    public List<Artifact> extract(Path projectRoot, ProjectProfile profile, Predicate<String> accept,
            java.util.function.Consumer<io.effective.retrieval.core.api.model.Diagnostic> sink,
            io.effective.retrieval.javaparse.ParseService parseService) {
        this.parseService = parseService;
        this.sink = sink == null ? diagnostic -> { } : sink;
        try {
            AnnotationEntrypointConfig config = AnnotationEntrypointConfig.fromSettings(
                    profile == null ? Map.of() : profile.pluginSettings(), sink);
            if (config.isEmpty()) {
                return List.of(); // FR-015: unconfigured → mint nothing, no error.
            }
            List<String> simpleNames = config.annotations().stream()
                    .map(AnnotationEntrypointArtifactExtractor::simpleName).toList();
            String generationId = generationId(profile);
            List<Artifact> result = new ArrayList<>();
            for (Path sourceRoot : sourceRoots(projectRoot, profile)) {
                for (Path file : javaFiles(sourceRoot, projectRoot, accept)) {
                    result.addAll(extractFile(projectRoot, file, generationId, config, simpleNames));
                }
            }
            return result.stream().sorted(Comparator.comparing(Artifact::id)).toList();
        } finally {
            this.parseService = null;
            this.sink = diagnostic -> { };
        }
    }

    private List<Artifact> extractFile(Path projectRoot, Path file, String generationId,
            AnnotationEntrypointConfig config, List<String> simpleNames) {
        try {
            // Feature 347 (FR-025a): BARE configured names. Prefixing with "@" would miss a
            // fully-qualified usage, which this extractor's own recogniser accepts.
            if (parseService != null && !io.effective.retrieval.javaparse.SourceNeedles.containsAny(file, parseService.parseMaxFileBytes(),
                    simpleNames.toArray(String[]::new))) {
                return List.of();
            }
            CompilationUnit unit;
            if (parseService != null) {
                io.effective.retrieval.javaparse.ParsedUnit parsed = parseService.parse(file);
                // Feature 347 (FR-010): a size refusal is not a parse failure. This extractor already
                // returns empty for BOTH, so the guard changes no behaviour here — it is written so a
                // reader (and the next person to add a diagnostic to this branch) sees that a refusal
                // is a distinct outcome the seam has already reported once.
                if (parsed.skippedTooLarge()) {
                    return List.of();
                }
                if (!parsed.success() || parsed.compilationUnit().isEmpty()) {
                    return List.of();
                }
                unit = parsed.compilationUnit().orElseThrow();
            } else {
                ParseResult<CompilationUnit> parsed = new JavaParser(parserConfiguration).parse(file);
                if (!parsed.isSuccessful() || parsed.getResult().isEmpty()) {
                    return List.of();
                }
                unit = parsed.getResult().orElseThrow();
            }
            return extractUnit(projectRoot, file, unit, generationId, config, simpleNames);
        } catch (IOException | RuntimeException ex) {
            // Unusual AST shapes / unreadable files must NOT crash extraction (mirror Spring I-3).
            return List.of();
        }
    }

    private List<Artifact> extractUnit(Path projectRoot, Path file, CompilationUnit unit, String generationId,
            AnnotationEntrypointConfig config, List<String> simpleNames) {
        String packageName = unit.getPackageDeclaration().map(d -> d.getName().asString()).orElse("");
        String relativePath = relativize(projectRoot, file);
        List<Artifact> artifacts = new ArrayList<>();
        for (ClassOrInterfaceDeclaration type : unit.findAll(ClassOrInterfaceDeclaration.class)) {
            if (type.isInterface() || type.isAnnotationDeclaration()) {
                continue;
            }
            String typeFqn = qualifiedName(type, packageName);
            AnnotationExpr typeAnnotation = firstMatch(type.getAnnotations(), simpleNames);
            for (MethodDeclaration method : type.getMethods()) {
                AnnotationExpr methodAnnotation = firstMatch(method.getAnnotations(), simpleNames);
                boolean methodLevel = methodAnnotation != null;
                boolean typeLevel = typeAnnotation != null && method.isPublic();
                if (!methodLevel && !typeLevel) {
                    continue;
                }
                AnnotationExpr primary = methodLevel ? methodAnnotation : typeAnnotation;
                artifacts.add(mint(typeFqn, method, primary, methodLevel, file, relativePath, generationId,
                        config));
            }
        }
        return artifacts;
    }

    private Artifact mint(String typeFqn, MethodDeclaration method, AnnotationExpr primary,
            boolean methodLevel, Path file, String relativePath, String generationId,
            AnnotationEntrypointConfig config) {
        String signature = methodSignature(method);
        String id = KIND + ":" + typeFqn + "#" + signature;
        String methodName = method.getNameAsString();
        Map<String, String> attributes = annotationAttributes(primary, config.attributeMapping().keySet(),
                new Site(id, file, relativePath, generationId));
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put(ArchitecturalRole.FIELD, ArchitecturalRole.ENTRY);
        fields.put("handlerType", typeFqn);
        fields.put("handlerMethod", methodName);
        List<String> urlPatterns = List.of();
        List<String> httpMethods = List.of();
        for (Map.Entry<String, String> mapping : config.attributeMapping().entrySet()) {
            String value = attributes.get(mapping.getKey());
            if (value == null) {
                continue;
            }
            String canonicalField = mapping.getValue();
            List<String> values = List.of(value);
            fields.put(canonicalField, values);
            if ("urlPatterns".equals(canonicalField)) {
                urlPatterns = values;
            } else if ("httpMethods".equals(canonicalField)) {
                httpMethods = values;
            }
        }
        String simple = primary.getName().getIdentifier();
        String reason = "matched annotation simple name `" + simple + "` "
                + (methodLevel ? "(method-level)" : "(type-level)");
        String name = urlPatterns.isEmpty() ? typeFqn + "#" + methodName : String.join(",", urlPatterns);
        String searchable = String.join(" ", id, name, String.join(" ", urlPatterns),
                String.join(" ", httpMethods), typeFqn, methodName);
        Evidence evidence = methodEvidence(method, relativePath, reason);
        String summary = "Annotation entrypoint " + (httpMethods.isEmpty() ? "" : String.join("|", httpMethods)
                + " ") + name + " (@" + simple + ")";
        return new Artifact(id, KIND, "root", name, typeFqn + "#" + signature, summary, searchable,
                relativePath + ":L" + lineOf(method), fields, PRODUCER, generationId, List.of(evidence));
    }

    private static AnnotationExpr firstMatch(List<AnnotationExpr> annotations, List<String> simpleNames) {
        for (AnnotationExpr annotation : annotations) {
            if (simpleNames.contains(annotation.getName().getIdentifier())) {
                return annotation;
            }
        }
        return null;
    }

    /** The artifact an attribute is read for, and where its annotation is written. */
    private record Site(String artifactId, Path file, String relativePath, String generationId) {
    }

    /**
     * Reads the string values of the {@code mapped} attributes keyed by attribute name (single-member →
     * {@code value}). Feature 517 (D8): values fold; an attribute that does not fold is absent and reported.
     */
    private Map<String, String> annotationAttributes(AnnotationExpr annotation, Set<String> mapped, Site site) {
        Map<String, String> attributes = new LinkedHashMap<>();
        if (annotation instanceof SingleMemberAnnotationExpr single) {
            if (mapped.contains("value")) {
                String value = firstStringValue(annotation, "value", single.getMemberValue(), site);
                if (value != null) {
                    attributes.put("value", value);
                }
            }
        } else if (annotation instanceof NormalAnnotationExpr normal) {
            for (MemberValuePair pair : normal.getPairs()) {
                String name = pair.getNameAsString();
                if (!mapped.contains(name)) {
                    continue;
                }
                String value = firstStringValue(annotation, name, pair.getValue(), site);
                if (value != null) {
                    attributes.put(name, value);
                }
            }
        }
        return attributes;
    }

    /**
     * The attribute's value: a single value folds; for an array, every element must fold (FR-002) and the
     * first is kept (FR-009, today's rule). An empty array has no value. A refusal returns null and is
     * reported once, naming the first operand that did not fold.
     */
    private String firstStringValue(AnnotationExpr annotation, String attribute, Expression expr, Site site) {
        List<Expression> elements = expr instanceof ArrayInitializerExpr array ? array.getValues() : List.of(expr);
        String first = null;
        for (Expression element : elements) {
            FoldResult folded = constants.fold(element, site.file()).requireText();
            if (!folded.folded()) {
                sink.accept(unresolved(annotation, attribute, expr, folded, site));
                return null;
            }
            if (first == null) {
                first = folded.text();
            }
        }
        return first;
    }

    private static Diagnostic unresolved(AnnotationExpr annotation, String attribute, Expression expr,
            FoldResult refusal, Site site) {
        String simple = annotation.getName().getIdentifier();
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("artifactId", site.artifactId());
        details.put("annotation", simple);
        details.put("attribute", attribute);
        details.put("expression", expr.toString());
        details.put("operand", refusal.operand());
        details.put("reason", refusal.outcome().reason());
        expr.getRange().ifPresent(range -> details.put("line", range.begin.line));
        return new Diagnostic(ATTRIBUTE_UNRESOLVED, DiagnosticSeverity.INFO,
                "@" + simple + "." + attribute + " of " + site.artifactId() + " is not a foldable constant: "
                        + expr + " (" + refusal.outcome().reason() + ": " + refusal.operand()
                        + "); the attribute is not published.",
                List.of(site.artifactId()), site.relativePath(), List.of(),
                "Write the value as a literal or a static final String constant declared in project source.",
                site.generationId(), PRODUCER, details);
    }

    private Evidence methodEvidence(MethodDeclaration method, String relativePath, String reason) {
        Optional<Range> range = method.getRange();
        if (range.isEmpty()) {
            return new Evidence(PRODUCER, relativePath, null, null, "", reason, Confidence.INFERRED,
                    EvidencePrecision.FILE_LEVEL);
        }
        return new Evidence(PRODUCER, relativePath, range.get().begin.line, range.get().end.line, "",
                reason, Confidence.INFERRED, EvidencePrecision.EXACT_RANGE);
    }

    private static int lineOf(MethodDeclaration method) {
        return method.getRange().map(r -> r.begin.line).orElse(1);
    }

    private List<Path> sourceRoots(Path projectRoot, ProjectProfile profile) {
        Path root = projectRoot.toAbsolutePath().normalize();
        List<ProjectProfileRootResolver.ResolvedRoot> configured = ProjectProfileRootResolver.resolve(profile,
                ProjectProfileRootKinds.JAVA_SOURCE,
                ProjectProfileRootKinds.JAVA_TEST,
                ProjectProfileRootKinds.GENERATED_SOURCE);
        List<Path> roots = new ArrayList<>();
        if (configured.isEmpty()) {
            Path fallback = root.resolve("src/main/java").normalize();
            if (Files.exists(fallback)) {
                roots.add(fallback);
            }
            return roots;
        }
        for (ProjectProfileRootResolver.ResolvedRoot resolved : configured) {
            Path sourceRoot = root.resolve(resolved.path()).normalize();
            if (sourceRoot.startsWith(root) && Files.exists(sourceRoot)) {
                roots.add(sourceRoot);
            }
        }
        return roots;
    }

    private List<Path> javaFiles(Path root, Path projectRoot, Predicate<String> accept) {
        if (!Files.exists(root)) {
            return List.of();
        }
        try (var stream = Files.walk(root)) {
            return stream.filter(p -> p.toString().endsWith(".java"))
                    .filter(p -> !p.toString().contains("/target/"))
                    .filter(p -> accept == null || accept.test(relativize(projectRoot, p)))
                    .sorted()
                    .toList();
        } catch (IOException ex) {
            return List.of();
        }
    }

    private static String simpleName(String configured) {
        int dot = configured.lastIndexOf('.');
        return dot < 0 ? configured : configured.substring(dot + 1);
    }

    private static String methodSignature(MethodDeclaration method) {
        StringBuilder sb = new StringBuilder(method.getNameAsString()).append('(');
        List<String> params = method.getParameters().stream().map(p -> p.getType().asString()).toList();
        sb.append(String.join(",", params));
        return sb.append(')').toString();
    }

    private static String qualifiedName(ClassOrInterfaceDeclaration type, String packageName) {
        List<String> names = new ArrayList<>();
        Node current = type;
        while (current instanceof ClassOrInterfaceDeclaration declaration) {
            names.add(0, declaration.getNameAsString());
            Optional<Node> parent = declaration.getParentNode();
            if (parent.isEmpty() || !(parent.get() instanceof ClassOrInterfaceDeclaration)) {
                break;
            }
            current = parent.get();
        }
        String joined = String.join(".", names);
        return packageName.isBlank() ? joined : packageName + "." + joined;
    }

    private static String relativize(Path projectRoot, Path file) {
        Path absoluteRoot = projectRoot.toAbsolutePath().normalize();
        Path absolutePath = file.toAbsolutePath().normalize();
        if (absolutePath.startsWith(absoluteRoot)) {
            return absoluteRoot.relativize(absolutePath).toString().replace('\\', '/');
        }
        return file.toString().replace('\\', '/');
    }

    private static String generationId(ProjectProfile profile) {
        return profile == null || profile.profileHash() == null || profile.profileHash().isBlank()
                ? DEFAULT_GENERATION : profile.profileHash();
    }
}
