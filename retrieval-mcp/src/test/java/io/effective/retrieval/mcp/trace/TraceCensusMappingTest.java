package io.effective.retrieval.mcp.trace;

import io.effective.retrieval.core.api.model.RetrievalStatus;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * T008 — {@link TraceCensus#fromAttempt} across every status shape plan §1's write table names.
 *
 * <p>Discharges the write half of guard <strong>C1b</strong> (a bound status with no validation
 * summary records {@code artifactCount: null}, never {@code 0}) and supplies guard
 * <strong>C11</strong>'s third fixture (bound with an unsubstantiated {@code linkCount}).
 */
class TraceCensusMappingTest {

    @Test
    void aBoundStatusWithBothCountsRecordsBothAsMeasurements() {
        TraceCensus census = TraceCensus.fromAttempt(CensusFixtures.bound("generation-a", 41032, 128773));
        assertThat(census.state()).isEqualTo(TraceCensusLine.STATE_BOUND);
        assertThat(census.generationId()).isEqualTo("generation-a");
        assertThat(census.artifactCount()).isEqualTo(41032);
        assertThat(census.linkCount()).isEqualTo(128773);
    }

    @Test
    void aBoundStatusOverAnEmptyIndexRecordsZeroAsAMeasurement() {
        // H1, closed without a threshold: `bound` + 0 says "there was nothing to get" directly.
        TraceCensus census = TraceCensus.fromAttempt(CensusFixtures.bound("generation-a", 0, 0));
        assertThat(census.state()).isEqualTo(TraceCensusLine.STATE_BOUND);
        assertThat(census.artifactCount()).isZero();
        assertThat(census.linkCount()).isZero();
    }

    @Test
    void aBoundStatusWithNoValidationSummaryRecordsNullCountsAndNeverZero() {
        // C1b. `0` here is the AgentInstructions.artifactCount sentinel: it would say "the index is
        // empty" about an index nobody counted.
        TraceCensus census = TraceCensus.fromAttempt(CensusFixtures.boundWithoutSummary("generation-a"));
        assertThat(census.state()).isEqualTo(TraceCensusLine.STATE_BOUND);
        assertThat(census.generationId()).isEqualTo("generation-a");
        assertThat(census.artifactCount()).isNull();
        assertThat(census.linkCount()).isNull();
    }

    @Test
    void anUnsubstantiatedGraphLinkCountIsPassedThroughAsNullBesideARealArtifactCount() {
        // C11's third fixture. `?: 0` on this path would turn "we could not count the relations"
        // into "there were no relations" -- the one distinction hole H2's partial closure rests on.
        TraceCensus census = TraceCensus.fromAttempt(CensusFixtures.bound("generation-a", 41032, null));
        assertThat(census.state()).isEqualTo(TraceCensusLine.STATE_BOUND);
        assertThat(census.artifactCount()).isEqualTo(41032);
        assertThat(census.linkCount()).isNull();
    }

    @Test
    void aStatusNamingNoGenerationIsUnboundWithThreeNulls() {
        TraceCensus census = TraceCensus.fromAttempt(CensusFixtures.unbound());
        assertThat(census.state()).isEqualTo(TraceCensusLine.STATE_UNBOUND);
        assertThat(census.generationId()).isNull();
        assertThat(census.artifactCount()).isNull();
        assertThat(census.linkCount()).isNull();
    }

    @Test
    void aBlankGenerationIdIsAnAbsenceAndNotAGeneration() {
        assertThat(TraceCensus.fromAttempt(CensusFixtures.blankGeneration()).state())
                .isEqualTo(TraceCensusLine.STATE_UNBOUND);
    }

    @Test
    void aNullStatusIsUnavailableAndNotUnbound() {
        // FR-007. "There is no index" and "we could not find out" are different facts, and the
        // reader must never see them collapsed. A null status is the third row of FR-003a's table:
        // the supplier was absent, threw, or returned null.
        TraceCensus census = TraceCensus.fromAttempt(null);
        assertThat(census.state()).isEqualTo(TraceCensusLine.STATE_UNAVAILABLE);
        assertThat(census.state()).isNotEqualTo(TraceCensusLine.STATE_UNBOUND);
        assertThat(census.generationId()).isNull();
        assertThat(census.artifactCount()).isNull();
        assertThat(census.linkCount()).isNull();
    }

    @Test
    void everyMappedCensusIsAConstructibleLine() {
        // The mapping and the line's invariants must agree: a mapping that produced a shape the
        // record refuses would throw at write time, inside a swallow, and the record would silently
        // lose its census.
        for (RetrievalStatus status : new RetrievalStatus[]{
                CensusFixtures.bound("generation-a", 41032, 128773),
                CensusFixtures.bound("generation-a", 0, 0),
                CensusFixtures.boundWithoutSummary("generation-a"),
                CensusFixtures.bound("generation-a", 41032, null),
                CensusFixtures.unbound(),
                null}) {
            TraceCensusLine line = TraceCensus.fromAttempt(status).at(1L, 0);
            assertThat(line.kind()).isEqualTo(TraceCensusLine.KIND);
        }
    }
}
