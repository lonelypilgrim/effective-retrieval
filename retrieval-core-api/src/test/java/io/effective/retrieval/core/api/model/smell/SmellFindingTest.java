package io.effective.retrieval.core.api.model.smell;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.effective.retrieval.core.api.model.Confidence;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 236 (T001/T002): unit tests for the typed {@link SmellFinding} contract + {@link SmellEvidence}.
 * Pins the deterministic {@code smellId} (kind + sorted subjects joined by ':'), the source-vs-structural
 * evidence shapes (structural carries NO file:line and says so, per the constitution evidence rule), the
 * severityBand ordering (cycle/unstable warning > hub info), and the confidence worst-of selection.
 */
class SmellFindingTest {

    @Test
    void smellIdIsKindPlusSortedSubjectsJoinedByColon() {
        SmellFinding f = SmellFinding.of("dependency.cycle", List.of("modB", "modA"),
                List.of(SmellEvidence.structural("modA -> modB -> modA")),
                map("cycleSize", 3), Confidence.EXACT, "warning", "expl", List.of());
        // subjects sorted ASC; smellId = kind + ":" + sorted-subjects joined by ":".
        assertThat(f.subjects()).containsExactly("modA", "modB");
        assertThat(f.smellId()).isEqualTo("dependency.cycle:modA:modB");
    }

    @Test
    void twoCyclesThroughSameModuleAreDisambiguatedBySubjectSet() {
        SmellFinding a = SmellFinding.of("dependency.cycle", List.of("modA", "modB"),
                List.of(SmellEvidence.structural("x")), Map.of(), Confidence.EXACT, "warning", "e", List.of());
        SmellFinding b = SmellFinding.of("dependency.cycle", List.of("modA", "modC"),
                List.of(SmellEvidence.structural("y")), Map.of(), Confidence.EXACT, "warning", "e", List.of());
        assertThat(a.smellId()).isNotEqualTo(b.smellId());
        assertThat(a.smellId()).isEqualTo("dependency.cycle:modA:modB");
        assertThat(b.smellId()).isEqualTo("dependency.cycle:modA:modC");
    }

    @Test
    void structuralEvidenceCarriesNoFileLineAndSaysSo() {
        SmellEvidence ev = SmellEvidence.structural("modA -> modB -> modA");
        assertThat(ev.structural()).isTrue();
        assertThat(ev.detail()).isEqualTo("modA -> modB -> modA");
        assertThat(ev.path()).isNull();
        assertThat(ev.lineStart()).isNull();
        assertThat(ev.lineEnd()).isNull();
    }

    @Test
    void sourceEvidenceCarriesPathAndOneBasedLines() {
        SmellEvidence ev = SmellEvidence.source("a/B.java", 10, 20);
        assertThat(ev.structural()).isFalse();
        assertThat(ev.path()).isEqualTo("a/B.java");
        assertThat(ev.lineStart()).isEqualTo(10);
        assertThat(ev.lineEnd()).isEqualTo(20);
        assertThat(ev.detail()).isNull();
    }

    @Test
    void severityBandOrdersCycleAndUnstableAboveHub() {
        // The numeric weight used for severityBand DESC ordering: warning > info.
        assertThat(SmellFinding.severityWeight("warning"))
                .isGreaterThan(SmellFinding.severityWeight("info"));
    }

    @Test
    void metricsPreserveInsertionOrder() {
        SmellFinding f = SmellFinding.of("dependency.unstable", List.of("modA"),
                List.of(SmellEvidence.structural("d")),
                map("instability", 1.0, "rankPosition", 1, "k", 10),
                Confidence.INFERRED, "warning", "e", List.of("impact@artifactId=modA"));
        assertThat(f.metrics().keySet()).containsExactly("instability", "rankPosition", "k");
        assertThat(f.followUp()).containsExactly("impact@artifactId=modA");
        assertThat(f.confidence()).isEqualTo(Confidence.INFERRED);
    }

    @Test
    void requiresSmellKindAndSubjects() {
        assertThatThrownBy(() -> SmellFinding.of("  ", List.of("a"), List.of(), Map.of(),
                Confidence.EXACT, "info", "e", List.of()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> SmellFinding.of("dependency.hub", List.of(), List.of(), Map.of(),
                Confidence.EXACT, "info", "e", List.of()))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private static Map<String, Object> map(Object... kv) {
        java.util.LinkedHashMap<String, Object> m = new java.util.LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            m.put((String) kv[i], kv[i + 1]);
        }
        return m;
    }
}
