package io.effective.retrieval.core.runtime.service;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.GenerationFreshnessState;
import io.effective.retrieval.core.api.model.RetrievalStatus;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Feature 337 (T011, SC-005) — the {@code RetrievalStatus.freshness} string → {@link
 * GenerationFreshnessState} mapping, asserted as a WHOLE TABLE.
 *
 * <p>Only the {@code PARTIAL} row changes in this feature (FR-002a). The other four rows are asserted
 * because they are the regression risk: the fix edits a {@code switch} whose {@code default} arm
 * previously absorbed {@code PARTIAL}, and a careless edit to that arm silently reclassifies every
 * unknown freshness value too.
 *
 * <p>Before this feature the {@code PARTIAL} string fell through {@code default} to
 * {@code NOT_INDEXED}, which meant {@code GenerationFreshnessState.PARTIAL} was a member no production
 * path could produce, AND that all three pre-existing PARTIAL causes — missing Lucene/snapshot pieces,
 * missing Lucene generation metadata, and generation drift — were reported to {@code impact} as "not
 * indexed" while the walk returned real hops. A result cannot honestly label itself un-indexed and
 * carry evidence at the same time.
 */
class ImpactFreshnessMappingTest {

    private static GenerationFreshnessState map(String freshness) {
        return new RetrievalService()
                .impactFreshness(new RetrievalStatus("gen-1", "gen-1", freshness, List.of()));
    }

    @Test
    void freshMapsToCurrent() {
        assertThat(map("FRESH")).isEqualTo(GenerationFreshnessState.CURRENT);
    }

    @Test
    void currentMapsToCurrent() {
        assertThat(map("CURRENT")).isEqualTo(GenerationFreshnessState.CURRENT);
    }

    @Test
    void staleMapsToStale() {
        assertThat(map("STALE")).isEqualTo(GenerationFreshnessState.STALE);
    }

    @Test
    void partialMapsToPartialNotNotIndexed() {
        // The FR-002a fix. Before this feature the assertion below read NOT_INDEXED.
        assertThat(map("PARTIAL")).isEqualTo(GenerationFreshnessState.PARTIAL);
    }

    @Test
    void notIndexedMapsToNotIndexed() {
        assertThat(map("NOT_INDEXED")).isEqualTo(GenerationFreshnessState.NOT_INDEXED);
    }

    @Test
    void invalidMapsToInvalidNotNotIndexed() {
        // Feature 345 (T068 / research D15). Letting INVALID fall through `default` would report a bound,
        // readable, honestly-labelled generation to `impact` as "not indexed" — US4's contradiction under
        // a new name, and the exact defect FR-002a fixed for PARTIAL one feature earlier.
        assertThat(map("INVALID")).isEqualTo(GenerationFreshnessState.INVALID);
    }

    @Test
    void failedStaysInTheDefaultArm() {
        // Feature 345 (FR-029 / research D15): `FAILED` is deliberately NOT given a case. It is produced
        // only by the concurrent-call stub, which binds no generation of its own, so `NOT_INDEXED` remains
        // the conservative answer and this feature does not change it.
        assertThat(map("FAILED")).isEqualTo(GenerationFreshnessState.NOT_INDEXED);
    }

    @Test
    void anUnrecognisedFreshnessStillFallsBackToNotIndexed() {
        // The default arm must keep absorbing genuinely unknown values — the conservative answer for a
        // string this build does not understand is "you cannot rely on this index", not PARTIAL.
        assertThat(map("SOMETHING_A_FUTURE_BUILD_EMITS"))
                .isEqualTo(GenerationFreshnessState.NOT_INDEXED);
    }
}
