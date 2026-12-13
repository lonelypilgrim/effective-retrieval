package io.effective.retrieval.plugin.scheduling;

import io.effective.retrieval.core.api.model.ArchitecturalRole;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.LinkExtractionScope;
import io.effective.retrieval.core.api.plugin.ArtifactExtractor;
import io.effective.retrieval.core.api.plugin.ExtractionContext;
import io.effective.retrieval.core.api.plugin.LinkContext;
import io.effective.retrieval.core.api.plugin.LinkExtractor;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * T048 (US3, TQ-005 item 17, RC-006) — the 10-sample budget caps each {@code scheduling.*} diagnostic at
 * EXACTLY 10 instances. Driven through the plugin's real {@code artifactExtractors()} /
 * {@code linkExtractors()} budget wiring:
 *
 * <ul>
 *   <li>12 placeholder methods → exactly 10 {@code scheduling.cron_placeholder_unresolved} emitted;</li>
 *   <li>12 class-absent entrypoints → exactly 10 {@code scheduling.target_unresolved};</li>
 *   <li>12 ambiguous entrypoints → exactly 10 {@code scheduling.target_ambiguous}.</li>
 * </ul>
 */
class SchedulingDiagnosticSamplingTest {

    private final SchedulingRetrievalPlugin plugin = new SchedulingRetrievalPlugin();

    private long count(List<Diagnostic> diagnostics, String code) {
        return diagnostics.stream().filter(d -> d.code().equals(code)).count();
    }

    @Test
    void placeholderDiagnosticsSampledToTen() {
        ArtifactExtractor extractor = plugin.artifactExtractors().get(0);
        ExtractionContext context = new ExtractionContext(null, query -> null);
        Path root = SchedulingFixtures.root("scheduled-many-placeholders");

        extractor.extract(root, context);

        assertThat(count(context.diagnostics(), "scheduling.cron_placeholder_unresolved")).isEqualTo(10);
    }

    @Test
    void unresolvedDiagnosticsSampledToTen() {
        List<Artifact> artifacts = new ArrayList<>();
        for (int i = 0; i < 12; i++) {
            artifacts.add(scheduledMethod("com.acme.Missing" + i, "run"));
        }
        List<Diagnostic> emitted = runLinks(artifacts);
        assertThat(count(emitted, "scheduling.target_unresolved")).isEqualTo(10);
    }

    @Test
    void ambiguousDiagnosticsSampledToTen() {
        List<Artifact> artifacts = new ArrayList<>();
        for (int i = 0; i < 12; i++) {
            String fqcn = "com.acme.Amb" + i;
            artifacts.add(scheduledMethod(fqcn, "run"));
            artifacts.add(javaMethod(fqcn, "run()"));
            artifacts.add(javaMethod(fqcn, "run(String)"));
        }
        List<Diagnostic> emitted = runLinks(artifacts);
        assertThat(count(emitted, "scheduling.target_ambiguous")).isEqualTo(10);
    }

    private List<Diagnostic> runLinks(List<Artifact> artifacts) {
        LinkExtractor extractor = plugin.linkExtractors().get(0);
        LinkContext context = new LinkContext(null, query -> null, artifacts, LinkExtractionScope.PROJECT_WIDE);
        extractor.extract(context);
        return context.diagnostics();
    }

    private static Artifact scheduledMethod(String fqcn, String method) {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("targetType", fqcn);
        fields.put("targetMethod", method);
        fields.put(ArchitecturalRole.FIELD, ArchitecturalRole.ENTRY);
        return artifact("scheduling.scheduled_method:" + fqcn + "#" + method + "()",
                "scheduling.scheduled_method", fqcn + "#" + method + "()", fields);
    }

    private static Artifact javaMethod(String fqcn, String signature) {
        return artifact("java.method:" + fqcn + "#" + signature, "java.method", fqcn + "#" + signature, Map.of());
    }

    private static Artifact artifact(String id, String kind, String qualifiedName, Map<String, Object> fields) {
        Evidence evidence = new Evidence("scheduling", "src/main/java/Synthetic.java", 1, 1, "",
                "synthetic", Confidence.EXACT);
        return new Artifact(id, kind, "root", qualifiedName, qualifiedName, id, id, "src/main/java/Synthetic.java",
                fields, "scheduling", "graph-1", List.of(evidence));
    }
}
