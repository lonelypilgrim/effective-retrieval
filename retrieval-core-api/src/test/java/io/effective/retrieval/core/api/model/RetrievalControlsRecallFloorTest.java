package io.effective.retrieval.core.api.model;

import java.util.Set;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 295: the additive {@code recallFloor} control (18th component) — default OFF, back-compat ctor,
 * {@code withRecallFloor}, threaded false through every existing back-compat ctor and {@code defaults()}.
 */
class RetrievalControlsRecallFloorTest {

    @Test
    void defaultsRecallFloorOff() {
        assertThat(RetrievalControls.defaults().recallFloor()).isFalse();
    }

    @Test
    void backCompatSeventeenArgConstructorDefaultsRecallFloorFalse() {
        RetrievalControls controls = new RetrievalControls(0.25, 20, 32768, 8, 8, 200,
                true, Set.of(), Set.of(), DetailLevel.FULL, QueryFilters.empty(), false, false, false,
                null, Set.of(), false);
        assertThat(controls.recallFloor()).isFalse();
        assertThat(controls.implExpand()).isFalse();
    }

    @Test
    void witherFlipsOnlyRecallFloorAndPreservesEverythingElse() {
        RetrievalControls base = RetrievalControls.defaults()
                .withImplExpand(true)
                .withGraphExpand(true);
        RetrievalControls floored = base.withRecallFloor(true);

        assertThat(floored.recallFloor()).isTrue();
        assertThat(base.recallFloor()).isFalse();
        assertThat(floored.implExpand()).isTrue();
        assertThat(floored.graphExpand()).isTrue();
    }

    @Test
    void otherWithersThreadRecallFloorThrough() {
        RetrievalControls floored = RetrievalControls.defaults().withRecallFloor(true);
        assertThat(floored.withDetailLevel(DetailLevel.STANDARD).recallFloor()).isTrue();
        assertThat(floored.withImplExpand(false).recallFloor()).isTrue();
    }

    @Test
    void recallFloorDiagnosticIsRegisteredInClosedSet() {
        assertThat(SearchDiagnosticCodes.all()).contains(SearchDiagnosticCodes.BM25_RECALL_FLOOR_APPLIED);
    }
}
