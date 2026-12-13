package io.effective.retrieval.plugin.spring;

import com.github.javaparser.JavaParser;
import com.github.javaparser.ParserConfiguration;
import com.github.javaparser.ParseResult;
import com.github.javaparser.Position;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration;
import com.github.javaparser.ast.body.ConstructorDeclaration;
import com.github.javaparser.ast.body.FieldDeclaration;
import com.github.javaparser.ast.body.MethodDeclaration;
import com.github.javaparser.ast.body.Parameter;
import com.github.javaparser.ast.body.TypeDeclaration;
import com.github.javaparser.ast.body.VariableDeclarator;
import com.github.javaparser.ast.expr.AnnotationExpr;
import com.github.javaparser.ast.expr.Expression;
import com.github.javaparser.ast.expr.MemberValuePair;
import com.github.javaparser.ast.expr.NormalAnnotationExpr;
import com.github.javaparser.ast.expr.SingleMemberAnnotationExpr;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.EvidencePrecision;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.model.ProjectProfileRootKinds;
import io.effective.retrieval.core.api.model.ProjectProfileRootResolver;
import io.effective.retrieval.core.api.plugin.LinkContext;
import io.effective.retrieval.core.api.plugin.LinkExtractor;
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

public class SpringInjectionLinkExtractor implements LinkExtractor {
    private static final String PRODUCER = "spring-beans";
    private static final String DEFAULT_GENERATION = "graph-1";

    private final ParserConfiguration parserConfiguration;
    // Feature 241 (T020): the shared per-run ParseService; null on the standalone/test path. Sequential
    // coordinator loops make a transient per-run field safe.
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
            "Autowired", "Inject", "Resource", "Qualifier"
    };

    public SpringInjectionLinkExtractor() {
        this(new ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17));
    }

    SpringInjectionLinkExtractor(ParserConfiguration parserConfiguration) {
        this.parserConfiguration = parserConfiguration;
    }

    @Override
    public List<Link> extract(LinkContext context) {
        this.parseService = io.effective.retrieval.javaparse.ParseService.forRun(context);
        try {
            return extractLinks(context);
        } finally {
            this.parseService = null;
        }
    }

    private List<Link> extractLinks(LinkContext context) {
        ProjectProfile profile = context.projectProfile();
        Path projectRoot = profile.projectRoot().toAbsolutePath().normalize();
        String generationId = generationId(profile);
        SpringBeanIndex index = SpringBeanIndex.from(context.artifacts());
        List<Link> links = new ArrayList<>();
        for (Artifact bean : index.beans()) {
            configuredAsLink(bean, index, generationId).ifPresentOrElse(links::add, () -> context.emit(
                    diagnostic(SpringExtractionDiagnosticCodes.CONFIGURED_AS_UNRESOLVED, DiagnosticSeverity.WARN,
                            "Spring bean Java target is missing: " + bean.id(), bean.id(),
                            SpringBeanIndex.stringField(bean, "targetJavaQualifiedName").orElse(bean.qualifiedName()),
                            firstEvidence(bean), "Index the java-source plugin artifacts for this bean target.",
                            generationId, Map.of("targetJavaQualifiedName",
                                    SpringBeanIndex.stringField(bean, "targetJavaQualifiedName").orElse(bean.qualifiedName())))));
        }
        for (SourceRoot sourceRoot : sourceRoots(projectRoot, profile)) {
            for (Path file : javaFiles(sourceRoot.path(), projectRoot, context::accepts)) {
                extractFile(projectRoot, sourceRoot, file, context, index, links, generationId);
            }
        }
        return links.stream().sorted(Comparator.comparing(Link::id)).toList();
    }

    public List<Link> extract(List<Artifact> artifacts) {
        Path projectRoot = Path.of(".").toAbsolutePath().normalize();
        ProjectProfile profile = new ProjectProfile("legacy", projectRoot, List.of(), List.of(), Map.of(), List.of(),
                Map.of(), DEFAULT_GENERATION);
        return extract(new LinkContext(profile, query -> null, artifacts, null));
    }

    private Optional<Link> configuredAsLink(Artifact bean, SpringBeanIndex index, String generationId) {
        Optional<Artifact> target = index.javaTargetFor(bean);
        if (target.isEmpty()) {
            return Optional.empty();
        }
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("beanName", SpringBeanIndex.stringField(bean, "beanName").orElse(bean.name()));
        SpringBeanIndex.stringField(bean, "annotationType").ifPresent(value -> fields.put("annotationType", value));
        fields.put("testScope", bean.fields().getOrDefault("testScope", false));
        fields.put("targetJavaQualifiedName", target.get().qualifiedName());
        return Optional.of(new Link(bean.id() + ":configured_as:" + target.get().id(), bean.id(), target.get().id(),
                "configured_as", Confidence.EXACT, "Spring annotation bean configured as Java artifact",
                fields, PRODUCER, generationId, List.of(firstEvidence(bean))));
    }

    private void extractFile(
            Path projectRoot,
            SourceRoot sourceRoot,
            Path file,
            LinkContext context,
            SpringBeanIndex index,
            List<Link> links,
            String generationId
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
                    context.emit(sourceDiagnostic(SpringExtractionDiagnosticCodes.PARSE_FAILURE, DiagnosticSeverity.WARN,
                            "Unable to parse Java source file: " + SpringBeanArtifactExtractor.relativize(projectRoot, file),
                            projectRoot, file, "Fix Java syntax errors or exclude this source file.", generationId,
                            operationalDetails(SpringExtractionDiagnosticCodes.PARSE_FAILURE, projectRoot, sourceRoot, file,
                                    Map.of("problems", parsed.problems().stream().map(Object::toString).toList()))));
                    return;
                }
                unit = parsed.compilationUnit().orElseThrow();
            } else {
                ParseResult<CompilationUnit> result = new JavaParser(parserConfiguration).parse(file);
                if (!result.isSuccessful() || result.getResult().isEmpty()) {
                    context.emit(sourceDiagnostic(SpringExtractionDiagnosticCodes.PARSE_FAILURE, DiagnosticSeverity.WARN,
                            "Unable to parse Java source file: " + SpringBeanArtifactExtractor.relativize(projectRoot, file),
                            projectRoot, file, "Fix Java syntax errors or exclude this source file.", generationId,
                            operationalDetails(SpringExtractionDiagnosticCodes.PARSE_FAILURE, projectRoot, sourceRoot, file,
                                    Map.of("problems", result.getProblems().stream().map(Object::toString).toList()))));
                    return;
                }
                unit = result.getResult().orElseThrow();
            }
            SpringAnnotationNameResolver annotationResolver = SpringAnnotationNameResolver.from(unit);
            SpringJavaTypeResolver.FileContext fileContext = SpringJavaTypeResolver.from(unit);
            String sourcePath = SpringBeanArtifactExtractor.relativize(projectRoot, file);
            for (ClassOrInterfaceDeclaration type : unit.findAll(ClassOrInterfaceDeclaration.class)) {
                if (type.isAnnotationDeclaration()) {
                    continue;
                }
                Optional<Artifact> sourceBean = index.beanByDeclaringClass(qualifiedName(type, fileContext.packageName()));
                if (sourceBean.isEmpty()) {
                    continue;
                }
                extractConstructors(sourceBean.get(), type, annotationResolver, fileContext, sourcePath, context, index, links, generationId);
                extractFields(sourceBean.get(), type, annotationResolver, fileContext, sourcePath, context, index, links, generationId);
                extractMethods(sourceBean.get(), type, annotationResolver, fileContext, sourcePath, context, index, links, generationId);
            }
        } catch (IOException ex) {
            context.emit(sourceDiagnostic(SpringExtractionDiagnosticCodes.READ_FAILURE, DiagnosticSeverity.WARN,
                    "Unable to read Java source file: " + SpringBeanArtifactExtractor.relativize(projectRoot, file),
                    projectRoot, file, "Check file permissions and retry.", generationId,
                    operationalDetails(SpringExtractionDiagnosticCodes.READ_FAILURE, projectRoot, sourceRoot, file,
                            Map.of("exception", ex.getClass().getName(), "message",
                                    ex.getMessage() == null ? "" : ex.getMessage()))));
        }
    }

    private void extractConstructors(
            Artifact sourceBean,
            ClassOrInterfaceDeclaration type,
            SpringAnnotationNameResolver annotationResolver,
            SpringJavaTypeResolver.FileContext fileContext,
            String sourcePath,
            LinkContext context,
            SpringBeanIndex index,
            List<Link> links,
            String generationId
    ) {
        for (ConstructorDeclaration constructor : type.getConstructors()) {
            Optional<AnnotationExpr> autowired = constructor.getAnnotations().stream()
                    .filter(annotationResolver::isAutowired)
                    .findFirst();
            if (autowired.isEmpty()) {
                continue;
            }
            for (Parameter parameter : constructor.getParameters()) {
                resolveInjection(sourceBean, "constructor", parameter.getType().asString(),
                        qualifier(parameter.getAnnotations(), annotationResolver), parameter, fileContext, sourcePath, context,
                        index, links, generationId);
            }
        }
    }

    private void extractFields(
            Artifact sourceBean,
            ClassOrInterfaceDeclaration type,
            SpringAnnotationNameResolver annotationResolver,
            SpringJavaTypeResolver.FileContext fileContext,
            String sourcePath,
            LinkContext context,
            SpringBeanIndex index,
            List<Link> links,
            String generationId
    ) {
        for (FieldDeclaration field : type.getFields()) {
            if (field.getAnnotations().stream().noneMatch(annotationResolver::isAutowired)) {
                continue;
            }
            Optional<String> qualifier = qualifier(field.getAnnotations(), annotationResolver);
            for (VariableDeclarator variable : field.getVariables()) {
                resolveInjection(sourceBean, "field", variable.getType().asString(), qualifier, field, fileContext, sourcePath,
                        context, index, links, generationId);
            }
        }
    }

    private void extractMethods(
            Artifact sourceBean,
            ClassOrInterfaceDeclaration type,
            SpringAnnotationNameResolver annotationResolver,
            SpringJavaTypeResolver.FileContext fileContext,
            String sourcePath,
            LinkContext context,
            SpringBeanIndex index,
            List<Link> links,
            String generationId
    ) {
        for (MethodDeclaration method : type.getMethods()) {
            if (method.getAnnotations().stream().noneMatch(annotationResolver::isAutowired)) {
                continue;
            }
            Optional<String> methodQualifier = qualifier(method.getAnnotations(), annotationResolver);
            for (Parameter parameter : method.getParameters()) {
                resolveInjection(sourceBean, "method", parameter.getType().asString(),
                        qualifier(parameter.getAnnotations(), annotationResolver).or(() -> methodQualifier),
                        parameter, fileContext, sourcePath, context, index, links, generationId);
            }
        }
    }

    private void resolveInjection(
            Artifact sourceBean,
            String injectionKind,
            String injectionType,
            Optional<String> qualifier,
            Node evidenceNode,
            SpringJavaTypeResolver.FileContext fileContext,
            String sourcePath,
            LinkContext context,
            SpringBeanIndex index,
            List<Link> links,
            String generationId
    ) {
        if (SpringJavaTypeResolver.isExternalType(injectionType, fileContext)) {
            return;
        }
        List<String> resolvedTypes = index.javaTypeCandidates(injectionType, fileContext);
        if (qualifier.isPresent()) {
            SpringBeanIndex.Resolution qualifierResolution = index.resolveQualifier(qualifier.get());
            if (qualifierResolution.unique().isPresent()) {
                Artifact targetBean = qualifierResolution.unique().orElseThrow();
                links.add(injectsLink(sourceBean, targetBean, injectionKind, injectionType,
                        resolvedTypes.stream().findFirst().orElse(""), qualifier, evidenceNode, sourcePath, generationId));
            } else if (qualifierResolution.candidates().isEmpty()) {
                context.emit(diagnostic(SpringExtractionDiagnosticCodes.QUALIFIER_UNRESOLVED,
                        DiagnosticSeverity.WARN, "Unresolved Spring qualifier " + qualifier.get(),
                        sourceBean.id(), SpringJavaTypeResolver.normalizeSourceType(injectionType),
                        evidence(evidenceNode, sourcePath, "Unresolved Spring qualifier " + qualifier.get(), Confidence.HEURISTIC),
                        "Use a qualifier that matches exactly one bean name or alias.", generationId,
                        Map.of("qualifier", qualifier.get(), "injectionType", injectionType)));
            } else {
                context.emit(diagnostic(SpringExtractionDiagnosticCodes.INJECTION_AMBIGUOUS,
                        DiagnosticSeverity.WARN, "Ambiguous Spring qualifier " + qualifier.get(),
                        sourceBean.id(), SpringJavaTypeResolver.normalizeSourceType(injectionType),
                        evidence(evidenceNode, sourcePath, "Ambiguous Spring qualifier " + qualifier.get(), Confidence.HEURISTIC),
                        "Rename duplicate bean names or aliases before relying on qualifier links.", generationId,
                        Map.of("qualifier", qualifier.get(), "candidateIds", qualifierResolution.candidateIds())));
            }
            return;
        }
        if (resolvedTypes.isEmpty()) {
            context.emit(diagnostic(SpringExtractionDiagnosticCodes.INJECTION_UNRESOLVED,
                    DiagnosticSeverity.WARN, "Unresolved Spring injection target " + injectionType,
                    sourceBean.id(), SpringJavaTypeResolver.normalizeSourceType(injectionType),
                    evidence(evidenceNode, sourcePath, "Unresolved Spring injection target " + injectionType, Confidence.HEURISTIC),
                    "Index the target Java class and a matching Spring bean or add an explicit qualifier.",
                    generationId, Map.of("injectionType", injectionType)));
            return;
        }
        Set<String> candidateIds = new LinkedHashSet<>();
        List<Artifact> candidates = new ArrayList<>();
        for (String resolvedType : resolvedTypes) {
            for (Artifact candidate : index.resolveType(resolvedType).candidates()) {
                if (candidateIds.add(candidate.id())) {
                    candidates.add(candidate);
                }
            }
        }
        // Feature 201 (FR-006): supertype resolution is a concrete-MISS FALLBACK, consulted ONLY when the
        // concrete-type index yields ZERO candidates. It is NEVER unioned into the concrete candidate set —
        // unioning could flip a unique concrete resolution to ambiguous and SUPPRESS a working edge. The
        // resulting candidates flow through the SAME single-edge / INJECTION_AMBIGUOUS machinery below, with
        // no new diagnostic code; multi-candidate ambiguity is broken only by the @Qualifier path above.
        if (candidates.isEmpty()) {
            for (String resolvedType : resolvedTypes) {
                for (Artifact candidate : index.resolveSupertype(resolvedType).candidates()) {
                    if (candidateIds.add(candidate.id())) {
                        candidates.add(candidate);
                    }
                }
            }
        }
        if (candidates.size() == 1) {
            links.add(injectsLink(sourceBean, candidates.getFirst(), injectionKind, injectionType,
                    resolvedTypes.getFirst(), Optional.empty(), evidenceNode, sourcePath, generationId));
        } else if (candidates.isEmpty()) {
            context.emit(diagnostic(SpringExtractionDiagnosticCodes.INJECTION_UNRESOLVED,
                    DiagnosticSeverity.WARN, "No Spring bean found for injection target " + injectionType,
                    sourceBean.id(), resolvedTypes.getFirst(),
                    evidence(evidenceNode, sourcePath, "No Spring bean found for injection target " + injectionType, Confidence.HEURISTIC),
                    "Annotate a project-local bean for this type or add an explicit qualifier.", generationId,
                    Map.of("targetType", resolvedTypes.getFirst(), "injectionType", injectionType)));
        } else {
            context.emit(diagnostic(SpringExtractionDiagnosticCodes.INJECTION_AMBIGUOUS,
                    DiagnosticSeverity.WARN, "Ambiguous Spring injection target " + injectionType,
                    sourceBean.id(), resolvedTypes.getFirst(),
                    evidence(evidenceNode, sourcePath, "Ambiguous Spring injection target " + injectionType, Confidence.HEURISTIC),
                    "Add @Qualifier with a unique bean name or alias.", generationId,
                    Map.of("targetType", resolvedTypes.getFirst(),
                            "candidateIds", candidates.stream().map(Artifact::id).toList())));
        }
    }

    private Link injectsLink(
            Artifact sourceBean,
            Artifact targetBean,
            String injectionKind,
            String injectionType,
            String resolvedType,
            Optional<String> qualifier,
            Node evidenceNode,
            String sourcePath,
            String generationId
    ) {
        Evidence evidence = evidence(evidenceNode, sourcePath, "Spring " + injectionKind + " injection", Confidence.EXACT);
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("injectionKind", injectionKind);
        fields.put("injectionType", injectionType);
        if (!resolvedType.isBlank()) {
            fields.put("resolvedType", resolvedType);
        }
        qualifier.ifPresent(value -> fields.put("qualifier", value));
        fields.put("testScope", Boolean.TRUE.equals(sourceBean.fields().get("testScope"))
                || Boolean.TRUE.equals(targetBean.fields().get("testScope")));
        String id = sourceBean.id() + ":injects:" + targetBean.id() + ":L" + evidence.lineStart();
        return new Link(id, sourceBean.id(), targetBean.id(), "injects", Confidence.EXACT,
                "Spring explicit " + injectionKind + " injection", fields, PRODUCER, generationId, List.of(evidence));
    }

    private Optional<String> qualifier(List<AnnotationExpr> annotations, SpringAnnotationNameResolver resolver) {
        return annotations.stream()
                .filter(resolver::isQualifier)
                .findFirst()
                .flatMap(this::stringValue);
    }

    private Optional<String> stringValue(AnnotationExpr annotation) {
        if (annotation instanceof SingleMemberAnnotationExpr single) {
            return stringLiteral(single.getMemberValue());
        }
        if (annotation instanceof NormalAnnotationExpr normal) {
            return normal.getPairs().stream()
                    .filter(pair -> "value".equals(pair.getNameAsString()))
                    .map(MemberValuePair::getValue)
                    .findFirst()
                    .flatMap(this::stringLiteral);
        }
        return Optional.empty();
    }

    private Optional<String> stringLiteral(Expression expression) {
        return expression.isStringLiteralExpr()
                ? Optional.of(expression.asStringLiteralExpr().asString())
                : Optional.empty();
    }

    private Evidence firstEvidence(Artifact artifact) {
        return artifact.evidence().getFirst();
    }

    private Evidence evidence(Node node, String sourcePath, String reason, Confidence confidence) {
        Optional<com.github.javaparser.Range> range = node.getRange();
        if (range.isEmpty()) {
            return new Evidence(PRODUCER, sourcePath, null, null, reason, "Spring injection without parser range",
                    Confidence.HEURISTIC, EvidencePrecision.FILE_LEVEL);
        }
        Position begin = range.get().begin;
        Position end = range.get().end;
        return new Evidence(PRODUCER, sourcePath, begin.line, end.line, reason, reason, confidence,
                EvidencePrecision.EXACT_RANGE);
    }

    private Diagnostic diagnostic(
            String code,
            DiagnosticSeverity severity,
            String message,
            String affectedArtifactId,
            String sourceLocation,
            Evidence evidence,
            String action,
            String generationId,
            Map<String, Object> details
    ) {
        return new Diagnostic(code, severity, message, List.of(affectedArtifactId), sourceLocation, List.of(evidence),
                action, generationId, PRODUCER, details);
    }

    private Diagnostic sourceDiagnostic(String code, DiagnosticSeverity severity, String message, Path projectRoot,
                                        Path path, String action, String generationId, Map<String, Object> details) {
        String sourcePath = SpringBeanArtifactExtractor.relativize(projectRoot, path);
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
            return stream.filter(Files::isRegularFile)
                    .filter(path -> path.toString().endsWith(".java"))
                    .filter(path -> !isGeneratedPath(projectRoot.relativize(path)))
                    .filter(path -> accept.test(projectRoot.relativize(path).toString()))
                    .sorted(Comparator.comparing(Path::toString))
                    .toList();
        } catch (IOException ex) {
            return List.of();
        }
    }

    private List<SourceRoot> sourceRoots(Path projectRoot, ProjectProfile profile) {
        List<ProjectProfileRootResolver.ResolvedRoot> roots = ProjectProfileRootResolver.resolve(profile,
                ProjectProfileRootKinds.JAVA_SOURCE,
                ProjectProfileRootKinds.JAVA_TEST,
                ProjectProfileRootKinds.GENERATED_SOURCE);
        if (roots.isEmpty() && Files.exists(projectRoot.resolve("src/main/java"))) {
            return List.of(new SourceRoot(projectRoot.resolve("src/main/java").normalize(),
                    ProjectProfileRootKinds.JAVA_SOURCE.name()));
        }
        List<SourceRoot> result = new ArrayList<>();
        for (ProjectProfileRootResolver.ResolvedRoot root : roots) {
            Path path = projectRoot.resolve(root.path()).normalize();
            if (path.startsWith(projectRoot) && Files.exists(path)) {
                result.add(new SourceRoot(path, root.kind().name()));
            }
        }
        return result;
    }

    private Map<String, Object> operationalDetails(String code, Path projectRoot, SourceRoot sourceRoot, Path file,
            Map<String, Object> extra) {
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("path", SpringBeanArtifactExtractor.relativize(projectRoot, file));
        details.put("rootKind", sourceRoot.rootKind());
        String legacyCode = legacyCode(code);
        if (legacyCode != null) {
            details.put("legacyCode", legacyCode);
        }
        details.putAll(extra);
        return Map.copyOf(details);
    }

    private String legacyCode(String code) {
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

    /** Feature 519: java-source's published spelling, so this plugin's type names match its artifact ids. */
    private String qualifiedName(TypeDeclaration<?> type, String packageName) {
        return JavaTypeNames.qualifiedName(type, packageName);
    }

    private String generationId(ProjectProfile profile) {
        return profile == null || profile.profileHash() == null || profile.profileHash().isBlank()
                ? DEFAULT_GENERATION : profile.profileHash();
    }

    private record SourceRoot(Path path, String rootKind) {
    }
}
