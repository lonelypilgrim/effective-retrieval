package io.effective.retrieval.core.runtime.fixcontext;

import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.runtime.recommendtests.Tier;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 172 (US2, FR-004/FR-005) — the lean-once seam at the top of {@link ChangePacketReadModel#assemble}
 * means the budgeted ({@code packed}) path ALSO operates on the leaned view: the MANDATORY call-evidence tier
 * is bounded by K BEFORE the greedy optional-section fill, so a high-fan-in subject no longer emits every
 * call-evidence entry in the always-present mandatory tier. The measure==emit relation
 * ({@code serializedByteSize == actualBytes(packet)}) holds under the leaner mandatory view, and the 168
 * mandatory-overflow disclosure is unchanged.
 */
class ChangePacketBudgetLeanTest {

    /** A high-fan-in subject: 10 callers, 4 callees, 12 call-evidence tests (> K). */
    private static GraphSnapshot highFanIn() {
        return ChangePacketFixtures.springReachablePersistedEntityMethod(10, 4, 12);
    }

    @Test
    @SuppressWarnings("unchecked")
    void budgetedMandatoryCallEvidenceTierIsBoundedByK() {
        GraphSnapshot snapshot = highFanIn();
        // a budget that fits the mandatory tier (so we do NOT overflow) but is well below the full packet.
        int mandatoryBytes = ChangePacketTestSupport.actualBytes(
                ChangePacketTestSupport.assemble(snapshot, ChangePacketFixtures.SPRING_SUBJECT, 1, Intent.NEUTRAL));
        int budgetTokens = (mandatoryBytes + 400) / 4;

        FixContextPacket packet = new ChangePacketReadModel().assemble(
                ChangePacketTestSupport.basePacket(snapshot, ChangePacketFixtures.SPRING_SUBJECT),
                ChangePacketTestSupport.tests(snapshot, ChangePacketFixtures.SPRING_SUBJECT),
                budgetTokens, Intent.NEUTRAL);

        // the mandatory call-evidence tier (testView.directEvidenceTests filtered to call-evidence) is bounded
        // by K=5 — NOT all 12 entries.
        Map<String, Object> tv = (Map<String, Object>) ChangePacketWire.toWire(packet).get("testView");
        long renderedCallEvidence = ((List<Map<String, Object>>) tv.get("directEvidenceTests")).stream()
                .filter(m -> "call-evidence".equals(m.get("tier"))).count();
        assertThat(renderedCallEvidence).isEqualTo(ChangePacketReadModel.EMBEDDED_TOP_K);

        // and the in-record mandatory view agrees (the budgeted path reconstructs from the leaned view).
        assertThat(packet.testView().mandatoryTests()).hasSize(ChangePacketReadModel.EMBEDDED_TOP_K);
        assertThat(packet.testView().mandatoryTests())
                .allSatisfy(t -> assertThat(t.tier()).isEqualTo(Tier.CALL_EVIDENCE));

        // measure==emit holds under the leaner mandatory view.
        assertThat(packet.serializedByteSize()).isEqualTo(ChangePacketTestSupport.actualBytes(packet));
    }

    @Test
    void budgetedPacketCountsByTierStillDisclosesTheFullAvailability() {
        // the embedded denominator (countsByTier) is carried VERBATIM even under a budget — the agent still sees
        // the full pre-trim call-evidence availability (12), not the leaned 5.
        GraphSnapshot snapshot = highFanIn();
        int mandatoryBytes = ChangePacketTestSupport.actualBytes(
                ChangePacketTestSupport.assemble(snapshot, ChangePacketFixtures.SPRING_SUBJECT, 1, Intent.NEUTRAL));
        FixContextPacket packet = new ChangePacketReadModel().assemble(
                ChangePacketTestSupport.basePacket(snapshot, ChangePacketFixtures.SPRING_SUBJECT),
                ChangePacketTestSupport.tests(snapshot, ChangePacketFixtures.SPRING_SUBJECT),
                (mandatoryBytes + 400) / 4, Intent.NEUTRAL);

        assertThat(packet.testView().countsByTier()).containsEntry("call-evidence", 12);
    }

    @Test
    void mandatoryOverflowDisclosureFiresUnchangedWhenTheLeanedMandatoryTierStillExceedsTheBudget() {
        // a 1-token (4-byte) budget cannot fit even the LEANED mandatory tier → budgetExceededByMandatory, with
        // NO silent drop (every optional section enumerated in omitted), exactly as the 168 contract.
        GraphSnapshot snapshot = highFanIn();
        FixContextPacket packet = ChangePacketTestSupport.assemble(
                snapshot, ChangePacketFixtures.SPRING_SUBJECT, 1, Intent.NEUTRAL);

        assertThat(packet.budgetExceededByMandatory()).isTrue();
        assertThat(packet.omitted()).extracting(OmittedSection::section)
                .containsAll(ChangePacketReadModel.OPTIONAL);
        // still measure==emit even when over the mandatory budget.
        assertThat(packet.serializedByteSize()).isEqualTo(ChangePacketTestSupport.actualBytes(packet));
    }
}
