package io.effective.retrieval.plugin.java;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.EvidencePrecision;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.model.ProjectProfileRootKinds;
import io.effective.retrieval.core.api.model.ProjectProfileRootResolver;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public class JavaSourceRootResolver {
    static final String PRODUCER = "java-source";
    static final String GENERATION = "artifacts-1";

    public JavaSourceRootResolution resolve(Path projectRoot, ProjectProfile profile) {
        Path root = resolveProjectRoot(projectRoot);
        List<JavaSourceRoot> roots = new ArrayList<>();
        List<Diagnostic> diagnostics = new ArrayList<>();
        List<ProjectProfileRootResolver.ResolvedRoot> configured = ProjectProfileRootResolver.resolve(profile,
                ProjectProfileRootKinds.JAVA_SOURCE,
                ProjectProfileRootKinds.JAVA_TEST,
                ProjectProfileRootKinds.GENERATED_SOURCE);
        if (configured.isEmpty()) {
            Path fallback = root.resolve("src/main/java").normalize();
            diagnostics.add(diagnostic(JavaExtractionDiagnosticCodes.SOURCE_ROOT_FALLBACK,
                    DiagnosticSeverity.WARN,
                    "No Java source roots configured; using src/main/java fallback.",
                    root, fallback, ProjectProfileRootKinds.JAVA_SOURCE.name(), "java",
                    "Configure projectProfile.sourceRoots.java to avoid fallback."));
            if (Files.exists(fallback)) {
                roots.add(rootInfo(root, fallback, ProjectProfileRootKinds.JAVA_SOURCE.name(), false));
            }
            return new JavaSourceRootResolution(root, roots, diagnostics);
        }
        for (ProjectProfileRootResolver.ResolvedRoot configuredRoot : configured) {
            Path sourceRoot = root.resolve(configuredRoot.path()).normalize();
            if (!sourceRoot.startsWith(root)) {
                diagnostics.add(diagnostic(JavaExtractionDiagnosticCodes.SOURCE_ROOT_MISSING,
                        DiagnosticSeverity.WARN,
                        "Configured Java source root escapes project root: " + configuredRoot.path(),
                        root, sourceRoot, configuredRoot.kind().name(), configuredRoot.configuredKey(),
                        "Use project-relative Java source roots."));
                continue;
            }
            if (!Files.exists(sourceRoot)) {
                diagnostics.add(diagnostic(JavaExtractionDiagnosticCodes.SOURCE_ROOT_MISSING,
                        DiagnosticSeverity.WARN,
                        "Configured Java source root does not exist: " + configuredRoot.path(),
                        root, sourceRoot, configuredRoot.kind().name(), configuredRoot.configuredKey(),
                        "Remove the missing root or create it."));
                continue;
            }
            roots.add(rootInfo(root, sourceRoot, configuredRoot.kind().name(), isTestRoot(configuredRoot)));
        }
        return new JavaSourceRootResolution(root, roots, diagnostics);
    }

    public boolean isGeneratedPath(Path path) {
        for (Path part : path) {
            if ("target".equals(part.toString())) {
                return true;
            }
        }
        return false;
    }

    Path resolveProjectRoot(Path projectRoot) {
        if (Files.exists(projectRoot)) {
            return projectRoot.toAbsolutePath().normalize();
        }
        Path parentRelative = Path.of("..").resolve(projectRoot).normalize();
        return Files.exists(parentRelative) ? parentRelative.toAbsolutePath().normalize() : projectRoot.toAbsolutePath().normalize();
    }

    private JavaSourceRoot rootInfo(Path projectRoot, Path sourceRoot, String rootKind, boolean testScope) {
        String relative = relativize(projectRoot, sourceRoot);
        return new JavaSourceRoot(sourceRoot, relative, moduleLabel(relative), testScope, rootKind);
    }

    private boolean isTestRoot(ProjectProfileRootResolver.ResolvedRoot configuredRoot) {
        if (ProjectProfileRootKinds.JAVA_TEST.equals(configuredRoot.kind())) {
            return true;
        }
        String normalized = configuredRoot.path().replace('\\', '/');
        return normalized.contains("/test/") || normalized.startsWith("src/test") || normalized.endsWith("/test");
    }

    private String moduleLabel(String relativeSourceRoot) {
        String normalized = relativeSourceRoot.replace('\\', '/');
        int src = normalized.indexOf("/src/");
        if (src > 0) {
            int previous = normalized.lastIndexOf('/', src - 1);
            return normalized.substring(previous + 1, src);
        }
        return "root";
    }

    private Diagnostic diagnostic(String code, DiagnosticSeverity severity, String message, Path projectRoot, Path path,
            String rootKind, String configuredKey, String action) {
        String sourcePath = relativize(projectRoot, path);
        // Feature 338: a file/root-scoped resolver diagnostic — the path is real, no line exists.
        Evidence evidence = new Evidence(PRODUCER, sourcePath, null, null, code, message, Confidence.HEURISTIC,
                EvidencePrecision.FILE_LEVEL);
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("path", sourcePath);
        details.put("rootKind", rootKind);
        details.put("configuredKey", configuredKey);
        String legacyCode = legacyCode(code);
        if (legacyCode != null) {
            details.put("legacyCode", legacyCode);
        }
        return new Diagnostic(code, severity, message, List.of(), sourcePath, List.of(evidence),
                action, GENERATION, PRODUCER, Map.copyOf(details));
    }

    private String legacyCode(String code) {
        if (JavaExtractionDiagnosticCodes.SOURCE_ROOT_FALLBACK.equals(code)) {
            return "java.source_root_fallback";
        }
        if (JavaExtractionDiagnosticCodes.SOURCE_ROOT_MISSING.equals(code)) {
            return "java.source_root_missing";
        }
        return null;
    }

    static String relativize(Path root, Path path) {
        Path absoluteRoot = root.toAbsolutePath().normalize();
        Path absolutePath = path.toAbsolutePath().normalize();
        if (absolutePath.startsWith(absoluteRoot)) {
            return absoluteRoot.relativize(absolutePath).toString();
        }
        return path.toString();
    }

    public record JavaSourceRoot(Path path, String relativePath, String module, boolean testScope, String rootKind) {
    }

    public record JavaSourceRootResolution(Path projectRoot, List<JavaSourceRoot> roots, List<Diagnostic> diagnostics) {
        public JavaSourceRootResolution {
            roots = List.copyOf(roots == null ? List.of() : roots);
            diagnostics = List.copyOf(diagnostics == null ? List.of() : diagnostics);
        }
    }
}
