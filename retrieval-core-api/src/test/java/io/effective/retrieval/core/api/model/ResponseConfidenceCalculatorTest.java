package io.effective.retrieval.core.api.model;

import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class ResponseConfidenceCalculatorTest {
    @Test
    void calculatesBoundsAndCountsWithExplicitResponseBandOrder() {
        ResponseConfidence confidence = ResponseConfidenceCalculator.fromConfidences(List.of(
                Confidence.HEURISTIC,
                Confidence.EXACT,
                Confidence.INFERRED,
                Confidence.HEURISTIC,
                Confidence.MANUAL));

        assertThat(confidence.highest()).isEqualTo(Confidence.EXACT);
        assertThat(confidence.lowest()).isEqualTo(Confidence.MANUAL);
        assertThat(confidence.countsByBand()).containsExactly(
                org.assertj.core.api.Assertions.entry("EXACT", 1),
                org.assertj.core.api.Assertions.entry("INFERRED", 1),
                org.assertj.core.api.Assertions.entry("HEURISTIC", 2),
                org.assertj.core.api.Assertions.entry("MANUAL", 1));
    }

    @Test
    void emptyInputReturnsNeutralSummary() {
        ResponseConfidence confidence = ResponseConfidenceCalculator.fromConfidences(List.of());

        assertThat(confidence.highest()).isNull();
        assertThat(confidence.lowest()).isNull();
        assertThat(confidence.countsByBand()).isEmpty();
    }

    @Test
    void singleItemUsesSameHighestAndLowestBand() {
        ResponseConfidence confidence = ResponseConfidenceCalculator.fromConfidences(List.of(Confidence.INFERRED));

        assertThat(confidence.highest()).isEqualTo(Confidence.INFERRED);
        assertThat(confidence.lowest()).isEqualTo(Confidence.INFERRED);
        assertThat(confidence.countsByBand()).containsExactly(
                org.assertj.core.api.Assertions.entry("INFERRED", 1));
    }

    @Test
    void derivesLowestArtifactEvidenceConfidence() {
        Artifact artifact = new Artifact("java.class:OrderService", "java.class", "orders",
                "OrderService", "com.example.OrderService", "summary", "text",
                "src/OrderService.java:L1-L10", java.util.Map.of(), "java-plugin", "generation-1",
                List.of(
                        new Evidence("java-plugin", "src/OrderService.java", 1, 10, "class", "declaration",
                                Confidence.EXACT),
                        new Evidence("java-plugin", "src/OrderService.java", 5, 6, "call", "fallback",
                                Confidence.HEURISTIC)));

        assertThat(ResponseConfidenceCalculator.confidenceFromEvidence(artifact.evidence()))
                .isEqualTo(Confidence.HEURISTIC);
    }

    @Test
    void missingEvidenceFallsBackToHeuristic() {
        assertThat(ResponseConfidenceCalculator.confidenceFromEvidence(List.of())).isEqualTo(Confidence.HEURISTIC);
    }

    @Test
    void highCardinalityCountsRemainExact() {
        List<Confidence> confidences = java.util.stream.Stream.of(
                        java.util.Collections.nCopies(15, Confidence.EXACT),
                        java.util.Collections.nCopies(3, Confidence.INFERRED),
                        java.util.Collections.nCopies(2, Confidence.HEURISTIC))
                .flatMap(List::stream)
                .toList();

        ResponseConfidence confidence = ResponseConfidenceCalculator.fromConfidences(confidences);

        assertThat(confidence.countsByBand()).containsExactly(
                org.assertj.core.api.Assertions.entry("EXACT", 15),
                org.assertj.core.api.Assertions.entry("INFERRED", 3),
                org.assertj.core.api.Assertions.entry("HEURISTIC", 2));
    }
}
