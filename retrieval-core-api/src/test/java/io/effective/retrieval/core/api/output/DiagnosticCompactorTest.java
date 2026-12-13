package io.effective.retrieval.core.api.output;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.Evidence;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 130 (T010 / review-I1): {@link DiagnosticCompactor} maps the {@link Diagnostic} record to a
 * Map so the serializer's Rule 1 can strip its own null/empty fields (records are NOT walked by
 * {@code stripEmpties}). Verifies the verbatim fields, the distinct {@code sourceLocation} diagnostic
 * field is kept, and embedded {@code evidence} is projected to the compact {@link EvidenceSummary}.
 */
class DiagnosticCompactorTest {

    @Test
    void nullAndEmptyYieldNull() {
        assertThat(DiagnosticCompactor.compact(null)).isNull();
        assertThat(DiagnosticCompactor.compact(List.of())).isNull();
    }

    @Test
    void mapsVerbatimFieldsAndKeepsDiagnosticSourceLocation() {
        Diagnostic d = new Diagnostic(
                "graph.cycle", DiagnosticSeverity.WARN, "cycle detected",
                List.of("java.method:A#a()"), "Graph.java:L5", List.of(),
                "break the cycle", "gen-9", "graph-plugin", Map.of("depth", 3));

        Map<String, Object> m = DiagnosticCompactor.toMap(d);

        assertThat(m).containsEntry("code", "graph.cycle")
                .containsEntry("severity", "WARN")
                .containsEntry("message", "cycle detected")
                .containsEntry("affectedArtifactIds", List.of("java.method:A#a()"))
                .containsEntry("sourceLocation", "Graph.java:L5")
                .containsEntry("recommendedAction", "break the cycle")
                .containsEntry("generationId", "gen-9")
                .containsEntry("producer", "graph-plugin")
                .containsEntry("details", Map.of("depth", 3));
        // No evidence list ⇒ no evidence key (EvidenceSummary.of returned null).
        assertThat(m).doesNotContainKey("evidence");
    }

    @Test
    void projectsEmbeddedEvidenceToSummary() {
        Diagnostic d = new Diagnostic(
                "link.unresolved", DiagnosticSeverity.INFO, "unresolved link",
                List.of(), null, List.of(
                        new Evidence("p", "X.java", 1, 2, null, "weak", Confidence.HEURISTIC),
                        new Evidence("p", "Y.java", 3, 4, null, "strong", Confidence.EXACT)),
                null, "gen-1", "link-plugin", Map.of());

        Map<String, Object> m = DiagnosticCompactor.toMap(d);

        @SuppressWarnings("unchecked")
        Map<String, Object> evidence = (Map<String, Object>) m.get("evidence");
        assertThat(evidence).containsEntry("count", 2).containsEntry("bestConfidence", "EXACT");
        @SuppressWarnings("unchecked")
        Map<String, Object> primary = (Map<String, Object>) evidence.get("primary");
        assertThat(primary).containsEntry("path", "Y.java");
    }
}
