package io.effective.retrieval.core.api.model;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ImpactResultTest {
    @Test
    void defensivelyCopiesImpactedAndDiagnostics() {
        List<ImpactHop> impacted = new ArrayList<>(List.of(hop("java.class:OrderServiceImpl", 1)));
        List<Diagnostic> diagnostics = new ArrayList<>(List.of(diagnostic("impact.cycle_detected")));
        ImpactResult result = new ImpactResult("db.table:orders", impacted, GenerationFreshnessState.CURRENT,
                null, diagnostics);

        impacted.add(hop("java.class:OrderController", 2));
        diagnostics.add(diagnostic("impact.artifact_not_found"));

        assertThat(result.impacted()).extracting(ImpactHop::artifactId)
                .containsExactly("java.class:OrderServiceImpl");
        assertThat(result.diagnostics()).extracting(Diagnostic::code)
                .containsExactly("impact.cycle_detected");
        assertThatThrownBy(() -> result.impacted().add(hop("spring.bean:orderService", 2)))
                .isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> result.diagnostics().add(diagnostic("retrieval.stale_generation")))
                .isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void defaultsMissingCollectionsAndFreshness() {
        ImpactResult result = new ImpactResult("db.table:orders", null, null, null, null);

        assertThat(result.originArtifactId()).isEqualTo("db.table:orders");
        assertThat(result.impacted()).isEmpty();
        assertThat(result.freshnessState()).isEqualTo(GenerationFreshnessState.NOT_INDEXED);
        assertThat(result.continuation()).isNull();
        assertThat(result.diagnostics()).isEmpty();
        assertThat(result.responseConfidence().countsByBand()).isEmpty();
    }

    @Test
    void preservesContinuationAndSupportsRecordEquality() {
        ContinuationMetadata continuation = new ContinuationMetadata("Mw==", 3,
                "retrieve impact db.table:orders --cursor Mw==", List.of(), true, List.of());
        ImpactResult first = new ImpactResult("db.table:orders", List.of(hop("java.class:OrderServiceImpl", 1)),
                GenerationFreshnessState.CURRENT, continuation, List.of());
        ImpactResult second = new ImpactResult("db.table:orders", List.of(hop("java.class:OrderServiceImpl", 1)),
                GenerationFreshnessState.CURRENT, continuation, List.of());

        assertThat(first.continuation()).isEqualTo(continuation);
        assertThat(first).isEqualTo(second);
    }

    @Test
    void calculatesResponseConfidenceFromReturnedImpactHops() {
        ImpactResult result = new ImpactResult("db.table:orders", List.of(
                hop("java.class:OrderServiceImpl", 1, Confidence.INFERRED),
                hop("spring.bean:orderController", 2, Confidence.HEURISTIC)),
                GenerationFreshnessState.CURRENT, null, List.of());

        assertThat(result.responseConfidence().highest()).isEqualTo(Confidence.INFERRED);
        assertThat(result.responseConfidence().lowest()).isEqualTo(Confidence.HEURISTIC);
        assertThat(result.responseConfidence().countsByBand()).containsExactly(
                Map.entry("INFERRED", 1),
                Map.entry("HEURISTIC", 1));
    }

    @Test
    void rejectsBlankOriginArtifactId() {
        assertThatThrownBy(() -> new ImpactResult(" ", List.of(), GenerationFreshnessState.CURRENT,
                null, List.of()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("originArtifactId");
    }

    private ImpactHop hop(String artifactId, int distance) {
        return hop(artifactId, distance, Confidence.HEURISTIC);
    }

    private ImpactHop hop(String artifactId, int distance, Confidence confidence) {
        return new ImpactHop(artifactId, "java.class", artifactId.substring(artifactId.indexOf(':') + 1),
                distance, "calls", "src/Fixture.java:L1-L5", confidence);
    }

    private Diagnostic diagnostic(String code) {
        return new Diagnostic(code, DiagnosticSeverity.WARN, "Diagnostic " + code, List.of("db.table:orders"),
                "src/Fixture.java:L1", List.of(), "Inspect impact result", "generation-1",
                "impact-test", Map.of("code", code));
    }
}
