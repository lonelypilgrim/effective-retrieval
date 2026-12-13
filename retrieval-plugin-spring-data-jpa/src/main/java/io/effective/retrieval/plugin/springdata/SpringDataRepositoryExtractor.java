package io.effective.retrieval.plugin.springdata;

import com.github.javaparser.JavaParser;
import com.github.javaparser.ParseResult;
import com.github.javaparser.ParserConfiguration;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.ImportDeclaration;
import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration;
import com.github.javaparser.ast.body.TypeDeclaration;
import com.github.javaparser.ast.expr.AnnotationExpr;
import com.github.javaparser.ast.expr.MemberValuePair;
import com.github.javaparser.ast.expr.NormalAnnotationExpr;
import com.github.javaparser.ast.expr.SingleMemberAnnotationExpr;
import com.github.javaparser.ast.type.ClassOrInterfaceType;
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
import io.effective.retrieval.core.api.plugin.sdk.PluginRootResolver;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

/**
 * Feature 154 — the re-parse-light {@code springdata.repository} extractor. It does a full-file JavaParser
 * parse of the {@code *.java} tree but reads ONLY interface HEADERS (the {@code extends} clause, imports,
 * type-level annotations, type parameters). It builds an {@link InterfaceHeaderIndex} over ALL parsed
 * interfaces from BOTH main and test roots (L-3 cross-root chains), runs {@link RepositoryHierarchyResolver}
 * per interface, and mints one {@code springdata.repository} per detected interface carrying
 * {@code entityType}/{@code markerType}/{@code baseRepositories}/{@code testScope} + feature-127
 * {@code location}/{@code module}/{@code searchableText}.
 *
 * <p>Parsing is bounded (per-file size cap) and tolerates malformed sources with a diagnostic, never a crash.
 * It consumes NO other plugin's artifacts (resolving the gate-1 C1 SPI/ordering hazard).
 */
public class SpringDataRepositoryExtractor implements ArtifactExtractor {

    static final String PRODUCER = SpringDataDiagnosticCodes.PRODUCER;
    private static final String DEFAULT_GENERATION = "artifacts-1";
    /** Per-file size cap (bytes) mirroring the web-xml bounded-read precedent. */
    private static final long MAX_FILE_BYTES = 2_000_000L;
    /** ParseService path only: skip files that cannot declare an interface (classes still parsed on the standalone path). */
    private static final String[] PARSE_NEEDLES = { "interface" };

    private final ParserConfiguration parserConfiguration;

    // Feature 241 (T022): shared per-run ParseService seam. Set at the start of extract(projectRoot, context)
    // and cleared in finally. Null on the standalone/test path -> the local JAVA_17 parser is used,
    // preserving fixed-level parity. Sequential coordinator loops make this transient field safe.
    private io.effective.retrieval.javaparse.ParseService parseService;

    public SpringDataRepositoryExtractor() {
        this(new ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17));
    }

    SpringDataRepositoryExtractor(ParserConfiguration parserConfiguration) {
        this.parserConfiguration = parserConfiguration;
    }

    /** Convenience for tests: extract over default Maven roots with an accept-all selector. */
    public List<Artifact> extract(Path projectRoot) {
        return extractWithDiagnostics(projectRoot, defaultProfile(projectRoot), relativePath -> true).artifacts();
    }

    @Override
    public List<Artifact> extract(Path projectRoot, ExtractionContext context) {
        this.parseService = io.effective.retrieval.javaparse.ParseService.forRun(context);
        try {
            Result result = extractWithDiagnostics(projectRoot, context.projectProfile(),
                    context.pathAwareAcceptor(projectRoot));
            result.diagnostics().forEach(context::emit);
            return result.artifacts();
        } finally {
            this.parseService = null;
        }
    }

    public Result extractWithDiagnostics(Path projectRoot, ProjectProfile profile, Predicate<String> accept) {
        Path root = resolveProjectRoot(projectRoot);
        List<Diagnostic> diagnostics = new ArrayList<>();
        List<SourceRoot> roots = resolveSourceRoots(root, profile, diagnostics);
        String generationId = generationId(profile);

        // Pass 1: parse every interface header from BOTH roots into ONE index (L-3).
        InterfaceHeaderIndex index = new InterfaceHeaderIndex();
        Map<String, ParsedInterface> parsedByFqn = new LinkedHashMap<>();
        for (SourceRoot sourceRoot : roots) {
            for (Path file : javaFiles(sourceRoot.path(), root, accept)) {
                parseFile(root, sourceRoot, file, generationId, index, parsedByFqn, diagnostics);
            }
        }

        // Pass 2: resolve + mint one springdata.repository per detected interface.
        List<Artifact> artifacts = new ArrayList<>();
        for (ParsedInterface parsed : parsedByFqn.values()) {
            RepositoryHierarchyResolver.Resolution resolution =
                    RepositoryHierarchyResolver.resolve(parsed.fqn(), index);
            if (!resolution.detected()) {
                continue;
            }
            artifacts.add(mint(parsed, resolution, generationId));
        }
        artifacts.sort(Comparator.comparing(Artifact::id));
        return new Result(List.copyOf(artifacts), List.copyOf(diagnostics));
    }

    private Artifact mint(ParsedInterface parsed, RepositoryHierarchyResolver.Resolution resolution,
            String generationId) {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("entityType", resolution.entityFqn());
        fields.put("markerType", resolution.markerType());
        fields.put("baseRepositories", resolution.baseRepositories());
        fields.put("testScope", parsed.testScope());
        // When the entity is unresolved, record WHICH honesty diagnostic the link extractor should emit
        // (entity_unresolved vs repository_hierarchy_unresolved) so the cause survives onto the served artifact.
        if (resolution.entityFqn().isEmpty() && resolution.diagnosticCode() != null) {
            fields.put("unresolvedReason", resolution.diagnosticCode());
        }

        Evidence evidence = new Evidence(PRODUCER, parsed.relativePath(), parsed.lineStart(), parsed.lineEnd(),
                "interface " + parsed.simpleName(), "Spring Data repository interface declaration",
                Confidence.EXACT, EvidencePrecision.EXACT_RANGE);
        String searchableText = searchableText(parsed.simpleName(), resolution.entityFqn());
        return new Artifact(ArtifactIds.springDataRepository(parsed.fqn()), "springdata.repository",
                parsed.module(), parsed.simpleName(), parsed.fqn(),
                "Spring Data repository " + parsed.fqn(), searchableText, parsed.relativePath(),
                Map.copyOf(fields), PRODUCER, generationId, List.of(evidence));
    }

    /**
     * M-4: repository simple name, plus the entity simple name ONLY when resolved; when {@code entityType=""}
     * the entity token is omitted cleanly (no empty/trailing token) so determinism / 130 non-collapse holds.
     */
    private static String searchableText(String repositorySimpleName, String entityFqn) {
        if (entityFqn == null || entityFqn.isBlank()) {
            return repositorySimpleName;
        }
        return repositorySimpleName + " " + GenericTypeArgSplitter.simpleName(entityFqn);
    }

    private void parseFile(Path projectRoot, SourceRoot sourceRoot, Path file, String generationId,
            InterfaceHeaderIndex index, Map<String, ParsedInterface> parsedByFqn, List<Diagnostic> diagnostics) {
        try {
            if (Files.size(file) > MAX_FILE_BYTES) {
                diagnostics.add(diagnostic(SpringDataDiagnosticCodes.FILE_TOO_LARGE, DiagnosticSeverity.INFO,
                        "Java source file exceeds the size cap; skipped: " + relativize(projectRoot, file),
                        generationId, relativize(projectRoot, file)));
                return;
            }
            if (parseService != null
                    && !io.effective.retrieval.javaparse.SourceNeedles.containsAny(file, parseService.parseMaxFileBytes(), PARSE_NEEDLES)) {
                return;
            }
            CompilationUnit unit;
            if (parseService != null) {
                io.effective.retrieval.javaparse.ParsedUnit parsed = parseService.parse(file);
                if (parsed.skippedTooLarge()) {
                    return;
                }
                if (!parsed.success() || parsed.compilationUnit().isEmpty()) {
                    diagnostics.add(diagnostic(SpringDataDiagnosticCodes.PARSE_FAILURE, DiagnosticSeverity.WARN,
                            "Unable to parse Java source file: " + relativize(projectRoot, file), generationId,
                            relativize(projectRoot, file)));
                    return;
                }
                unit = parsed.compilationUnit().orElseThrow();
            } else {
                ParseResult<CompilationUnit> result = new JavaParser(parserConfiguration).parse(file);
                if (!result.isSuccessful() || result.getResult().isEmpty()) {
                    diagnostics.add(diagnostic(SpringDataDiagnosticCodes.PARSE_FAILURE, DiagnosticSeverity.WARN,
                            "Unable to parse Java source file: " + relativize(projectRoot, file), generationId,
                            relativize(projectRoot, file)));
                    return;
                }
                unit = result.getResult().orElseThrow();
            }
            String packageName = unit.getPackageDeclaration()
                    .map(declaration -> declaration.getName().asString()).orElse("");
            List<ImportDeclaration> imports = unit.getImports();
            for (ClassOrInterfaceDeclaration type : unit.findAll(ClassOrInterfaceDeclaration.class)) {
                if (!type.isInterface()) {
                    continue;
                }
                indexInterface(projectRoot, sourceRoot, file, packageName, imports, type, index, parsedByFqn);
            }
        } catch (IOException ex) {
            diagnostics.add(diagnostic(SpringDataDiagnosticCodes.PARSE_FAILURE, DiagnosticSeverity.WARN,
                    "Unable to read Java source file: " + relativize(projectRoot, file), generationId,
                    relativize(projectRoot, file)));
        } catch (RuntimeException ex) {
            diagnostics.add(diagnostic(SpringDataDiagnosticCodes.PARSE_FAILURE, DiagnosticSeverity.WARN,
                    "Unable to traverse Java source file: " + relativize(projectRoot, file), generationId,
                    relativize(projectRoot, file)));
        }
    }

    private void indexInterface(Path projectRoot, SourceRoot sourceRoot, Path file, String packageName,
            List<ImportDeclaration> imports, ClassOrInterfaceDeclaration type, InterfaceHeaderIndex index,
            Map<String, ParsedInterface> parsedByFqn) {
        String fqn = qualifiedName(type, packageName);
        List<String> extendsTypes = type.getExtendedTypes().stream()
                .map(ClassOrInterfaceType::asString).map(SpringDataRepositoryExtractor::normalizeType).toList();
        Map<String, List<String>> importMap = importMap(imports);
        List<String> annotations = type.getAnnotations().stream()
                .map(annotation -> annotation.getName().asString()).toList();
        Map<String, Map<String, String>> annotationValues = annotationValues(type.getAnnotations());
        List<String> typeParamNames = type.getTypeParameters().stream()
                .map(p -> p.getNameAsString()).toList();
        boolean testScope = sourceRoot.testScope();

        InterfaceHeader header = new InterfaceHeader(fqn, extendsTypes, importMap, annotations, annotationValues,
                typeParamNames, packageName, testScope);
        index.add(header);

        int lineStart = type.getName().getBegin().map(p -> p.line).orElse(1);
        int lineEnd = type.getName().getEnd().map(p -> p.line).orElse(lineStart);
        parsedByFqn.putIfAbsent(fqn, new ParsedInterface(fqn, type.getNameAsString(), relativize(projectRoot, file),
                sourceRoot.module(), testScope, lineStart, lineEnd));
    }

    // ---- header parsing helpers (mirror JavaDeclarationArtifactFactory shapes) ----

    private static String normalizeType(String value) {
        return value.replaceAll("\\s+", "");
    }

    private static Map<String, List<String>> importMap(List<ImportDeclaration> imports) {
        List<String> normal = new ArrayList<>();
        List<String> statics = new ArrayList<>();
        List<String> wildcards = new ArrayList<>();
        for (ImportDeclaration declaration : imports) {
            String name = declaration.getNameAsString() + (declaration.isAsterisk() ? ".*" : "");
            if (declaration.isAsterisk()) {
                wildcards.add((declaration.isStatic() ? "static " : "") + name);
            } else if (declaration.isStatic()) {
                statics.add(name);
            } else {
                normal.add(name);
            }
        }
        return Map.of("normal", normal, "static", statics, "wildcard", wildcards);
    }

    /** Per-annotation member→value map (e.g. {@code RepositoryDefinition -> {domainClass -> "Metric.class"}}). */
    private static Map<String, Map<String, String>> annotationValues(List<AnnotationExpr> annotations) {
        Map<String, Map<String, String>> result = new LinkedHashMap<>();
        for (AnnotationExpr annotation : annotations) {
            String name = annotation.getNameAsString();
            Map<String, String> members = result.computeIfAbsent(name, k -> new LinkedHashMap<>());
            if (annotation instanceof SingleMemberAnnotationExpr single) {
                members.put("value", single.getMemberValue().toString());
            } else if (annotation instanceof NormalAnnotationExpr normal) {
                for (MemberValuePair pair : normal.getPairs()) {
                    members.put(pair.getNameAsString(), pair.getValue().toString());
                }
            }
        }
        return result;
    }

    /**
     * Mirrors java-source's {@code JavaTypeNames.qualifiedName} (this plugin depends on java-source only for
     * tests): feature 519 spells a type under every enclosing type declaration, through method bodies,
     * initializers and anonymous bodies, so a local type matches the id java-source mints.
     */
    private static String qualifiedName(TypeDeclaration<?> type, String packageName) {
        List<String> names = new ArrayList<>();
        for (Node current = type; current != null; current = current.getParentNode().orElse(null)) {
            if (current instanceof TypeDeclaration<?> declaration) {
                names.add(0, declaration.getNameAsString());
            }
        }
        String joined = String.join(".", names);
        return packageName == null || packageName.isBlank() ? joined : packageName + "." + joined;
    }

    // ---- root resolution (mirrors JpaEntityExtractor; main + test, testScope per root) ----

    private List<SourceRoot> resolveSourceRoots(Path projectRoot, ProjectProfile profile,
            List<Diagnostic> diagnostics) {
        List<SourceRoot> roots = new ArrayList<>();
        PluginRootResolver.ResolvedScope pluginScope = PluginRootResolver.resolveScope(
                profile, PRODUCER, projectRoot, List.of(), diagnostics::add);
        if (!pluginScope.roots().isEmpty()) {
            for (PluginRootResolver.ResolvedRoot configuredRoot : pluginScope.roots()) {
                if (configuredRoot.included()) {
                    roots.add(sourceRoot(projectRoot, configuredRoot.path(), configuredRoot.relativePath(),
                            isTestRoot(configuredRoot.relativePath())));
                }
            }
            return roots;
        }
        List<ProjectProfileRootResolver.ResolvedRoot> configuredRoots = ProjectProfileRootResolver.resolve(profile,
                ProjectProfileRootKinds.JAVA_SOURCE, ProjectProfileRootKinds.JAVA_TEST,
                ProjectProfileRootKinds.GENERATED_SOURCE);
        if (configuredRoots.isEmpty()) {
            for (String fallback : List.of("src/main/java", "src/test/java")) {
                Path sourceRoot = projectRoot.resolve(fallback).normalize();
                if (Files.exists(sourceRoot)) {
                    roots.add(sourceRoot(projectRoot, sourceRoot, fallback, isTestRoot(fallback)));
                }
            }
            return roots;
        }
        for (ProjectProfileRootResolver.ResolvedRoot configuredRoot : configuredRoots) {
            Path sourceRoot = projectRoot.resolve(configuredRoot.path()).normalize();
            if (sourceRoot.startsWith(projectRoot) && Files.exists(sourceRoot)) {
                boolean testScope = ProjectProfileRootKinds.JAVA_TEST.equals(configuredRoot.kind())
                        || isTestRoot(configuredRoot.path());
                roots.add(sourceRoot(projectRoot, sourceRoot, configuredRoot.path(), testScope));
            }
        }
        return roots;
    }

    private SourceRoot sourceRoot(Path projectRoot, Path sourceRoot, String relativePath, boolean testScope) {
        String normalized = relativePath.replace('\\', '/');
        int src = normalized.indexOf("/src/");
        String module = "root";
        if (src > 0) {
            int previous = normalized.lastIndexOf('/', src - 1);
            module = normalized.substring(previous + 1, src);
        }
        return new SourceRoot(sourceRoot, module, testScope);
    }

    private boolean isTestRoot(String relativePath) {
        String normalized = relativePath.replace('\\', '/');
        return normalized.contains("/test/") || normalized.startsWith("src/test") || normalized.endsWith("/test");
    }

    private List<Path> javaFiles(Path root, Path projectRoot, Predicate<String> accept) {
        if (!Files.exists(root)) {
            return List.of();
        }
        try (var stream = Files.walk(root)) {
            return stream.filter(path -> path.toString().endsWith(".java"))
                    .filter(path -> !isGeneratedPath(projectRoot.relativize(path)))
                    .filter(path -> accept.test(projectRoot.relativize(path).toString().replace('\\', '/')))
                    .sorted()
                    .toList();
        } catch (IOException ex) {
            return List.of();
        }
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
        return Files.exists(parentRelative)
                ? parentRelative.toAbsolutePath().normalize()
                : projectRoot.toAbsolutePath().normalize();
    }

    private static String relativize(Path projectRoot, Path file) {
        try {
            return projectRoot.toAbsolutePath().normalize()
                    .relativize(file.toAbsolutePath().normalize()).toString().replace('\\', '/');
        } catch (IllegalArgumentException ex) {
            return file.toString().replace('\\', '/');
        }
    }

    private String generationId(ProjectProfile profile) {
        return profile == null || profile.profileHash() == null || profile.profileHash().isBlank()
                ? DEFAULT_GENERATION : profile.profileHash();
    }

    private ProjectProfile defaultProfile(Path projectRoot) {
        Path root = resolveProjectRoot(projectRoot);
        return new ProjectProfile("springdata-default", root, List.of(), List.of(), Map.of(), List.of(), Map.of(),
                DEFAULT_GENERATION);
    }

    private static Diagnostic diagnostic(String code, DiagnosticSeverity severity, String message,
            String generationId, String relativePath) {
        return new Diagnostic(code, severity, message, List.of(), relativePath, List.of(),
                "Inspect the source file or exclude it from indexing.", generationId, PRODUCER,
                Map.of("path", relativePath));
    }

    private record SourceRoot(Path path, String module, boolean testScope) {
    }

    private record ParsedInterface(String fqn, String simpleName, String relativePath, String module,
            boolean testScope, int lineStart, int lineEnd) {
    }

    public record Result(List<Artifact> artifacts, List<Diagnostic> diagnostics) {
        public Result {
            artifacts = List.copyOf(artifacts == null ? List.of() : artifacts);
            diagnostics = List.copyOf(diagnostics == null ? List.of() : diagnostics);
        }
    }
}
