package io.effective.retrieval.tests.eval.agenttask;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Feature 170 (T003) — unit coverage for the {@link AgentTaskScore} canonical constructor invariants
 * (data-model §AgentTaskScore; FR-004/FR-011/FR-012). Written FIRST (fails before {@code AgentTaskScore}
 * exists). Five+ distinct cases: list sort/copy, the two PASS invariants, blank row, out-of-range score.
 */
class AgentTaskScoreTest {

    /** (a) evidence/missing are sorted with {@code String::compareTo} and copied immutably. */
    @Test
    void canonicalCtorSortsAndImmutablyCopiesEvidenceAndMissing() {
        List<String> evidence = new java.util.ArrayList<>(List.of("z-fact", "a-fact", "m-fact"));
        AgentTaskScore score = new AgentTaskScore("row.x", false, 0.5, evidence, List.of());

        assertThat(score.evidence()).containsExactly("a-fact", "m-fact", "z-fact");
        // Mutating the source list after construction does NOT leak in (defensive copy).
        evidence.add("late");
        assertThat(score.evidence()).containsExactly("a-fact", "m-fact", "z-fact");
        // The returned list is immutable.
        assertThatThrownBy(() -> score.evidence().add("nope"))
                .isInstanceOf(UnsupportedOperationException.class);
    }

    /** Missing list is independently sorted + copied. */
    @Test
    void canonicalCtorSortsAndCopiesMissing() {
        AgentTaskScore score = new AgentTaskScore("row.x", false, 0.0,
                List.of("ev"), new java.util.ArrayList<>(List.of("z-miss", "a-miss")));
        assertThat(score.missing()).containsExactly("a-miss", "z-miss");
    }

    /** (b) FR-012 — a PASS with EMPTY evidence is rejected (a row never reports PASS without evidence). */
    @Test
    void passWithEmptyEvidenceIsRejected() {
        assertThatThrownBy(() -> new AgentTaskScore("row.x", true, 1.0, List.of(), List.of()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("evidence");
    }

    /** (c) data-model invariant — a PASS with non-empty missing is rejected (a full PASS has no misses). */
    @Test
    void passWithNonEmptyMissingIsRejected() {
        assertThatThrownBy(() -> new AgentTaskScore("row.x", true, 1.0, List.of("ev"), List.of("still-missing")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("missing");
    }

    /** A genuine full PASS (non-empty evidence, empty missing) is accepted. */
    @Test
    void genuineFullPassIsAccepted() {
        AgentTaskScore score = new AgentTaskScore("row.x", true, 1.0, List.of("ev"), List.of());
        assertThat(score.passed()).isTrue();
        assertThat(score.score()).isEqualTo(1.0);
        assertThat(score.evidence()).containsExactly("ev");
        assertThat(score.missing()).isEmpty();
    }

    /** (d) blank row is rejected. */
    @Test
    void blankRowIsRejected() {
        assertThatThrownBy(() -> new AgentTaskScore("  ", false, 0.0, List.of("ev"), List.of()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("row");
    }

    /** (d) score outside [0.0, 1.0] is rejected on both ends. */
    @Test
    void scoreOutsideUnitRangeIsRejected() {
        assertThatThrownBy(() -> new AgentTaskScore("row.x", false, 1.5, List.of("ev"), List.of()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("score");
        assertThatThrownBy(() -> new AgentTaskScore("row.x", false, -0.1, List.of("ev"), List.of()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("score");
    }

    /** A FAIL is allowed to carry both evidence (what it checked) and missing (what it lacked). */
    @Test
    void failMayCarryBothEvidenceAndMissing() {
        AgentTaskScore score = new AgentTaskScore("row.x", false, 0.66,
                List.of("present-facet"), List.of("absent-facet"));
        assertThat(score.passed()).isFalse();
        assertThat(score.evidence()).containsExactly("present-facet");
        assertThat(score.missing()).containsExactly("absent-facet");
    }
}
