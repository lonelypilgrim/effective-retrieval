package io.effective.retrieval.core.runtime.fixcontext.packing;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 156 (T009 / FR-009/G2-H4) — the PINNED {@link PackingEvidence} shape
 * {@code {scoreBasis, kept, dropped, minKeptScore, maxDroppedScore, byteTrimmed, topDropped(≤5, score desc
 * then id), weights, configWarnings}}; the CLOSED {@code scoreBasis} enum incl. the degenerate
 * {@code "confidence"}/{@code "none"} values; {@code topDropped} bounded + deterministically ordered; and a
 * builder yielding ABSENT (null) when the list did not truncate (H-4 byte-identity).
 */
class PackingEvidenceTest {

    @Test
    void scoreBasisEnumIsClosedAndIncludesDegenerateValues() {
        assertThat(PackingEvidence.SCORE_BASES).containsExactlyInAnyOrder(
                "multiplicity", "multiplicity+confidence", "multiplicity+role",
                "multiplicity+confidence+role", "confidence", "none");
    }

    @Test
    void builderYieldsAbsentWhenNotTruncated() {
        // H-4: a non-truncating list produces NO evidence block (null), preserving byte-identity.
        assertThat(PackingEvidence.builder("multiplicity").truncated(false).build()).isNull();
    }

    @Test
    void builderPinsTheActiveShape() {
        PackingEvidence ev = PackingEvidence.builder("multiplicity+confidence")
                .truncated(true)
                .kept(50)
                .dropped(10)
                .minKeptScore(6000)
                .maxDroppedScore(5999)
                .byteTrimmed(0)
                .addDropped("z", 5999)
                .addDropped("a", 6000)
                .weights(Map.of("role.service", 20000))
                .configWarnings(List.of(PackingCodes.MALFORMED_SETTINGS))
                .build();
        assertThat(ev).isNotNull();
        assertThat(ev.scoreBasis()).isEqualTo("multiplicity+confidence");
        assertThat(ev.kept()).isEqualTo(50);
        assertThat(ev.dropped()).isEqualTo(10);
        assertThat(ev.minKeptScore()).isEqualTo(6000);
        assertThat(ev.maxDroppedScore()).isEqualTo(5999);
        assertThat(ev.byteTrimmed()).isZero();
        assertThat(ev.weights()).containsEntry("role.service", 20000);
        assertThat(ev.configWarnings()).containsExactly(PackingCodes.MALFORMED_SETTINGS);
    }

    @Test
    void topDroppedOrderedByScoreDescThenIdAndBoundedToFive() {
        PackingEvidence.Builder b = PackingEvidence.builder("multiplicity").truncated(true).kept(1).dropped(7);
        // add seven dropped entries out of order; the block keeps the top 5 by (score desc, id asc).
        b.addDropped("d", 30);
        b.addDropped("a", 50);
        b.addDropped("c", 50);
        b.addDropped("b", 40);
        b.addDropped("e", 20);
        b.addDropped("f", 10);
        b.addDropped("g", 5);
        PackingEvidence ev = b.build();
        assertThat(ev.topDropped()).hasSize(5);
        assertThat(ev.topDropped()).extracting(PackingEvidence.Dropped::id)
                .containsExactly("a", "c", "b", "d", "e"); // score 50(a),50(c),40(b),30(d),20(e)
        assertThat(ev.topDropped().get(0).score()).isEqualTo(50);
    }

    @Test
    void degenerateNoneBasisOmitsBoundaryScores() {
        // scoreBasis "none" (single band) → minKeptScore/maxDroppedScore are omitted (null — no varying score).
        PackingEvidence ev = PackingEvidence.builder("none")
                .truncated(true).kept(100).dropped(20)
                .addDropped("t1", 0)
                .build();
        assertThat(ev.scoreBasis()).isEqualTo("none");
        assertThat(ev.minKeptScore()).isNull();
        assertThat(ev.maxDroppedScore()).isNull();
        assertThat(ev.topDropped()).extracting(PackingEvidence.Dropped::score).containsExactly(0);
    }
}
