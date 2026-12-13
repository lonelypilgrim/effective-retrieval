package io.effective.retrieval.plugin.maven;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.ArtifactIds;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.EvidencePrecision;
import io.effective.retrieval.core.api.plugin.ArtifactExtractor;
import io.effective.retrieval.core.api.plugin.ExtractionContext;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Feature 155 (FR-003/004/005, D-1, F1, G5, G7, G8) — mints one {@code build.maven.module} artifact per
 * reactor module iff a root {@code pom.xml} exists (D-1). The id is {@code build.maven.module:<groupId>:
 * <artifactId>} with own-GA resolved via single-level {@code <parent>} fallback (F1); the root module's
 * {@code modulePath} is the {@code "root"} sentinel (G5); {@code versionLiteral} is false for inherited/
 * {@code ${...}} versions (G8); a duplicate GA collapses first-wins by sorted modulePath (G7); an
 * unresolvable own-GA emits {@code maven.module_ga_unresolved} + NO artifact. The {@code ReactorModel} is
 * read once via the shared {@link MavenReactorReader} (the O-1 single hardened-parse path).
 */
public final class MavenModuleArtifactExtractor implements ArtifactExtractor {

    static final String KIND = "build.maven.module";
    static final String PRODUCER = MavenDiagnosticCodes.PRODUCER;
    private static final String DEFAULT_GENERATION = "artifacts-1";

    private final MavenReactorReader reader = new MavenReactorReader();

    @Override
    public List<Artifact> extract(Path projectRoot, ExtractionContext context) {
        String generationId = generationId(context);
        Result result = extractWithDiagnostics(projectRoot, generationId);
        result.diagnostics().forEach(context::emit);
        return result.artifacts();
    }

    /** Convenience for tests: default generation. */
    public Result extractWithDiagnostics(Path projectRoot) {
        return extractWithDiagnostics(projectRoot, DEFAULT_GENERATION);
    }

    public Result extractWithDiagnostics(Path projectRoot, String generationId) {
        Path root = projectRoot.toAbsolutePath().normalize();
        ReactorModel model = reader.read(root);
        List<Diagnostic> diagnostics = new ArrayList<>(model.diagnostics());
        if (model.poms().isEmpty()) {
            return new Result(List.of(), List.copyOf(diagnostics)); // D-1: pom-less → ZERO artifacts
        }

        // Deterministic dedup: sort poms by modulePath so first-wins is stable (G7).
        List<MavenReactorReader.ParsedPom> sorted = new ArrayList<>(model.poms());
        sorted.sort(Comparator.comparing(MavenReactorReader.ParsedPom::modulePath));

        Set<String> seenIds = new LinkedHashSet<>();
        List<Artifact> artifacts = new ArrayList<>();
        for (MavenReactorReader.ParsedPom pom : sorted) {
            if (pom.groupId() == null || pom.artifactId() == null) {
                diagnostics.add(diagnostic(MavenDiagnosticCodes.MODULE_GA_UNRESOLVED, DiagnosticSeverity.WARN,
                        "Maven module own GA is unresolvable (no own/parent groupId or artifactId): "
                                + pom.pomPath(), pom.pomPath(), generationId,
                        Map.of("modulePath", pom.modulePath())));
                continue;
            }
            String id = ArtifactIds.mavenModule(pom.groupId(), pom.artifactId());
            if (!seenIds.add(id)) {
                diagnostics.add(diagnostic(MavenDiagnosticCodes.DUPLICATE_MODULE_GA, DiagnosticSeverity.WARN,
                        "Two reactor poms resolve to the same module GA; first-wins (sorted modulePath): " + id,
                        pom.pomPath(), generationId,
                        Map.of("modulePath", pom.modulePath(), "moduleGa", id)));
                continue; // first-wins
            }
            if (!pom.versionLiteral() && pom.version() != null) {
                diagnostics.add(diagnostic(MavenDiagnosticCodes.VERSION_PROPERTY, DiagnosticSeverity.INFO,
                        "Maven module version is inherited or a ${property}; stored raw, never resolved: "
                                + pom.version(), pom.pomPath(), generationId,
                        Map.of("modulePath", pom.modulePath(), "version", pom.version())));
            }
            artifacts.add(mint(root, pom, id, generationId));
        }
        artifacts.sort(Comparator.comparing(Artifact::id));
        return new Result(List.copyOf(artifacts), List.copyOf(diagnostics));
    }

    private Artifact mint(Path projectRoot, MavenReactorReader.ParsedPom pom, String id, String generationId) {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put(MavenModuleFields.GROUP_ID, pom.groupId());
        fields.put(MavenModuleFields.ARTIFACT_ID, pom.artifactId());
        fields.put(MavenModuleFields.VERSION, pom.version() == null ? "" : pom.version());
        fields.put(MavenModuleFields.PACKAGING, pom.packaging());
        fields.put(MavenModuleFields.MODULE_PATH, pom.modulePath());
        if (pom.parentGa() != null) {
            fields.put(MavenModuleFields.PARENT_GA, pom.parentGa());
        }
        fields.put(MavenModuleFields.REACTOR_ROOT, pom.reactorRoot());
        fields.put(MavenModuleFields.VERSION_LITERAL, pom.versionLiteral());

        int line = declarationLine(projectRoot.resolve(pom.pomPath()));
        Evidence evidence = new Evidence(PRODUCER, pom.pomPath(), line, line,
                "<artifactId>" + pom.artifactId() + "</artifactId>",
                "Maven reactor module declaration", Confidence.EXACT, EvidencePrecision.EXACT_LINE);
        String searchableText = pom.groupId() + " " + pom.artifactId() + " " + pom.packaging();
        return new Artifact(id, KIND, pom.modulePath(), pom.artifactId(), pom.groupId() + ":" + pom.artifactId(),
                "Maven module " + pom.groupId() + ":" + pom.artifactId(), searchableText, pom.pomPath(),
                Map.copyOf(fields), PRODUCER, generationId, List.of(evidence));
    }

    /** Deterministic 1-based line of the pom's {@code <artifactId>} declaration; 1 when not found. */
    private static int declarationLine(Path pom) {
        try {
            List<String> lines = Files.readAllLines(pom);
            for (int i = 0; i < lines.size(); i++) {
                if (lines.get(i).contains("<artifactId>")) {
                    return i + 1;
                }
            }
        } catch (IOException ignored) {
            // fall through to line 1
        }
        return 1;
    }

    private static String generationId(ExtractionContext context) {
        if (context == null || context.projectProfile() == null
                || context.projectProfile().profileHash() == null
                || context.projectProfile().profileHash().isBlank()) {
            return DEFAULT_GENERATION;
        }
        return context.projectProfile().profileHash();
    }

    private static Diagnostic diagnostic(String code, DiagnosticSeverity severity, String message,
            String sourceLocation, String generationId, Map<String, Object> details) {
        return new Diagnostic(code, severity, message, List.of(), sourceLocation, List.of(),
                "Inspect the pom.xml or exclude it from indexing.", generationId, PRODUCER, details);
    }

    public record Result(List<Artifact> artifacts, List<Diagnostic> diagnostics) {
        public Result {
            artifacts = List.copyOf(artifacts == null ? List.of() : artifacts);
            diagnostics = List.copyOf(diagnostics == null ? List.of() : diagnostics);
        }
    }
}
