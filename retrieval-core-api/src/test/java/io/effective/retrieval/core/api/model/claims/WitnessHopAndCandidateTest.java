package io.effective.retrieval.core.api.model.claims;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

/** Feature 496 (T005; data-model.md): the two new result records reject what the contract says they never carry. */
class WitnessHopAndCandidateTest {

    private static final ClaimEvidence EV = ClaimEvidence.source("java-source", "src/A.java", 3, 3);

    @Test
    void aHopRequiresAllFourComponents() {
        assertThat(new WitnessHop("a", "b", "calls", EV).evidence()).isEqualTo(EV);
        assertThatThrownBy(() -> new WitnessHop(null, "b", "calls", EV)).isInstanceOf(NullPointerException.class)
                .hasMessageContaining("from");
        assertThatThrownBy(() -> new WitnessHop("a", null, "calls", EV)).isInstanceOf(NullPointerException.class)
                .hasMessageContaining("to");
        assertThatThrownBy(() -> new WitnessHop("a", "b", null, EV)).isInstanceOf(NullPointerException.class)
                .hasMessageContaining("type");
        assertThatThrownBy(() -> new WitnessHop("a", "b", "calls", null)).isInstanceOf(NullPointerException.class)
                .hasMessageContaining("evidence");
    }

    @Test
    void aCandidateRequiresAnIdAndADistanceWithinTheBound() {
        ClaimCandidate c = new ClaimCandidate("java.method:x", null, null, 0);
        assertThat(c.qualifiedName()).isNull();
        assertThat(c.kind()).isNull();
        assertThat(new ClaimCandidate("id", "q", "k", 2).distance()).isEqualTo(2);
        assertThatThrownBy(() -> new ClaimCandidate(null, "q", "k", 1)).isInstanceOf(NullPointerException.class)
                .hasMessageContaining("id");
        assertThatThrownBy(() -> new ClaimCandidate(" ", "q", "k", 1))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("id");
        assertThatThrownBy(() -> new ClaimCandidate("id", "q", "k", -1))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("distance");
        assertThatThrownBy(() -> new ClaimCandidate("id", "q", "k", 3))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("distance");
    }
}
