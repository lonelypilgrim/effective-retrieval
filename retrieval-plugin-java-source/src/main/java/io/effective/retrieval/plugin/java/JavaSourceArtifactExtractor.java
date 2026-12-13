package io.effective.retrieval.plugin.java;

import com.github.javaparser.JavaParser;
import com.github.javaparser.ParserConfiguration;
import com.github.javaparser.ParseResult;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.body.TypeDeclaration;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.EvidencePrecision;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.sdk.SecretValueRedactor;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

public class JavaSourceArtifactExtractor {
    private static final String PRODUCER = "java-source";
    private static final String GENERATION = "artifacts-1";

    private final JavaSourceRootResolver rootResolver;
    private final ParserConfiguration parserConfiguration;

    public JavaSourceArtifactExtractor() {
        this(new JavaSourceRootResolver(), new ParserConfiguration()
                .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17));
    }

    JavaSourceArtifactExtractor(JavaSourceRootResolver rootResolver, ParserConfiguration parserConfiguration) {
        this.rootResolver = rootResolver;
        this.parserConfiguration = parserConfiguration;
    }

    public List<Artifact> extract(Path projectRoot) {
        return extractWithDiagnostics(projectRoot).artifacts();
    }

    public JavaSourceExtractionResult extractWithDiagnostics(Path projectRoot) {
        return extractWithDiagnostics(projectRoot, null);
    }

    public JavaSourceExtractionResult extractWithDiagnostics(Path projectRoot, ProjectProfile profile) {
        return extractWithDiagnostics(projectRoot, profile, relativePath -> true);
    }

    // Feature 098: the project-wide file-selection predicate (ExtractionContext.accepts), applied to
    // each candidate .java file before parsing so excluded files produce no artifacts.
    public JavaSourceExtractionResult extractWithDiagnostics(Path projectRoot, ProjectProfile profile,
            java.util.function.Predicate<String> accept) {
        return extractWithDiagnostics(projectRoot, profile, accept, null);
    }

    /**
     * Feature 241 (T018/FR-002): the indexing-path overload. When {@code parseService} is non-null the
     * shared {@link ParseService} (resolved language level + per-run single-parse cache) is used instead
     * of the local {@code JAVA_17} parser; a parse failure also feeds the recall-miss detector (T025,
     * FR-013). When null (standalone/unit-test calls) behavior is byte-identical to before (local parser
     * at the configured level) — preserving fixed-level parity (FR-004/SC-002a).
     */
    public JavaSourceExtractionResult extractWithDiagnostics(Path projectRoot, ProjectProfile profile,
            java.util.function.Predicate<String> accept,
            io.effective.retrieval.javaparse.ParseService parseService) {
        return extractWithDiagnostics(projectRoot, profile, accept, parseService, null);
    }

    /**
     * Feature 241 (T037/FR-006b): the ASM-enriched indexing overload. When {@code enricher} is non-null
     * the class-artifact factory queries it by FQN and merges bytecode-derived supertype/interface/
     * annotation facts ADDITIVELY into the class artifact ({@code enriched*} fields +
     * provenance) WITHOUT overwriting source-derived fields (FR-009) and WITHOUT creating any artifact or
     * link (topology-invariant, SC-002c). When null, behavior is exactly as the non-enriched overload.
     */
    public JavaSourceExtractionResult extractWithDiagnostics(Path projectRoot, ProjectProfile profile,
            java.util.function.Predicate<String> accept,
            io.effective.retrieval.javaparse.ParseService parseService,
            io.effective.retrieval.javaparse.spi.JavaSemanticEnricher enricher) {
        JavaSourceRootResolver.JavaSourceRootResolution resolution = rootResolver.resolve(projectRoot, profile);
        List<Artifact> artifacts = new ArrayList<>();
        List<Diagnostic> diagnostics = new ArrayList<>(resolution.diagnostics());
        for (JavaSourceRootResolver.JavaSourceRoot sourceRoot : resolution.roots()) {
            List<Pattern> redactPatterns = redactKeyPatterns(profile);
            List<Path> files = javaFiles(sourceRoot, diagnostics, resolution.projectRoot(), accept);
            Map<Path, List<Artifact>> byFile = new LinkedHashMap<>();
            Map<Path, List<Diagnostic>> diagnosticsByFile = new LinkedHashMap<>();
            // Lex the largest files first, while the in-memory artifact list is still small.
            // Emit in the original path order so snapshot/test identity stays path-sorted.
            //
            // DIAGNOSTICS ARE BUFFERED THE SAME WAY, and that is not symmetry for its own sake. The
            // first version of this loop buffered only the artifacts and passed the shared
            // `diagnostics` list straight into `extractFile`, so every parse/read/traversal failure
            // landed in FILE-SIZE order where it had been in path order. That is agent-visible:
            // `McpServerMain.filteredDiagnosticPayloads` publishes the first 30 entries in list
            // order, so on any corpus with more than 30 warnings — camel and nifi both qualify —
            // WHICH failures an agent is shown would depend on file size, and feature 164 persists
            // the same list verbatim into an unsafe plugin's snapshot, making the reorder durable.
            // No diagnostic is lost either way, which is why it survived a green build and four
            // review rounds; it is still a change on files this feature did not refuse, and the
            // whole gate here is that nothing changes except the named refusals.
            for (Path file : parseLargestFirst(files)) {
                List<Artifact> fileArtifacts = new ArrayList<>();
                List<Diagnostic> fileDiagnostics = new ArrayList<>();
                extractFile(resolution.projectRoot(), sourceRoot, file, fileArtifacts, fileDiagnostics, parseService,
                        enricher, redactPatterns);
                byFile.put(file, fileArtifacts);
                diagnosticsByFile.put(file, fileDiagnostics);
            }
            for (Path file : files) {
                artifacts.addAll(byFile.getOrDefault(file, List.of()));
                diagnostics.addAll(diagnosticsByFile.getOrDefault(file, List.of()));
            }
        }
        // Feature 241 (FR-014/SC-006): surface the run's parse-seam auto-decision diagnostics (resolved
        // language level + source, host-fallback, unsupported-backend) so every auto-decision is visible in
        // the manifest. java-source is the canonical Java producer and runs once per run, so it drains the
        // shared ParseService diagnostic list here (the LinkExtractor lane must NOT re-drain it, to avoid
        // duplication). Skipped on the null-ParseService fallback path used by standalone/unit callers.
        if (parseService != null) {
            diagnostics.addAll(parseService.diagnostics());
        }
        return new JavaSourceExtractionResult(artifacts, diagnostics);
    }

    private void extractFile(
            Path projectRoot,
            JavaSourceRootResolver.JavaSourceRoot sourceRoot,
            Path file,
            List<Artifact> artifacts,
        List<Diagnostic> diagnostics,
        io.effective.retrieval.javaparse.ParseService parseService,
        io.effective.retrieval.javaparse.spi.JavaSemanticEnricher enricher,
        List<Pattern> redactPatterns
    ) {
        try {
            CompilationUnit compilationUnit;
            if (parseService != null) {
                io.effective.retrieval.javaparse.ParsedUnit parsed = parseService.parse(file);
                if (parsed.skippedTooLarge()) {
                    return;
                }
                if (!parsed.success() || parsed.compilationUnit().isEmpty()) {
                    diagnostics.add(diagnostic(JavaExtractionDiagnosticCodes.PARSE_FAILURE, DiagnosticSeverity.WARN,
                            "Unable to parse Java source file: " + JavaSourceRootResolver.relativize(projectRoot, file),
                            projectRoot, file, "Fix Java syntax errors or exclude this source file.",
                            Map.of("path", JavaSourceRootResolver.relativize(projectRoot, file),
                                    "rootKind", sourceRoot.rootKind(),
                                    "problems", parsed.problems().stream().map(Object::toString).toList())));
                    // Feature 241 (T025/FR-013): a parse FAILURE on a file that nonetheless declares a
                    // top-level type is the recall-loss case (e.g. a language-level gap) — surface it.
                    RecallMissDetector.detect(projectRoot, file, diagnostics::add, GENERATION);
                    return;
                }
                compilationUnit = parsed.compilationUnit().orElseThrow();
            } else {
                ParseResult<CompilationUnit> result = new JavaParser(parserConfiguration).parse(file);
                if (!result.isSuccessful() || result.getResult().isEmpty()) {
                    diagnostics.add(diagnostic(JavaExtractionDiagnosticCodes.PARSE_FAILURE, DiagnosticSeverity.WARN,
                            "Unable to parse Java source file: " + JavaSourceRootResolver.relativize(projectRoot, file),
                            projectRoot, file, "Fix Java syntax errors or exclude this source file.",
                            Map.of("path", JavaSourceRootResolver.relativize(projectRoot, file),
                                    "rootKind", sourceRoot.rootKind(),
                                    "problems", result.getProblems().stream().map(Object::toString).toList())));
                    return;
                }
                compilationUnit = result.getResult().orElseThrow();
            }
            String packageName = compilationUnit.getPackageDeclaration().map(declaration -> declaration.getName().asString()).orElse("");
            JavaDeclarationArtifactFactory factory = new JavaDeclarationArtifactFactory(projectRoot, sourceRoot, file,
                    packageName, compilationUnit.getImports(), diagnostics, enricher, redactPatterns);
            for (TypeDeclaration<?> type : namedTypesFirst(compilationUnit)) {
                try {
                    artifacts.addAll(factory.artifacts(type));
                } catch (RuntimeException ex) {
                    diagnostics.add(diagnostic(JavaExtractionDiagnosticCodes.TRAVERSAL_FAILURE, DiagnosticSeverity.WARN,
                            "Unable to extract Java declaration from " + JavaSourceRootResolver.relativize(projectRoot, file),
                            projectRoot, file, "Inspect the declaration and report unsupported Java syntax if reproducible.",
                            Map.of("exception", ex.getClass().getName(), "message", ex.getMessage() == null ? "" : ex.getMessage())));
                }
            }
        } catch (IOException ex) {
            diagnostics.add(diagnostic(JavaExtractionDiagnosticCodes.READ_FAILURE, DiagnosticSeverity.WARN,
                    "Unable to read Java source file: " + JavaSourceRootResolver.relativize(projectRoot, file),
                    projectRoot, file, "Check file permissions and retry.",
                    Map.of("path", JavaSourceRootResolver.relativize(projectRoot, file),
                            "rootKind", sourceRoot.rootKind(),
                            "exception", ex.getClass().getName(),
                            "message", ex.getMessage() == null ? "" : ex.getMessage())));
        }
    }

    /**
     * Feature 519: a type declared in a body is stored under its enclosing type, so a local {@code Inner} in a method
     * of {@code Outer} and a member {@code Outer.Inner} share one id. The indexing coordinator keeps the first
     * occurrence of an id within a file and reports the rest as {@code index.duplicate_artifact_merged}. Emitting
     * every type outside a body before any type inside one makes the member (and its members) the survivor wherever
     * the two are declared in the file. The order is otherwise the source order, so a file without local types is
     * unchanged.
     */
    static List<TypeDeclaration<?>> namedTypesFirst(CompilationUnit compilationUnit) {
        List<TypeDeclaration<?>> ordered = new ArrayList<>();
        List<TypeDeclaration<?>> scoped = new ArrayList<>();
        for (TypeDeclaration<?> type : compilationUnit.findAll(TypeDeclaration.class)) {
            (JavaDeclarationArtifactFactory.isScopedType(type) ? scoped : ordered).add(type);
        }
        ordered.addAll(scoped);
        return ordered;
    }

    private static List<Path> parseLargestFirst(List<Path> files) {
        List<Path> ordered = new ArrayList<>(files);
        ordered.sort(Comparator.comparingLong(JavaSourceArtifactExtractor::sizeOf).reversed()
                .thenComparing(Path::toString));
        return ordered;
    }

    private static long sizeOf(Path file) {
        try {
            return Files.size(file);
        } catch (IOException ex) {
            return 0L;
        }
    }

    private List<Path> javaFiles(JavaSourceRootResolver.JavaSourceRoot sourceRoot, List<Diagnostic> diagnostics,
            Path projectRoot, java.util.function.Predicate<String> accept) {
        Path root = sourceRoot.path();
        if (!Files.exists(root)) {
            return List.of();
        }
        try (var stream = Files.walk(root)) {
            return stream
                    .filter(Files::isRegularFile)
                    .filter(path -> path.toString().endsWith(".java"))
                    .filter(path -> sourceRoot.rootKind().equals("generated.source")
                            || !rootResolver.isGeneratedPath(root.relativize(path)))
                    .filter(path -> accept.test(JavaSourceRootResolver.relativize(projectRoot, path)))
                    .sorted(Comparator.comparing(Path::toString))
                    .toList();
        } catch (IOException ex) {
            diagnostics.add(diagnostic(JavaExtractionDiagnosticCodes.READ_FAILURE, DiagnosticSeverity.WARN,
                    "Unable to walk Java source root: " + JavaSourceRootResolver.relativize(projectRoot, root),
                    projectRoot, root, "Check source root permissions and retry.",
                    Map.of("path", JavaSourceRootResolver.relativize(projectRoot, root),
                            "rootKind", sourceRoot.rootKind(),
                            "exception", ex.getClass().getName(),
                            "message", ex.getMessage() == null ? "" : ex.getMessage())));
            return List.of();
        }
    }

    private Diagnostic diagnostic(String code, DiagnosticSeverity severity, String message, Path projectRoot, Path path,
                                  String action, Map<String, Object> details) {
        String sourcePath = JavaSourceRootResolver.relativize(projectRoot, path);
        // Feature 338: a file-scoped extraction diagnostic — the path is real, no line exists.
        Evidence evidence = new Evidence(PRODUCER, sourcePath, null, null, code, message, Confidence.HEURISTIC,
                EvidencePrecision.FILE_LEVEL);
        Map<String, Object> mergedDetails = new LinkedHashMap<>(details);
        String legacyCode = legacyCode(code);
        if (legacyCode != null) {
            mergedDetails.put("legacyCode", legacyCode);
        }
        return new Diagnostic(code, severity, message, List.of(), sourcePath, List.of(evidence),
                action, GENERATION, PRODUCER, Map.copyOf(mergedDetails));
    }

    private String legacyCode(String code) {
        if (JavaExtractionDiagnosticCodes.PARSE_FAILURE.equals(code)) {
            return "java.parse_failure";
        }
        if (JavaExtractionDiagnosticCodes.READ_FAILURE.equals(code)) {
            return "java.read_failure";
        }
        return null;
    }

    /**
     * Feature 298 (FR-007): resolve {@code pluginSettings.java-parse.redactKeyPatterns} the same way the
     * properties plugin resolves its override — blank/malformed entries revert to the 282 defaults.
     */
    @SuppressWarnings("unchecked")
    static List<Pattern> redactKeyPatterns(ProjectProfile profile) {
        if (profile == null) {
            return SecretValueRedactor.resolveKeyPatterns(null).patterns();
        }
        Map<String, Object> pluginSettings = profile.pluginSettings();
        if (pluginSettings == null) {
            return SecretValueRedactor.resolveKeyPatterns(null).patterns();
        }
        Object settings = pluginSettings.get("java-parse");
        if (!(settings instanceof Map<?, ?> block)) {
            return SecretValueRedactor.resolveKeyPatterns(null).patterns();
        }
        Object raw = ((Map<String, Object>) block).get("redactKeyPatterns");
        if (!(raw instanceof List<?> rawList)) {
            return SecretValueRedactor.resolveKeyPatterns(null).patterns();
        }
        List<String> configured = rawList.stream()
                .filter(entry -> entry instanceof String s && !s.isBlank())
                .map(entry -> (String) entry)
                .toList();
        return SecretValueRedactor.resolveKeyPatterns(configured).patterns();
    }
}
