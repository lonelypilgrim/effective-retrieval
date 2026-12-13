package io.effective.retrieval.plugin.jpa;

import com.github.javaparser.JavaParser;
import com.github.javaparser.ParserConfiguration;
import com.github.javaparser.ParseResult;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.body.AnnotationDeclaration;
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration;
import com.github.javaparser.ast.body.EnumDeclaration;
import com.github.javaparser.ast.body.RecordDeclaration;
import com.github.javaparser.ast.body.TypeDeclaration;
import com.github.javaparser.ast.expr.AnnotationExpr;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.ArtifactIds;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.model.ProjectProfileRootKinds;
import io.effective.retrieval.core.api.model.ProjectProfileRootResolver;
import io.effective.retrieval.core.api.plugin.ArtifactExtractor;
import io.effective.retrieval.core.api.plugin.ExtractionContext;
import io.effective.retrieval.core.api.plugin.sdk.PluginRootResolver;
import io.effective.retrieval.plugin.java.JavaTypeNames;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

public class JpaEntityExtractor implements ArtifactExtractor {
    static final String PRODUCER = JpaEvidenceFactory.PRODUCER;
    static final String DEFAULT_GENERATION = JpaEvidenceFactory.DEFAULT_GENERATION;

    private final ParserConfiguration parserConfiguration;
    // Feature 241 (T021): shared per-run ParseService, set in the SPI extract(projectRoot, context)
    // entry and cleared in its finally. Null on the standalone/test path (extract(projectRoot) and the
    // extractWithDiagnostics overloads), where the local JAVA_17 parser is used instead, preserving
    // fixed-level parse parity. Sequential coordinator loops make a transient per-run field safe.
    private transient io.effective.retrieval.javaparse.ParseService parseService;
    // Feature 517 (plan D6): string attributes fold through the run's constant table (null: name-free only).
    private transient io.effective.retrieval.javaparse.constant.JavaConstantTable.Folder constants;
    private final JpaColumnMetadataExtractor columnMetadataExtractor = new JpaColumnMetadataExtractor();

    /**
     * Feature 347 (FR-025a): byte-scan needles are BARE IDENTIFIERS, not {@code @Annotation}
     * spellings. The recogniser below matches an annotation's last name segment, so a
     * fully-qualified usage is recognised while containing no {@code @Name} substring; a needle set
     * spelled with the {@code @} would drop those files silently. Bare identifiers also cover the
     * import line and the legal {@code @ Name} whitespace form. False positives cost one parse and
     * change no output.
     */
    /**
     * Every simple name this plugin's recogniser accepts, not just the three that mint artifacts.
     *
     * <p>{@code JpaAnnotationNameResolver.isJpaLikeSimpleName} matches the LAST identifier of an
     * annotation against the simple names of the whole supported set, with no import requirement —
     * that is what {@code jpa.annotation_unverified} reports on. A needle set of
     * {@code Entity/MappedSuperclass/Embeddable} therefore skipped files whose only JPA-shaped
     * annotations were {@code @Table} / {@code @Id} / {@code @Column} / a relationship annotation, and
     * their diagnostic vanished. Measured on camel: {@code jpa.annotation_unverified} went 9 → 0. A
     * needle that is cheaper than the recogniser it guards has to accept everything the recogniser
     * accepts, and {@code Id} and {@code Column} are common enough that this rarely skips a Java file
     * at all — which is the honest price of that soundness, and why the parse it triggers is usually
     * a cache hit from the shared per-run parse (feature 241).
     */
    private static final String[] PARSE_NEEDLES = {
            "Entity", "MappedSuperclass", "Embeddable", "Table", "Id", "Column",
            "ManyToOne", "OneToMany", "OneToOne", "ManyToMany"
    };

    public JpaEntityExtractor() {
        this(new ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17));
    }

    JpaEntityExtractor(ParserConfiguration parserConfiguration) {
        this.parserConfiguration = parserConfiguration;
    }

    public List<Artifact> extract(Path projectRoot) {
        return extractWithDiagnostics(projectRoot).artifacts();
    }

    @Override
    public List<Artifact> extract(Path projectRoot, ExtractionContext context) {
        this.parseService = io.effective.retrieval.javaparse.ParseService.forRun(context);
        this.constants = io.effective.retrieval.javaparse.constant.JavaConstantTable.folder(projectRoot, context);
        try {
            JpaAnnotationExtractionResult result = extractWithDiagnostics(projectRoot, context.projectProfile(),
                    context.pathAwareAcceptor(projectRoot));
            result.diagnostics().forEach(context::emit);
            return JpaVersionStamper.stamp(result.artifacts(), context);
        } finally {
            this.parseService = null;
            this.constants = null;
        }
    }

    public JpaAnnotationExtractionResult extractWithDiagnostics(Path projectRoot) {
        Path root = resolveProjectRoot(projectRoot);
        return extractWithDiagnostics(root, new ProjectProfile("jpa-default", root, List.of(), List.of(),
                Map.of(), List.of(), Map.of(), DEFAULT_GENERATION));
    }

    public JpaAnnotationExtractionResult extractWithDiagnostics(Path projectRoot, ProjectProfile profile) {
        return extractWithDiagnostics(projectRoot, profile, relativePath -> true);
    }

    // Feature 098: project-wide file selection (ExtractionContext.accepts) applied before parsing.
    public JpaAnnotationExtractionResult extractWithDiagnostics(Path projectRoot, ProjectProfile profile,
            java.util.function.Predicate<String> accept) {
        SourceRootResolution roots = resolveSourceRoots(projectRoot, profile);
        List<JpaEntityMetadata> entities = new ArrayList<>();
        List<Diagnostic> diagnostics = new ArrayList<>(roots.diagnostics());
        String generationId = generationId(profile);
        for (SourceRoot sourceRoot : roots.roots()) {
            for (Path file : javaFiles(sourceRoot.path(), roots.projectRoot(), accept)) {
                readFile(roots.projectRoot(), sourceRoot, file, generationId, entities, diagnostics);
            }
        }
        List<Artifact> artifacts = entities.stream()
                .map(this::artifact)
                .sorted(Comparator.comparing(Artifact::id))
                .toList();
        return new JpaAnnotationExtractionResult(artifacts, diagnostics);
    }

    public List<Link> links(List<Artifact> artifacts) {
        return artifacts.stream()
                .filter(artifact -> "jpa.entity".equals(artifact.kind()))
                .filter(artifact -> artifact.fields().containsKey("table"))
                .filter(artifact -> !artifact.evidence().isEmpty())
                .map(this::link)
                .sorted(Comparator.comparing(Link::id))
                .toList();
    }

    private Link link(Artifact artifact) {
        String table = String.valueOf(artifact.fields().get("table"));
        String targetId = String.valueOf(artifact.fields().get("tableId"));
        Confidence confidence = tableConfidence(artifact.fields().get("tableConfidence"));
        Evidence evidence = artifact.evidence().getFirst();
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("table", table);
        fields.put("tableOriginalCase", table);
        copyTableIdentityFields(artifact.fields(), fields);
        optionalField(artifact.fields(), fields, "schema");
        optionalField(artifact.fields(), fields, "catalog");
        optionalField(artifact.fields(), fields, "testScope");
        // Feature 122 US4 (FR-RC-001, SC-004): the maps_to link copies the entity artifact's
        // frameworkDecisionId VERBATIM (no second resolution), so the link's decision reference is
        // byte-identical to the stamped entity's for a single-occurrence entity. Links are extracted
        // BEFORE dedup, so this is the FILE-scope id; the post-dedup jpa-conflict path-scope rewrite
        // applies to the surviving artifact only (D5).
        optionalField(artifact.fields(), fields, "frameworkDecisionId");
        return new Link(artifact.id() + ":maps_to:" + targetId, artifact.id(), targetId, "maps_to",
                confidence, String.valueOf(artifact.fields().get("tableReason")), Map.copyOf(fields), PRODUCER,
                artifact.generationId(), List.of(evidence));
    }

    private Artifact artifact(JpaEntityMetadata entity) {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("entityName", entity.entityName());
        fields.put("table", entity.tableMapping().tableName());
        fields.put("tableId", ArtifactIds.databaseTable(entity.tableMapping().identity()));
        fields.put("tableConfidence", entity.tableMapping().confidence().name());
        fields.put("tableReason", entity.tableMapping().reason());
        fields.putAll(entity.tableMapping().identity().fields());
        fields.put("annotationType", entity.annotationType());
        fields.put("sourceRoot", entity.sourceRoot());
        fields.put("testScope", entity.testScope());
        if (entity.tableMapping().schema() != null) {
            fields.put("schema", entity.tableMapping().schema());
        }
        if (entity.tableMapping().catalog() != null) {
            fields.put("catalog", entity.tableMapping().catalog());
        }
        if (!entity.columns().isEmpty()) {
            fields.put("columns", entity.columns());
        }
        if (!entity.relationships().isEmpty()) {
            fields.put("relationships", entity.relationships());
        }
        String searchableText = searchableText(entity);
        return new Artifact(entity.id(), "jpa.entity", entity.module(), entity.simpleName(), entity.qualifiedName(),
                "JPA entity " + entity.qualifiedName(), searchableText,
                JpaEvidenceFactory.relativize(entity.projectRoot(), entity.file()), Map.copyOf(fields), PRODUCER,
                entity.generationId(), List.of(entity.entityEvidence()));
    }

    private String searchableText(JpaEntityMetadata entity) {
        List<String> terms = new ArrayList<>();
        terms.add(entity.id());
        terms.add(entity.simpleName());
        terms.add(entity.qualifiedName());
        terms.add(entity.entityName());
        terms.add(entity.tableMapping().tableName());
        if (entity.tableMapping().schema() != null) {
            terms.add(entity.tableMapping().schema());
        }
        if (entity.tableMapping().catalog() != null) {
            terms.add(entity.tableMapping().catalog());
        }
        terms.add(entity.annotationType());
        for (Map<String, Object> column : entity.columns()) {
            addIfPresent(terms, column, "fieldName");
            addIfPresent(terms, column, "fieldType");
            addIfPresent(terms, column, "columnName");
        }
        for (Map<String, Object> relationship : entity.relationships()) {
            addIfPresent(terms, relationship, "annotationType");
            addIfPresent(terms, relationship, "fieldName");
            addIfPresent(terms, relationship, "fieldType");
            addIfPresent(terms, relationship, "targetEntity");
            addIfPresent(terms, relationship, "mappedBy");
        }
        return String.join(" ", terms.stream().filter(value -> value != null && !value.isBlank()).toList());
    }

    private void readFile(
            Path projectRoot,
            SourceRoot sourceRoot,
            Path file,
            String generationId,
            List<JpaEntityMetadata> entities,
            List<Diagnostic> diagnostics
    ) {
        try {
            if (parseService != null
                    && !io.effective.retrieval.javaparse.SourceNeedles.containsAny(file, parseService.parseMaxFileBytes(), PARSE_NEEDLES)) {
                return;
            }
            CompilationUnit unit;
            if (parseService != null) {
                // Feature 241 (T021): route through the shared per-run ParseService when available.
                io.effective.retrieval.javaparse.ParsedUnit parsed = parseService.parse(file);
                // Feature 347 (FR-010): a size refusal is neither success nor a syntax
                // error. The seam has already reported it once for the whole run; saying
                // "fix Java syntax errors" here would call a healthy corpus broken.
                if (parsed.skippedTooLarge()) {
                    return;
                }
                if (!parsed.success() || parsed.compilationUnit().isEmpty()) {
                    diagnostics.add(JpaEvidenceFactory.diagnostic(JpaExtractionDiagnosticCodes.PARSE_FAILED,
                            DiagnosticSeverity.WARN, "Unable to parse Java source file: "
                                    + JpaEvidenceFactory.relativize(projectRoot, file), projectRoot, file, List.of(),
                            List.of(), "Fix Java syntax errors or exclude this source file.", generationId,
                            operationalDetails(JpaExtractionDiagnosticCodes.PARSE_FAILED, sourceRoot, file,
                                    Map.of("problems", parsed.problems().stream().map(Object::toString).toList()))));
                    return;
                }
                unit = parsed.compilationUnit().orElseThrow();
            } else {
                ParseResult<CompilationUnit> result = new JavaParser(parserConfiguration).parse(file);
                if (!result.isSuccessful() || result.getResult().isEmpty()) {
                    diagnostics.add(JpaEvidenceFactory.diagnostic(JpaExtractionDiagnosticCodes.PARSE_FAILED,
                            DiagnosticSeverity.WARN, "Unable to parse Java source file: "
                                    + JpaEvidenceFactory.relativize(projectRoot, file), projectRoot, file, List.of(),
                            List.of(), "Fix Java syntax errors or exclude this source file.", generationId,
                            operationalDetails(JpaExtractionDiagnosticCodes.PARSE_FAILED, sourceRoot, file,
                                    Map.of("problems", result.getProblems().stream().map(Object::toString).toList()))));
                    return;
                }
                unit = result.getResult().orElseThrow();
            }
            extractUnit(projectRoot, sourceRoot, file, generationId, unit, entities, diagnostics);
        } catch (IOException ex) {
            diagnostics.add(JpaEvidenceFactory.diagnostic(JpaExtractionDiagnosticCodes.READ_FAILED,
                    DiagnosticSeverity.WARN, "Unable to read Java source file: "
                            + JpaEvidenceFactory.relativize(projectRoot, file), projectRoot, file, List.of(),
                    List.of(), "Check file permissions and retry.", generationId,
                    operationalDetails(JpaExtractionDiagnosticCodes.READ_FAILED, sourceRoot, file,
                            Map.of("exception", ex.getClass().getName(), "message",
                                    ex.getMessage() == null ? "" : ex.getMessage()))));
        } catch (RuntimeException ex) {
            diagnostics.add(JpaEvidenceFactory.diagnostic(JpaExtractionDiagnosticCodes.PARSE_FAILED,
                    DiagnosticSeverity.WARN, "Unable to traverse Java source file: "
                            + JpaEvidenceFactory.relativize(projectRoot, file), projectRoot, file, List.of(),
                    List.of(), "Inspect the source shape and extractor diagnostics.", generationId,
                    operationalDetails(JpaExtractionDiagnosticCodes.PARSE_FAILED, sourceRoot, file,
                            Map.of("exception", ex.getClass().getName(), "message",
                                    ex.getMessage() == null ? "" : ex.getMessage()))));
        }
    }

    private void extractUnit(
            Path projectRoot,
            SourceRoot sourceRoot,
            Path file,
            String generationId,
            CompilationUnit unit,
            List<JpaEntityMetadata> entities,
            List<Diagnostic> diagnostics
    ) {
        JpaAnnotationNameResolver resolver = JpaAnnotationNameResolver.from(unit);
        String packageName = unit.getPackageDeclaration().map(declaration -> declaration.getName().asString()).orElse("");
        reportUnverifiedJpaLikeAnnotations(unit, resolver, projectRoot, file, generationId, diagnostics);
        reportUnsupportedEntityShapes(unit, resolver, projectRoot, file, generationId, diagnostics);
        reportFutureGapAnnotations(unit, resolver, projectRoot, file, generationId, diagnostics);
        for (ClassOrInterfaceDeclaration type : unit.findAll(ClassOrInterfaceDeclaration.class)) {
            if (type.isInterface()) {
                continue;
            }
            Optional<AnnotationExpr> entityAnnotation = type.getAnnotations().stream().filter(resolver::isEntity).findFirst();
            if (entityAnnotation.isEmpty()) {
                continue;
            }
            String qualifiedName = qualifiedName(type, packageName);
            String id = ArtifactIds.jpaEntity(qualifiedName);
            String annotationType = resolver.resolve(entityAnnotation.get()).orElseThrow();
            Evidence entityEvidence = JpaEvidenceFactory.exact(projectRoot, file, entityAnnotation.get(),
                    "@Entity " + qualifiedName, "Direct JPA entity annotation", Confidence.EXACT);
            JpaAttributeReader attributes = new JpaAttributeReader(constants, projectRoot, file, generationId,
                    diagnostics);
            JpaTableNameResolver.TableMapping table = JpaTableNameResolver.resolve(type, resolver, projectRoot, file,
                    entityAnnotation.get(), entityEvidence, attributes);
            entities.add(new JpaEntityMetadata(id, type.getNameAsString(), qualifiedName, table.entityName(),
                    annotationType, table, columnMetadataExtractor.columns(type, resolver, projectRoot, file, attributes),
                    columnMetadataExtractor.relationships(type, resolver, projectRoot, file, attributes), projectRoot, file,
                    sourceRoot.relativePath(), sourceRoot.module(), sourceRoot.testScope(), entityEvidence,
                    table.confidence(), generationId));
        }
    }

    private void reportUnsupportedEntityShapes(
            CompilationUnit unit,
            JpaAnnotationNameResolver resolver,
            Path projectRoot,
            Path file,
            String generationId,
            List<Diagnostic> diagnostics
    ) {
        for (EnumDeclaration declaration : unit.findAll(EnumDeclaration.class)) {
            reportUnsupportedShape(declaration.getAnnotations(), resolver, projectRoot, file, generationId,
                    diagnostics, declaration.getNameAsString(), "enum", declaration);
        }
        for (AnnotationDeclaration declaration : unit.findAll(AnnotationDeclaration.class)) {
            reportUnsupportedShape(declaration.getAnnotations(), resolver, projectRoot, file, generationId,
                    diagnostics, declaration.getNameAsString(), "annotation", declaration);
        }
        for (RecordDeclaration declaration : unit.findAll(RecordDeclaration.class)) {
            reportUnsupportedShape(declaration.getAnnotations(), resolver, projectRoot, file, generationId,
                    diagnostics, declaration.getNameAsString(), "record", declaration);
        }
        for (ClassOrInterfaceDeclaration declaration : unit.findAll(ClassOrInterfaceDeclaration.class)) {
            if (declaration.isInterface()) {
                reportUnsupportedShape(declaration.getAnnotations(), resolver, projectRoot, file, generationId,
                        diagnostics, declaration.getNameAsString(), "interface", declaration);
            }
        }
    }

    private void reportUnsupportedShape(
            List<AnnotationExpr> annotations,
            JpaAnnotationNameResolver resolver,
            Path projectRoot,
            Path file,
            String generationId,
            List<Diagnostic> diagnostics,
            String declarationName,
            String declarationKind,
            Node node
    ) {
        Optional<AnnotationExpr> entity = annotations.stream().filter(resolver::isEntity).findFirst();
        if (entity.isEmpty()) {
            return;
        }
        Evidence evidence = JpaEvidenceFactory.exact(projectRoot, file, node, "@Entity " + declarationName,
                "Unsupported JPA entity declaration shape", Confidence.HEURISTIC);
        diagnostics.add(JpaEvidenceFactory.diagnostic(JpaExtractionDiagnosticCodes.ANNOTATION_UNSUPPORTED,
                DiagnosticSeverity.WARN, "@Entity on " + declarationKind + " is not extracted in this feature.",
                projectRoot, file, List.of(), List.of(evidence),
                "Move @Entity to a Java class declaration or wait for explicit support.", generationId,
                Map.of("annotationName", entity.get().getNameAsString(), "declarationKind", declarationKind,
                        "declarationName", declarationName)));
    }

    private void reportFutureGapAnnotations(
            CompilationUnit unit,
            JpaAnnotationNameResolver resolver,
            Path projectRoot,
            Path file,
            String generationId,
            List<Diagnostic> diagnostics
    ) {
        for (ClassOrInterfaceDeclaration type : unit.findAll(ClassOrInterfaceDeclaration.class)) {
            if (type.getAnnotations().stream().anyMatch(resolver::isEntity)) {
                continue;
            }
            Optional<AnnotationExpr> futureGap = type.getAnnotations().stream()
                    .filter(annotation -> resolver.isMappedSuperclass(annotation) || resolver.isEmbeddable(annotation))
                    .findFirst();
            if (futureGap.isPresent()) {
                Evidence evidence = JpaEvidenceFactory.exact(projectRoot, file, futureGap.get(),
                        futureGap.get().getNameAsString() + " " + type.getNameAsString(),
                        "JPA inheritance/value-object metadata is deferred", Confidence.HEURISTIC);
                diagnostics.add(JpaEvidenceFactory.diagnostic(JpaExtractionDiagnosticCodes.ANNOTATION_UNSUPPORTED,
                        DiagnosticSeverity.INFO, "JPA " + futureGap.get().getNameAsString()
                                + " is recorded as a future modeling gap, not a jpa.entity artifact.",
                        projectRoot, file, List.of(), List.of(evidence),
                        "Model mapped superclasses and embeddables in a future JPA inheritance feature.",
                        generationId, Map.of("annotationName", futureGap.get().getNameAsString(),
                                "declarationKind", "class", "declarationName", type.getNameAsString())));
            }
        }
    }

    private void reportUnverifiedJpaLikeAnnotations(
            CompilationUnit unit,
            JpaAnnotationNameResolver resolver,
            Path projectRoot,
            Path file,
            String generationId,
            List<Diagnostic> diagnostics
    ) {
        for (AnnotationExpr annotation : unit.findAll(AnnotationExpr.class)) {
            if (resolver.resolve(annotation).isPresent() || !resolver.isJpaLikeSimpleName(annotation)) {
                continue;
            }
            diagnostics.add(JpaEvidenceFactory.diagnostic(JpaExtractionDiagnosticCodes.ANNOTATION_UNVERIFIED,
                    DiagnosticSeverity.INFO,
                    "JPA-like annotation is not recognized without Javax/Jakarta import evidence: "
                            + annotation.getNameAsString(), projectRoot, file, List.of(),
                    List.of(JpaEvidenceFactory.exact(projectRoot, file, annotation, annotation.getNameAsString(),
                            "Unverified JPA-like annotation", Confidence.HEURISTIC)),
                    "Use a fully qualified Javax/Jakarta annotation or supported JPA import.", generationId,
                    Map.of("annotationName", annotation.getNameAsString())));
        }
    }

    private List<Path> javaFiles(Path root, Path projectRoot, java.util.function.Predicate<String> accept) {
        if (!Files.exists(root)) {
            return List.of();
        }
        try (var stream = Files.walk(root)) {
            return stream.filter(path -> path.toString().endsWith(".java"))
                    .filter(path -> !isGeneratedPath(projectRoot.relativize(path)))
                    .filter(path -> accept.test(projectRoot.relativize(path).toString()))
                    .sorted()
                    .toList();
        } catch (IOException ex) {
            return List.of();
        }
    }

    private SourceRootResolution resolveSourceRoots(Path projectRoot, ProjectProfile profile) {
        Path root = resolveProjectRoot(projectRoot);
        List<SourceRoot> roots = new ArrayList<>();
        List<Diagnostic> diagnostics = new ArrayList<>();
        PluginRootResolver.ResolvedScope pluginScope = PluginRootResolver.resolveScope(
                profile, "jpa-hibernate", root, List.of(), diagnostics::add);
        if (!pluginScope.roots().isEmpty()) {
            for (PluginRootResolver.ResolvedRoot configuredRoot : pluginScope.roots()) {
                if (configuredRoot.included()) {
                    roots.add(sourceRoot(root, configuredRoot.path(), configuredRoot.relativePath(),
                            ProjectProfileRootKinds.JAVA_SOURCE.name(), isTestRoot(configuredRoot.relativePath())));
                }
            }
            return new SourceRootResolution(root, roots, diagnostics);
        }
        List<ProjectProfileRootResolver.ResolvedRoot> configuredRoots = ProjectProfileRootResolver.resolve(profile,
                ProjectProfileRootKinds.JAVA_SOURCE,
                ProjectProfileRootKinds.JAVA_TEST,
                ProjectProfileRootKinds.GENERATED_SOURCE);
        String generationId = generationId(profile);
        if (configuredRoots.isEmpty()) {
            List<String> fallbacks = List.of("src/main/java", "src/test/java");
            diagnostics.add(JpaEvidenceFactory.diagnostic(JpaExtractionDiagnosticCodes.SOURCE_ROOT_FALLBACK,
                    DiagnosticSeverity.WARN, "No JPA Java source roots configured; using Maven Java fallbacks.",
                    root, root, List.of(), List.of(),
                    "Configure projectProfile.sourceRoots.java and projectProfile.sourceRoots.tests to avoid fallback.",
                    generationId, fallbackDetails(fallbacks)));
            for (String fallback : fallbacks) {
                Path sourceRoot = root.resolve(fallback).normalize();
                if (Files.exists(sourceRoot)) {
                    String rootKind = fallback.contains("/test/")
                            ? ProjectProfileRootKinds.JAVA_TEST.name()
                            : ProjectProfileRootKinds.JAVA_SOURCE.name();
                    roots.add(sourceRoot(root, sourceRoot, fallback, rootKind, isTestRoot(fallback)));
                }
            }
            return new SourceRootResolution(root, roots, diagnostics);
        }
        for (ProjectProfileRootResolver.ResolvedRoot configuredRoot : configuredRoots) {
            Path sourceRoot = root.resolve(configuredRoot.path()).normalize();
            if (!sourceRoot.startsWith(root)) {
                diagnostics.add(JpaEvidenceFactory.diagnostic(JpaExtractionDiagnosticCodes.SOURCE_ROOT_MISSING,
                        DiagnosticSeverity.WARN, "Configured JPA Java source root escapes project root: "
                                + configuredRoot.path(), root, sourceRoot, List.of(), List.of(),
                        "Use project-relative JPA Java source roots.", generationId,
                        rootDetails(JpaExtractionDiagnosticCodes.SOURCE_ROOT_MISSING, root, sourceRoot,
                                configuredRoot.kind().name(), configuredRoot.configuredKey())));
                continue;
            }
            if (!Files.exists(sourceRoot)) {
                diagnostics.add(JpaEvidenceFactory.diagnostic(JpaExtractionDiagnosticCodes.SOURCE_ROOT_MISSING,
                        DiagnosticSeverity.WARN, "Configured JPA Java source root does not exist: "
                                + configuredRoot.path(), root, sourceRoot, List.of(), List.of(),
                        "Remove the missing root or create it.", generationId,
                        rootDetails(JpaExtractionDiagnosticCodes.SOURCE_ROOT_MISSING, root, sourceRoot,
                                configuredRoot.kind().name(), configuredRoot.configuredKey())));
                continue;
            }
            roots.add(sourceRoot(root, sourceRoot, configuredRoot.path(), configuredRoot.kind().name(),
                    isTestRoot(configuredRoot)));
        }
        return new SourceRootResolution(root, roots, diagnostics);
    }

    private SourceRoot sourceRoot(Path projectRoot, Path sourceRoot, String relativePath, String rootKind,
            boolean testScope) {
        String normalized = relativePath.replace('\\', '/');
        int src = normalized.indexOf("/src/");
        String module = "root";
        if (src > 0) {
            int previous = normalized.lastIndexOf('/', src - 1);
            module = normalized.substring(previous + 1, src);
        }
        return new SourceRoot(projectRoot, sourceRoot, normalized, module, testScope, rootKind);
    }

    private boolean isTestRoot(String configuredRoot) {
        String normalized = configuredRoot.replace('\\', '/');
        return normalized.contains("/test/") || normalized.startsWith("src/test") || normalized.endsWith("/test");
    }

    private boolean isTestRoot(ProjectProfileRootResolver.ResolvedRoot configuredRoot) {
        if (ProjectProfileRootKinds.JAVA_TEST.equals(configuredRoot.kind())) {
            return true;
        }
        return isTestRoot(configuredRoot.path());
    }

    private Map<String, Object> fallbackDetails(List<String> paths) {
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("paths", paths);
        details.put("rootKinds", List.of(ProjectProfileRootKinds.JAVA_SOURCE.name(),
                ProjectProfileRootKinds.JAVA_TEST.name()));
        details.put("configuredKeys", List.of("java", "tests"));
        details.put("legacyCode", "jpa.source_root_fallback");
        return Map.copyOf(details);
    }

    private Map<String, Object> rootDetails(String code, Path projectRoot, Path path, String rootKind,
            String configuredKey) {
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("path", JpaEvidenceFactory.relativize(projectRoot, path));
        details.put("rootKind", rootKind);
        details.put("configuredKey", configuredKey);
        String legacyCode = legacyCode(code);
        if (legacyCode != null) {
            details.put("legacyCode", legacyCode);
        }
        return Map.copyOf(details);
    }

    private Map<String, Object> operationalDetails(String code, SourceRoot sourceRoot, Path file,
            Map<String, Object> extra) {
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("path", JpaEvidenceFactory.relativize(sourceRoot.projectRoot(), file));
        details.put("rootKind", sourceRoot.rootKind());
        String legacyCode = legacyCode(code);
        if (legacyCode != null) {
            details.put("legacyCode", legacyCode);
        }
        details.putAll(extra);
        return Map.copyOf(details);
    }

    private String legacyCode(String code) {
        if (JpaExtractionDiagnosticCodes.SOURCE_ROOT_FALLBACK.equals(code)) {
            return "jpa.source_root_fallback";
        }
        if (JpaExtractionDiagnosticCodes.SOURCE_ROOT_MISSING.equals(code)) {
            return "jpa.source_root_missing";
        }
        if (JpaExtractionDiagnosticCodes.PARSE_FAILED.equals(code)) {
            return "jpa.parse_failed";
        }
        if (JpaExtractionDiagnosticCodes.READ_FAILED.equals(code)) {
            return "jpa.read_failed";
        }
        return null;
    }

    private boolean isGeneratedPath(Path relativePath) {
        for (Path part : relativePath) {
            if ("target".equals(part.toString())) {
                return true;
            }
        }
        return false;
    }

    private Path resolveProjectRoot(Path projectRoot) {
        if (Files.exists(projectRoot)) {
            return projectRoot.toAbsolutePath().normalize();
        }
        Path parentRelative = Path.of("..").resolve(projectRoot).normalize();
        return Files.exists(parentRelative) ? parentRelative.toAbsolutePath().normalize() : projectRoot.toAbsolutePath().normalize();
    }

    private String generationId(ProjectProfile profile) {
        return profile == null || profile.profileHash() == null || profile.profileHash().isBlank()
                ? DEFAULT_GENERATION : profile.profileHash();
    }

    /** Feature 519: java-source's published spelling, so this plugin's type names match its artifact ids. */
    private String qualifiedName(TypeDeclaration<?> type, String packageName) {
        return JavaTypeNames.qualifiedName(type, packageName);
    }

    private Confidence tableConfidence(Object value) {
        if (value instanceof String confidence) {
            return Confidence.valueOf(confidence);
        }
        return Confidence.EXACT;
    }

    private void optionalField(Map<String, Object> source, Map<String, Object> target, String name) {
        if (source.containsKey(name)) {
            target.put(name, source.get(name));
        }
    }

    private void copyTableIdentityFields(Map<String, Object> source, Map<String, Object> target) {
        List.of("legacyId", "tableOriginal", "tableNormalized", "tableQuoted", "schemaOriginal",
                "schemaNormalized", "schemaQuoted", "schemaMissing", "catalogOriginal", "catalogNormalized",
                "catalogQuoted", "catalogMissing", "qualifierSource")
                .forEach(name -> optionalField(source, target, name));
    }

    private void addIfPresent(List<String> terms, Map<String, Object> values, String key) {
        Object value = values.get(key);
        if (value != null) {
            terms.add(String.valueOf(value));
        }
    }

    private record SourceRoot(Path projectRoot, Path path, String relativePath, String module, boolean testScope,
            String rootKind) {
    }

    private record SourceRootResolution(Path projectRoot, List<SourceRoot> roots, List<Diagnostic> diagnostics) {
        private SourceRootResolution {
            roots = List.copyOf(roots == null ? List.of() : roots);
            diagnostics = List.copyOf(diagnostics == null ? List.of() : diagnostics);
        }
    }
}
