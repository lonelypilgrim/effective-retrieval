package io.effective.retrieval.core.runtime.fixcontext;

import io.effective.retrieval.core.api.model.GraphSnapshot;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 168 — the reconciled test-view SLICING under budget: when the {@code extendedTests} optional section
 * is omitted, the emitted {@code testView} drops {@code extendedTests}/{@code coverageGaps} but ALWAYS keeps the
 * mandatory call-evidence tests + the verbatim caveat (the test view is never dropped below the mandatory tier).
 */
class ChangePacketTestViewSlicingTest {

    @Test
    void omittingExtendedTestsKeepsMandatoryTestsAndCaveatButDropsExtendedAndGaps() {
        // The spring fixture with call-evidence tests AND a neighborhood that forces extendedTests to drop.
        GraphSnapshot snapshot = ChangePacketFixtures.springReachablePersistedEntityMethod(8, 6, 4);
        FixContextPacket full = ChangePacketTestSupport.assemble(
                snapshot, ChangePacketFixtures.SPRING_SUBJECT, null, Intent.NEUTRAL);
        // Tiny budget → mandatory only → extendedTests omitted.
        FixContextPacket tiny = ChangePacketTestSupport.assemble(
                snapshot, ChangePacketFixtures.SPRING_SUBJECT, 1, Intent.NEUTRAL);

        assertThat(tiny.tierMembership()).doesNotContain("extendedTests");
        // The mandatory call-evidence tests survive in the sliced view.
        assertThat(tiny.testView().mandatoryTests()).isEqualTo(full.testView().mandatoryTests());
        assertThat(tiny.testView().mandatoryTests()).isNotEmpty();
        // Extended tests + gaps dropped from the sliced view.
        assertThat(tiny.testView().extendedTests()).isEmpty();
        assertThat(tiny.testView().coverageGaps()).isEmpty();
        // The caveat is ALWAYS carried verbatim, even in the sliced mandatory-only view.
        assertThat(tiny.testView().caveat())
                .isEqualTo(io.effective.retrieval.core.runtime.recommendtests.RecommendTestsResult.CAVEAT);
        // Freshness ids preserved.
        assertThat(tiny.testView().artifactGenerationId()).isEqualTo(full.testView().artifactGenerationId());
        assertThat(tiny.testView().graphGenerationId()).isEqualTo(full.testView().graphGenerationId());
    }

    @Test
    void fullBudgetKeepsTheCompleteTestViewIncludingExtendedTests() {
        GraphSnapshot snapshot = ChangePacketFixtures.springReachablePersistedEntityMethod(2, 2, 2);
        FixContextPacket full = ChangePacketTestSupport.assemble(
                snapshot, ChangePacketFixtures.SPRING_SUBJECT, null, Intent.NEUTRAL);
        ChangePacketTestView reference =
                ChangePacketTestView.from(ChangePacketTestSupport.tests(snapshot, ChangePacketFixtures.SPRING_SUBJECT));

        assertThat(full.tierMembership()).contains("extendedTests");
        assertThat(full.testView().extendedTests()).isEqualTo(reference.extendedTests());
        assertThat(full.testView().coverageGaps()).isEqualTo(reference.coverageGaps());
    }
}
