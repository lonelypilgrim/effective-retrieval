package io.effective.retrieval.mcp.trace;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.assertThatCode;

/**
 * T004 — every validity invariant of {@link TraceCensusLine}, EACH asserting the throw, plus the
 * three legal shapes. Covers the write half of guard <strong>C4 (no-sentinel)</strong>.
 *
 * <p><strong>These are not closure tests.</strong> Feature 380's pre-impl gate established that
 * proving an outcome space is CLOSED is not proving it CORRECT — a constant value passed a closure
 * guard. So each case here names the value that must be REFUSED, not merely that some values are.
 */
class TraceCensusLineTest {

    private static TraceCensusLine bound(String generationId, Integer artifacts, Integer links) {
        return new TraceCensusLine(TraceCensusLine.KIND, 1L, 0,
                TraceCensusLine.STATE_BOUND, generationId, artifacts, links);
    }

    private static TraceCensusLine nonBound(String state, String generationId,
                                            Integer artifacts, Integer links) {
        return new TraceCensusLine(TraceCensusLine.KIND, 1L, 0, state, generationId, artifacts, links);
    }

    // --- the three legal shapes ----------------------------------------------------------------

    @Test
    void boundWithMeasurementsIsLegalAndZeroIsAMeasurement() {
        TraceCensusLine zero = bound("generation-a", 0, 0);
        assertThat(zero.artifactCount()).isZero();
        assertThat(zero.linkCount()).isZero();
        assertThat(bound("generation-a", 41032, 128773).artifactCount()).isEqualTo(41032);
    }

    @Test
    void boundWithUnmeasurableCountsIsLegalAndIndependentPerCount() {
        assertThat(bound("generation-a", null, null).artifactCount()).isNull();
        // The two counts are decided INDEPENDENTLY: a substantiated artifact count beside an
        // unsubstantiated link count is the legacy-manifest case (D6), not a contradiction.
        assertThat(bound("generation-a", 41032, null).linkCount()).isNull();
    }

    @Test
    void unboundAndUnavailableAreBothLegalWithThreeExplicitNulls() {
        assertThatCode(() -> nonBound(TraceCensusLine.STATE_UNBOUND, null, null, null))
                .doesNotThrowAnyException();
        assertThatCode(() -> nonBound(TraceCensusLine.STATE_UNAVAILABLE, null, null, null))
                .doesNotThrowAnyException();
    }

    // --- invariant 1: the literals -------------------------------------------------------------

    @Test
    void aKindOtherThanCensusThrows() {
        assertThatThrownBy(() -> new TraceCensusLine("entry", 1L, 0,
                TraceCensusLine.STATE_UNBOUND, null, null, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining(TraceCensusLine.KIND);
        assertThatThrownBy(() -> new TraceCensusLine(null, 1L, 0,
                TraceCensusLine.STATE_UNBOUND, null, null, null))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void aStateOutsideTheThreeLiteralsThrows() {
        // "in-progress" is the state research D7 considered and rejected; a fourth state must be
        // impossible to WRITE, not merely undocumented.
        assertThatThrownBy(() -> nonBound("in-progress", null, null, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("state");
        assertThatThrownBy(() -> nonBound(null, null, null, null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> nonBound("BOUND", null, null, null))
                .isInstanceOf(IllegalArgumentException.class);
    }

    // --- invariant 2: non-bound carries no value a reader could read as a measurement ----------

    @Test
    void aNonBoundCensusCarryingZeroCountsThrows() {
        // THE sentinel this feature exists to refuse. `0` here would be indistinguishable from a
        // measured empty index.
        assertThatThrownBy(() -> nonBound(TraceCensusLine.STATE_UNBOUND, null, 0, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("explicit null");
        assertThatThrownBy(() -> nonBound(TraceCensusLine.STATE_UNAVAILABLE, null, null, 0))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void aNonBoundCensusNamingAGenerationThrows() {
        assertThatThrownBy(() -> nonBound(TraceCensusLine.STATE_UNBOUND, "generation-a", null, null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> nonBound(TraceCensusLine.STATE_UNAVAILABLE, "generation-a", null, null))
                .isInstanceOf(IllegalArgumentException.class);
    }

    // --- invariant 3: bound names a generation -------------------------------------------------

    @Test
    void aBoundCensusWithoutAGenerationThrows() {
        assertThatThrownBy(() -> bound(null, 1, 1))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("generation");
        assertThatThrownBy(() -> bound("   ", 1, 1))
                .isInstanceOf(IllegalArgumentException.class);
    }

    // --- invariant 4: counts are non-negative --------------------------------------------------

    @Test
    void negativeCountsThrowIndependently() {
        assertThatThrownBy(() -> bound("generation-a", -1, 0))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("artifactCount");
        assertThatThrownBy(() -> bound("generation-a", 0, -1))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("linkCount");
    }

    // --- invariant 5: afterSeq ------------------------------------------------------------------

    @Test
    void aNegativeAfterSeqThrows() {
        assertThatThrownBy(() -> new TraceCensusLine(TraceCensusLine.KIND, 1L, -1,
                TraceCensusLine.STATE_UNBOUND, null, null, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("afterSeq");
    }

    @Test
    void theKindLiteralIsNotTheEntryOrDiagnosticKind() {
        // The allowlist is closed at three and the three are DISTINCT: a census that serialised
        // under the entry kind would be counted as a call by every existing reader.
        assertThat(TraceCensusLine.KIND)
                .isNotEqualTo(TraceEntry.KIND)
                .isNotEqualTo(TraceDiagnosticLine.KIND);
    }
}
