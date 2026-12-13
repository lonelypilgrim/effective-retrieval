package io.effective.retrieval.plugin.spring;

import com.github.javaparser.JavaParser;
import com.github.javaparser.ParserConfiguration;
import com.github.javaparser.ParseResult;
import com.github.javaparser.Position;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.body.AnnotationDeclaration;
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration;
import com.github.javaparser.ast.body.MethodDeclaration;
import com.github.javaparser.ast.body.TypeDeclaration;
import com.github.javaparser.ast.expr.AnnotationExpr;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.ArtifactIds;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.EvidencePrecision;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.model.ProjectProfileRootKinds;
import io.effective.retrieval.core.api.model.ProjectProfileRootResolver;
import io.effective.retrieval.core.api.plugin.ArtifactExtractor;
import io.effective.retrieval.core.api.plugin.ExtractionContext;
import io.effective.retrieval.plugin.java.JavaTypeNames;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

public class SpringBeanArtifactExtractor implements ArtifactExtractor {
    static final String PRODUCER = "spring-beans";
    static final String DEFAULT_GENERATION = "artifacts-1";

    private final ParserConfiguration parserConfiguration;
    // Feature 241 (T020): the shared per-run ParseService, set transiently at the start of the
    // context-aware extract() and consulted by readFile(). Null on the standalone/test path (then the
    // local JAVA_17 parser is used, preserving fixed-level parity). The coordinator runs extractors
    // sequentially, so a transient per-run field is safe.
    private io.effective.retrieval.javaparse.ParseService parseService;

    /**
     * Feature 347 (FR-025a): byte-scan needles are BARE IDENTIFIERS, not {@code @Annotation}
     * spellings. The recogniser below matches an annotation's last name segment, so a
     * fully-qualified usage is recognised while containing no {@code @Name} substring; a needle set
     * spelled with the {@code @} would drop those files silently. Bare identifiers also cover the
     * import line and the legal {@code @ Name} whitespace form. False positives cost one parse and
     * change no output.
     */
    private static final String[] PARSE_NEEDLES = {
            "Component", "Service", "Repository", "Controller", "RestController",
            "Configuration", "Bean"
    };

    public SpringBeanArtifactExtractor() {
        this(new ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17));
    }

    SpringBeanArtifactExtractor(ParserConfiguration parserConfiguration) {
        this.parserConfiguration = parserConfiguration;
    }

    public List<Artifact> extract(Path projectRoot) {
        return extractWithDiagnostics(projectRoot).artifacts();
    }

    @Override
    public List<Artifact> extract(Path projectRoot, ExtractionContext context) {
        this.parseService = io.effective.retrieval.javaparse.ParseService.forRun(context);
        try {
            SpringAnnotationExtractionResult result = extractWithDiagnostics(projectRoot, context.projectProfile(),
                    context::accepts);
            result.diagnostics().forEach(context::emit);
            return result.artifacts();
        } finally {
            this.parseService = null;
        }
    }

    public SpringAnnotationExtractionResult extractWithDiagnostics(Path projectRoot) {
        Path root = resolveProjectRoot(projectRoot);
        return extractWithDiagnostics(root, new ProjectProfile("spring-default", root, List.of(), List.of(),
                Map.of(), List.of(), Map.of(), DEFAULT_GENERATION));
    }

    public SpringAnnotationExtractionResult extractWithDiagnostics(Path projectRoot, ProjectProfile profile) {
        return extractWithDiagnostics(projectRoot, profile, relativePath -> true);
    }

    /**
     * Feature 241 (T020): indexing-path overload preserving the existing accept-all behavior but routing
     * parsing through the shared per-run {@link io.effective.retrieval.javaparse.ParseService}.
     */
    public SpringAnnotationExtractionResult extractWithDiagnostics(Path projectRoot, ProjectProfile profile,
            io.effective.retrieval.javaparse.ParseService parseService) {
        this.parseService = parseService;
        try {
            return extractWithDiagnostics(projectRoot, profile, relativePath -> true);
        } finally {
            this.parseService = null;
        }
    }

    // Feature 098: project-wide file selection (ExtractionContext.accepts) applied before parsing.
    public SpringAnnotationExtractionResult extractWithDiagnostics(Path projectRoot, ProjectProfile profile,
            java.util.function.Predicate<String> accept) {
        SourceRootResolution roots = resolveSourceRoots(projectRoot, profile);
        List<BeanCandidate> candidates = new ArrayList<>();
        List<Diagnostic> diagnostics = new ArrayList<>(roots.diagnostics());
        String generationId = generationId(profile);
        for (SourceRoot sourceRoot : roots.roots()) {
            for (Path file : javaFiles(sourceRoot.path(), roots.projectRoot(), accept)) {
                readFile(roots.projectRoot(), sourceRoot, file, generationId, candidates, diagnostics);
            }
        }
        diagnostics.addAll(duplicateNameDiagnostics(candidates, generationId));
        diagnostics.addAll(duplicateAliasDiagnostics(candidates, generationId));
        List<Artifact> artifacts = artifacts(candidates, duplicateNames(candidates));
        return new SpringAnnotationExtractionResult(artifacts, diagnostics);
    }

    private void readFile(
            Path projectRoot,
            SourceRoot sourceRoot,
            Path file,
            String generationId,
            List<BeanCandidate> candidates,
            List<Diagnostic> diagnostics
    ) {
        try {
            if (parseService != null
                    && !io.effective.retrieval.javaparse.SourceNeedles.containsAny(file, parseService.parseMaxFileBytes(), PARSE_NEEDLES)) {
                return;
            }
            CompilationUnit unit;
            if (parseService != null) {
                io.effective.retrieval.javaparse.ParsedUnit parsed = parseService.parse(file);
                // Feature 347 (FR-010): a size refusal is neither success nor a syntax
                // error. The seam has already reported it once for the whole run; saying
                // "fix Java syntax errors" here would call a healthy corpus broken.
                if (parsed.skippedTooLarge()) {
                    return;
                }
                if (!parsed.success() || parsed.compilationUnit().isEmpty()) {
                    diagnostics.add(diagnostic(SpringExtractionDiagnosticCodes.PARSE_FAILURE, DiagnosticSeverity.WARN,
                            "Unable to parse Java source file: " + relativize(projectRoot, file), projectRoot, file,
                            "Fix Java syntax errors or exclude this source file.", generationId,
                            operationalDetails(SpringExtractionDiagnosticCodes.PARSE_FAILURE, sourceRoot, file,
                                    Map.of("problems", parsed.problems().stream().map(Object::toString).toList()))));
                    return;
                }
                unit = parsed.compilationUnit().orElseThrow();
            } else {
                ParseResult<CompilationUnit> result = new JavaParser(parserConfiguration).parse(file);
                if (!result.isSuccessful() || result.getResult().isEmpty()) {
                    diagnostics.add(diagnostic(SpringExtractionDiagnosticCodes.PARSE_FAILURE, DiagnosticSeverity.WARN,
                            "Unable to parse Java source file: " + relativize(projectRoot, file), projectRoot, file,
                            "Fix Java syntax errors or exclude this source file.", generationId,
                            operationalDetails(SpringExtractionDiagnosticCodes.PARSE_FAILURE, sourceRoot, file,
                                    Map.of("problems", result.getProblems().stream().map(Object::toString).toList()))));
                    return;
                }
                unit = result.getResult().orElseThrow();
            }
            extractUnit(projectRoot, sourceRoot, file, generationId, unit, candidates, diagnostics);
        } catch (IOException ex) {
            diagnostics.add(diagnostic(SpringExtractionDiagnosticCodes.READ_FAILURE, DiagnosticSeverity.WARN,
                    "Unable to read Java source file: " + relativize(projectRoot, file), projectRoot, file,
                    "Check file permissions and retry.", generationId,
                    operationalDetails(SpringExtractionDiagnosticCodes.READ_FAILURE, sourceRoot, file,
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
            List<BeanCandidate> candidates,
            List<Diagnostic> diagnostics
    ) {
        SpringAnnotationNameResolver resolver = SpringAnnotationNameResolver.from(unit);
        SpringJavaTypeResolver.FileContext fileContext = SpringJavaTypeResolver.from(unit);
        String packageName = unit.getPackageDeclaration().map(declaration -> declaration.getName().asString()).orElse("");
        Set<String> metaAnnotations = new LinkedHashSet<>();
        for (AnnotationDeclaration annotationDeclaration : unit.findAll(AnnotationDeclaration.class)) {
            Optional<AnnotationExpr> stereotype = annotationDeclaration.getAnnotations().stream()
                    .filter(resolver::isStereotype)
                    .findFirst();
            if (stereotype.isPresent()) {
                metaAnnotations.add(annotationDeclaration.getNameAsString());
                diagnostics.add(diagnostic(SpringExtractionDiagnosticCodes.META_ANNOTATION_UNSUPPORTED,
                        DiagnosticSeverity.INFO,
                        "Spring meta-annotation is not resolved in this feature: " + annotationDeclaration.getNameAsString(),
                        projectRoot, file, "Use direct Spring stereotypes until meta-annotation support is implemented.",
                        generationId, Map.of("annotationName", annotationDeclaration.getNameAsString())));
            }
        }
        for (ClassOrInterfaceDeclaration type : unit.findAll(ClassOrInterfaceDeclaration.class)) {
            if (type.isAnnotationDeclaration()) {
                continue;
            }
            String typeName = qualifiedName(type, packageName);
            Optional<AnnotationExpr> stereotype = type.getAnnotations().stream().filter(resolver::isStereotype).findFirst();
            boolean configuration = stereotype.filter(resolver::isConfiguration).isPresent();
            if (stereotype.isPresent()) {
                String annotationType = resolver.resolve(stereotype.get()).orElseThrow();
                SpringBeanNameResolver.BeanNames names = SpringBeanNameResolver.fromStereotype(
                        stereotype.get(), type.getNameAsString());
                String sourceKind = configuration ? "configuration_class" : "stereotype_class";
                candidates.add(new BeanCandidate(names.canonicalName(), names.aliases(), sourceKind, typeName,
                        null, null, null, typeName, annotationType, sourceRoot, file, evidence(projectRoot, file,
                        stereotype.get(), "Spring annotation bean " + names.canonicalName()), generationId));
            } else {
                reportUnrecognizedSpringLikeAnnotations(type.getAnnotations(), metaAnnotations, projectRoot, file,
                        generationId, diagnostics);
            }
            for (MethodDeclaration method : type.getMethods()) {
                Optional<AnnotationExpr> bean = method.getAnnotations().stream().filter(resolver::isBean).findFirst();
                if (bean.isPresent()) {
                    if (!configuration || method.getType().isVoidType()) {
                        diagnostics.add(diagnostic(SpringExtractionDiagnosticCodes.BEAN_METHOD_UNSUPPORTED,
                                DiagnosticSeverity.WARN,
                                "Unsupported @Bean method in " + typeName + "#" + method.getNameAsString(),
                                projectRoot, file,
                                "Declare @Bean methods in a direct @Configuration class with a non-void return type.",
                                generationId, Map.of("declaringClass", typeName, "factoryMethod", method.getNameAsString())));
                        continue;
                    }
                    String returnTypeQualifiedName = SpringJavaTypeResolver.qualifyLocalSourceType(method.getType().asString(), fileContext);
                    // Feature 486 (FR-006a): List.of keeps @Bean attached to its method in the cached tree.
                    SpringBeanNameResolver.BeanNames names = SpringBeanNameResolver.fromAnnotations(
                            List.of(bean.get()), method.getNameAsString());
                    String targetJavaQualifiedName = typeName + "#" + method.getNameAsString() + "()";
                    candidates.add(new BeanCandidate(names.canonicalName(), names.aliases(), "bean_method", typeName,
                            method.getNameAsString(), method.getType().asString(), returnTypeQualifiedName, targetJavaQualifiedName,
                            resolver.resolve(bean.get()).orElseThrow(), sourceRoot, file, evidence(projectRoot, file,
                            method, "Spring annotation bean " + names.canonicalName()), generationId));
                } else {
                    reportUnrecognizedSpringLikeAnnotations(method.getAnnotations(), metaAnnotations, projectRoot, file,
                            generationId, diagnostics);
                }
            }
        }
    }

    private void reportUnrecognizedSpringLikeAnnotations(
            List<AnnotationExpr> annotations,
            Set<String> metaAnnotations,
            Path projectRoot,
            Path file,
            String generationId,
            List<Diagnostic> diagnostics
    ) {
        for (AnnotationExpr annotation : annotations) {
            String simpleName = annotation.getName().getIdentifier();
            if (metaAnnotations.contains(simpleName)) {
                continue;
            }
            if (Set.of("Component", "Service", "Repository", "Controller", "RestController", "Configuration", "Bean")
                    .contains(simpleName)) {
                diagnostics.add(diagnostic(SpringExtractionDiagnosticCodes.ANNOTATION_UNRECOGNIZED,
                        DiagnosticSeverity.INFO,
                        "Spring-like annotation is not recognized without Spring import evidence: " + simpleName,
                        projectRoot, file, "Use a Spring fully qualified annotation or explicit Spring import.",
                        generationId, Map.of("annotationName", simpleName)));
            }
        }
    }

    private List<Artifact> artifacts(List<BeanCandidate> candidates, Set<String> duplicateNames) {
        return candidates.stream()
                .map(candidate -> artifact(candidate, duplicateNames.contains(candidate.beanName())))
                .sorted(Comparator.comparing(Artifact::id))
                .toList();
    }

    private Artifact artifact(BeanCandidate candidate, boolean duplicateName) {
        String id = duplicateName
                ? ArtifactIds.springBean(candidate.beanName() + "@" + stableDeclarationKey(candidate))
                : ArtifactIds.springBean(candidate.beanName());
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("beanName", candidate.beanName());
        fields.put("aliases", candidate.aliases());
        fields.put("beanSourceKind", candidate.sourceKind());
        fields.put("declaringClass", candidate.declaringClass());
        if (candidate.factoryMethod() != null) {
            fields.put("factoryMethod", candidate.factoryMethod());
        }
        if (candidate.returnType() != null) {
            fields.put("returnType", candidate.returnType());
        }
        if (candidate.returnTypeQualifiedName() != null && !candidate.returnTypeQualifiedName().isBlank()) {
            fields.put("returnTypeQualifiedName", candidate.returnTypeQualifiedName());
        }
        fields.put("targetJavaQualifiedName", candidate.targetJavaQualifiedName());
        fields.put("annotationType", candidate.annotationType());
        fields.put("sourceRoot", candidate.sourceRoot().relativePath());
        fields.put("testScope", candidate.sourceRoot().testScope());
        String searchableText = String.join(" ", List.of(
                id,
                candidate.beanName(),
                String.join(" ", candidate.aliases()),
                candidate.declaringClass(),
                candidate.factoryMethod() == null ? "" : candidate.factoryMethod(),
                candidate.returnType() == null ? "" : candidate.returnType(),
                candidate.annotationType()
        ));
        return new Artifact(id, "spring.bean", candidate.sourceRoot().module(), candidate.beanName(),
                candidate.targetJavaQualifiedName(), "Spring annotation bean " + candidate.beanName(), searchableText,
                relativize(candidate.sourceRoot().projectRoot(), candidate.file()), fields, PRODUCER,
                candidate.generationId(), List.of(candidate.evidence()));
    }

    private Set<String> duplicateNames(List<BeanCandidate> candidates) {
        return candidates.stream()
                .collect(Collectors.groupingBy(BeanCandidate::beanName, LinkedHashMap::new, Collectors.counting()))
                .entrySet().stream()
                .filter(entry -> entry.getValue() > 1)
                .map(Map.Entry::getKey)
                .collect(Collectors.toCollection(LinkedHashSet::new));
    }

    private List<Diagnostic> duplicateNameDiagnostics(List<BeanCandidate> candidates, String generationId) {
        List<Diagnostic> diagnostics = new ArrayList<>();
        Set<String> duplicates = duplicateNames(candidates);
        for (String duplicate : duplicates) {
            List<String> candidateIds = candidates.stream()
                    .filter(candidate -> candidate.beanName().equals(duplicate))
                    .map(candidate -> ArtifactIds.springBean(candidate.beanName() + "@" + stableDeclarationKey(candidate)))
                    .toList();
            BeanCandidate first = candidates.stream()
                    .filter(candidate -> candidate.beanName().equals(duplicate))
                    .findFirst()
                    .orElseThrow();
            diagnostics.add(new Diagnostic(SpringExtractionDiagnosticCodes.DUPLICATE_BEAN_NAME, DiagnosticSeverity.WARN,
                    "Duplicate Spring bean name " + duplicate, candidateIds,
                    relativize(first.sourceRoot().projectRoot(), first.file()), List.of(first.evidence()),
                    "Rename or qualify duplicate Spring beans before relying on exact injection links.",
                    generationId, PRODUCER, Map.of("beanName", duplicate, "candidateIds", candidateIds)));
        }
        return diagnostics;
    }

    private List<Diagnostic> duplicateAliasDiagnostics(List<BeanCandidate> candidates, String generationId) {
        Map<String, List<BeanCandidate>> byAlias = new LinkedHashMap<>();
        for (BeanCandidate candidate : candidates) {
            for (String alias : candidate.aliases()) {
                byAlias.computeIfAbsent(alias, ignored -> new ArrayList<>()).add(candidate);
            }
        }
        List<Diagnostic> diagnostics = new ArrayList<>();
        for (Map.Entry<String, List<BeanCandidate>> entry : byAlias.entrySet()) {
            if (entry.getValue().size() <= 1) {
                continue;
            }
            BeanCandidate first = entry.getValue().getFirst();
            List<String> candidateIds = entry.getValue().stream()
                    .map(candidate -> ArtifactIds.springBean(candidate.beanName()))
                    .toList();
            diagnostics.add(new Diagnostic(SpringExtractionDiagnosticCodes.DUPLICATE_BEAN_ALIAS,
                    DiagnosticSeverity.WARN, "Duplicate Spring bean alias " + entry.getKey(), candidateIds,
                    relativize(first.sourceRoot().projectRoot(), first.file()), List.of(first.evidence()),
                    "Rename duplicate aliases before relying on @Qualifier links.", generationId, PRODUCER,
                    Map.of("alias", entry.getKey(), "candidateIds", candidateIds)));
        }
        return diagnostics;
    }

    private String stableDeclarationKey(BeanCandidate candidate) {
        String sourcePath = relativize(candidate.sourceRoot().projectRoot(), candidate.file());
        return (sourcePath + "_L" + candidate.evidence().lineStart()).replaceAll("[^A-Za-z0-9]+", "_")
                .replaceAll("_+$", "");
    }

    private Evidence evidence(Path projectRoot, Path file, Node node, String label) {
        Optional<com.github.javaparser.Range> range = node.getRange();
        if (range.isEmpty()) {
            return new Evidence(PRODUCER, relativize(projectRoot, file), null, null, label,
                    "Spring annotation bean without parser range", Confidence.HEURISTIC,
                    EvidencePrecision.FILE_LEVEL);
        }
        Position begin = range.get().begin;
        Position end = range.get().end;
        return new Evidence(PRODUCER, relativize(projectRoot, file), begin.line, end.line, label, label,
                Confidence.EXACT, EvidencePrecision.EXACT_RANGE);
    }

    private Diagnostic diagnostic(
            String code,
            DiagnosticSeverity severity,
            String message,
            Path projectRoot,
            Path path,
            String action,
            String generationId,
            Map<String, Object> details
    ) {
        String sourcePath = relativize(projectRoot, path);
        Evidence evidence = new Evidence(PRODUCER, sourcePath, null, null, code, message, Confidence.HEURISTIC,
                EvidencePrecision.FILE_LEVEL);
        return new Diagnostic(code, severity, message, List.of(), sourcePath, List.of(evidence), action,
                generationId, PRODUCER, details);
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
        List<ProjectProfileRootResolver.ResolvedRoot> sourceRoots = ProjectProfileRootResolver.resolve(profile,
                ProjectProfileRootKinds.JAVA_SOURCE,
                ProjectProfileRootKinds.JAVA_TEST,
                ProjectProfileRootKinds.GENERATED_SOURCE);
        String generationId = generationId(profile);
        if (sourceRoots.isEmpty()) {
            Path fallback = root.resolve("src/main/java").normalize();
            diagnostics.add(diagnostic(SpringExtractionDiagnosticCodes.SOURCE_ROOT_FALLBACK, DiagnosticSeverity.WARN,
                    "No Spring Java source roots configured; using src/main/java fallback.", root, fallback,
                    "Configure projectProfile.sourceRoots.java to avoid fallback.", generationId,
                    rootDetails(SpringExtractionDiagnosticCodes.SOURCE_ROOT_FALLBACK, root, fallback,
                            ProjectProfileRootKinds.JAVA_SOURCE.name(), "java")));
            if (Files.exists(fallback)) {
                roots.add(sourceRoot(root, fallback, "src/main/java", ProjectProfileRootKinds.JAVA_SOURCE.name(),
                        false));
            }
            return new SourceRootResolution(root, roots, diagnostics);
        }
        for (ProjectProfileRootResolver.ResolvedRoot configuredRoot : sourceRoots) {
            Path sourceRoot = root.resolve(configuredRoot.path()).normalize();
            if (!sourceRoot.startsWith(root)) {
                diagnostics.add(diagnostic(SpringExtractionDiagnosticCodes.SOURCE_ROOT_MISSING, DiagnosticSeverity.WARN,
                        "Configured Spring Java source root escapes project root: " + configuredRoot.path(),
                        root, sourceRoot, "Use project-relative Spring Java source roots.", generationId,
                        rootDetails(SpringExtractionDiagnosticCodes.SOURCE_ROOT_MISSING, root, sourceRoot,
                                configuredRoot.kind().name(), configuredRoot.configuredKey())));
                continue;
            }
            if (!Files.exists(sourceRoot)) {
                diagnostics.add(diagnostic(SpringExtractionDiagnosticCodes.SOURCE_ROOT_MISSING, DiagnosticSeverity.WARN,
                        "Configured Spring Java source root does not exist: " + configuredRoot.path(),
                        root, sourceRoot, "Remove the missing root or create it.", generationId,
                        rootDetails(SpringExtractionDiagnosticCodes.SOURCE_ROOT_MISSING, root, sourceRoot,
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

    private boolean isTestRoot(ProjectProfileRootResolver.ResolvedRoot configuredRoot) {
        if (ProjectProfileRootKinds.JAVA_TEST.equals(configuredRoot.kind())) {
            return true;
        }
        String normalized = configuredRoot.path().replace('\\', '/');
        return normalized.contains("/test/") || normalized.startsWith("src/test") || normalized.endsWith("/test");
    }

    private Map<String, Object> rootDetails(String code, Path projectRoot, Path path, String rootKind,
            String configuredKey) {
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("path", relativize(projectRoot, path));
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
        details.put("path", relativize(sourceRoot.projectRoot(), file));
        details.put("rootKind", sourceRoot.rootKind());
        String legacyCode = legacyCode(code);
        if (legacyCode != null) {
            details.put("legacyCode", legacyCode);
        }
        details.putAll(extra);
        return Map.copyOf(details);
    }

    private String legacyCode(String code) {
        if (SpringExtractionDiagnosticCodes.SOURCE_ROOT_FALLBACK.equals(code)) {
            return "spring.source_root_fallback";
        }
        if (SpringExtractionDiagnosticCodes.SOURCE_ROOT_MISSING.equals(code)) {
            return "spring.source_root_missing";
        }
        if (SpringExtractionDiagnosticCodes.PARSE_FAILURE.equals(code)) {
            return "spring.parse_failure";
        }
        if (SpringExtractionDiagnosticCodes.READ_FAILURE.equals(code)) {
            return "spring.read_failure";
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

    static String relativize(Path root, Path path) {
        Path absoluteRoot = root.toAbsolutePath().normalize();
        Path absolutePath = path.toAbsolutePath().normalize();
        if (absolutePath.startsWith(absoluteRoot)) {
            return absoluteRoot.relativize(absolutePath).toString();
        }
        return path.toString();
    }

    private record BeanCandidate(
            String beanName,
            List<String> aliases,
            String sourceKind,
            String declaringClass,
            String factoryMethod,
            String returnType,
            String returnTypeQualifiedName,
            String targetJavaQualifiedName,
            String annotationType,
            SourceRoot sourceRoot,
            Path file,
            Evidence evidence,
            String generationId
    ) {
        private BeanCandidate {
            aliases = List.copyOf(aliases == null ? List.of() : aliases);
        }
    }

    record SourceRoot(Path projectRoot, Path path, String relativePath, String module, boolean testScope,
            String rootKind) {
    }

    private record SourceRootResolution(Path projectRoot, List<SourceRoot> roots, List<Diagnostic> diagnostics) {
        private SourceRootResolution {
            roots = List.copyOf(roots == null ? List.of() : roots);
            diagnostics = List.copyOf(diagnostics == null ? List.of() : diagnostics);
        }
    }
}
