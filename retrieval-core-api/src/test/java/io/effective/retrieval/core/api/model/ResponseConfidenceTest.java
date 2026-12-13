package io.effective.retrieval.core.api.model;

import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ResponseConfidenceTest {
    @Test
    void neutralSummaryUsesNullBoundsAndEmptyCounts() {
        ResponseConfidence confidence = ResponseConfidence.neutral();

        assertThat(confidence.highest()).isNull();
        assertThat(confidence.lowest()).isNull();
        assertThat(confidence.countsByBand()).isEmpty();
    }

    @Test
    void storesExactBandBoundsAndCounts() {
        ResponseConfidence confidence = new ResponseConfidence(Confidence.EXACT, Confidence.HEURISTIC,
                Map.of("EXACT", 2, "HEURISTIC", 1));

        assertThat(confidence.highest()).isEqualTo(Confidence.EXACT);
        assertThat(confidence.lowest()).isEqualTo(Confidence.HEURISTIC);
        assertThat(confidence.countsByBand()).containsExactlyInAnyOrderEntriesOf(
                Map.of("EXACT", 2, "HEURISTIC", 1));
    }

    @Test
    void rejectsCountsWithoutBoundsAndNonPositiveCounts() {
        assertThatThrownBy(() -> new ResponseConfidence(null, Confidence.HEURISTIC, Map.of("HEURISTIC", 1)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("highest");

        assertThatThrownBy(() -> new ResponseConfidence(Confidence.EXACT, Confidence.EXACT, Map.of("EXACT", 0)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("positive");
    }
}
