package io.effective.retrieval.core.api.model;

import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class RankedRetrievalResultRecordTest {
    @Test
    void preservesNormalizedScoreRankPhaseAndEvidence() {
        ArtifactLinkEvidenceRecord evidence = new ArtifactLinkEvidenceRecord("java-source", "src/main/java/Order.java",
                5, 9, EvidencePrecision.EXACT_RANGE, Confidence.EXACT, "class declaration", List.of());

        RankedRetrievalResultRecord result = new RankedRetrievalResultRecord("java.class:Order", MatchPhase.EXACT,
                1.0, 1, EvidenceStatus.PRESENT, List.of(evidence), List.of());

        assertThat(result.score()).isEqualTo(1.0);
        assertThat(result.rank()).isEqualTo(1);
        assertThat(result.phase()).isEqualTo(MatchPhase.EXACT);
        assertThat(result.evidence()).containsExactly(evidence);
    }

    @Test
    void rejectsOutOfRangeScoreAndSilentMissingEvidence() {
        assertThatThrownBy(() -> new RankedRetrievalResultRecord("java.class:Order", MatchPhase.BM25,
                1.01, 1, EvidenceStatus.MISSING, List.of(), List.of("missing")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("score");

        assertThatThrownBy(() -> new RankedRetrievalResultRecord("java.class:Order", MatchPhase.BM25,
                0.4, 1, EvidenceStatus.MISSING, List.of(), List.of()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("diagnostics");
    }
}
