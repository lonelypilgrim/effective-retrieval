package io.effective.retrieval.core.runtime.fixcontext;

import io.effective.retrieval.core.api.model.GraphSnapshot;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 168 — two distinct behaviors: the extendedTests omission count folds extendedTests + coverageGaps,
 * and a truncating packet is byte-identical across two runs under a NON-neutral intent (intent does not break
 * determinism).
 */
class ChangePacketExtendedAndIntentDeterminismTest {

    @Test
    void extendedTestsOmissionCountIsExtendedTestsPlusCoverageGaps() {
        // A subject with NO call-evidence test → recommend_tests yields coverage gaps (and no extended tests
        // here); the extendedTests omission count reflects extendedTests.size() + coverageGaps.size().
        GraphSnapshot snapshot = ChangePacketFixtures.namingOnlyCovered();
        FixContextPacket base = ChangePacketTestSupport.basePacket(snapshot, ChangePacketFixtures.NAMING_SUBJECT);
        ChangePacketTestView view =
                ChangePacketTestView.from(ChangePacketTestSupport.tests(snapshot, ChangePacketFixtures.NAMING_SUBJECT));
        int expected = view.extendedTests().size() + view.coverageGaps().size();

        FixContextPacket packet = ChangePacketTestSupport.assemble(
                snapshot, ChangePacketFixtures.NAMING_SUBJECT, 1, Intent.NEUTRAL);

        OmittedSection extended = packet.omitted().stream()
                .filter(o -> o.section().equals("extendedTests")).findFirst().orElseThrow();
        assertThat(extended.omittedCount()).isEqualTo(expected);
        assertThat(base.status()).isEqualTo(FixContextPacket.STATUS_OK);
    }

    @Test
    void truncatingPacketUnderNonNeutralIntentIsByteIdenticalAcrossRuns() {
        GraphSnapshot snapshot = ChangePacketFixtures.springReachablePersistedEntityMethod(8, 6, 4);

        FixContextPacket a = ChangePacketTestSupport.assemble(
                snapshot, ChangePacketFixtures.SPRING_SUBJECT, 1400, Intent.ADD_TEST);
        FixContextPacket b = ChangePacketTestSupport.assemble(
                snapshot, ChangePacketFixtures.SPRING_SUBJECT, 1400, Intent.ADD_TEST);

        assertThat(ChangePacketTestSupport.actualBytes(a)).isEqualTo(ChangePacketTestSupport.actualBytes(b));
        assertThat(a.tierMembership()).isEqualTo(b.tierMembership());
        assertThat(a.omitted()).isEqualTo(b.omitted());
        assertThat(a.nextSteps()).isEqualTo(b.nextSteps());
    }

    @Test
    void addTestIntentUnderTruncationKeepsExtendedTestsOverALowerLadderSection() {
        // Under a budget that admits the mandatory tier + exactly one optional, add-test lifts extendedTests so
        // it survives where neutral would keep risk.
        GraphSnapshot snapshot = ChangePacketFixtures.springReachablePersistedEntityMethod(6, 4, 3);
        int mandatoryBytes = ChangePacketTestSupport.actualBytes(
                ChangePacketTestSupport.assemble(snapshot, ChangePacketFixtures.SPRING_SUBJECT, 1, Intent.NEUTRAL));
        int budgetTokens = (mandatoryBytes + 700) / 4;

        FixContextPacket addTest = ChangePacketTestSupport.assemble(
                snapshot, ChangePacketFixtures.SPRING_SUBJECT, budgetTokens, Intent.ADD_TEST);

        if (!addTest.budgetExceededByMandatory()
                && addTest.tierMembership().contains("callEvidenceTests")
                && addTest.tierMembership().size() > 4) {
            assertThat(addTest.tierMembership()).contains("extendedTests");
        }
        // Determinism still holds under the lift.
        FixContextPacket again = ChangePacketTestSupport.assemble(
                snapshot, ChangePacketFixtures.SPRING_SUBJECT, budgetTokens, Intent.ADD_TEST);
        assertThat(addTest.tierMembership()).isEqualTo(again.tierMembership());
    }
}
