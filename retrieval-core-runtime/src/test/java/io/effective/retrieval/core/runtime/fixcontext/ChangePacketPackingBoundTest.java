package io.effective.retrieval.core.runtime.fixcontext;

import io.effective.retrieval.core.api.model.GraphSnapshot;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 168 US2 (I1 NAMED bound/termination + F4 ceiling interaction) — a LARGE-neighborhood subject
 * (callers/callees/tests far exceeding the budget) packs in {@code <= OPTIONAL.size()} correction passes (NOT
 * O(n^2), NOT per-trim full serialize), terminates, and the final {@code serializedByteSize <= budget*4}.
 * Also asserts the 256 KiB structural ceiling interaction: an absent budget on the SAME large neighborhood is
 * still bounded by 256 KiB.
 */
class ChangePacketPackingBoundTest {

    @Test
    void largeNeighborhoodPacksWithinBoundedCorrectionPassesAndStaysWithinByteBudget() {
        // A large neighborhood: 80 callers, 80 callees, 40 call-evidence tests — well past a small budget.
        GraphSnapshot snapshot = ChangePacketFixtures.springReachablePersistedEntityMethod(80, 80, 40);

        ChangePacketReadModel model = new ChangePacketReadModel();
        // Choose a budget ABOVE the mandatory tier but well BELOW the full packet, so the OPTIONAL ladder must
        // trim (the mandatory tier here is large: ~50 callers + call-evidence tests + negativeConstraints).
        int mandatoryBytes = ChangePacketTestSupport.actualBytes(
                ChangePacketTestSupport.assemble(snapshot, ChangePacketFixtures.SPRING_SUBJECT, 1, Intent.NEUTRAL));
        int fullBytes = ChangePacketTestSupport.actualBytes(
                ChangePacketTestSupport.assemble(snapshot, ChangePacketFixtures.SPRING_SUBJECT, 1_000_000, Intent.NEUTRAL));
        int budgetTokens = (mandatoryBytes + 200 + (fullBytes - mandatoryBytes) / 4) / 4;
        FixContextPacket packet = model.assemble(
                ChangePacketTestSupport.basePacket(snapshot, ChangePacketFixtures.SPRING_SUBJECT),
                ChangePacketTestSupport.tests(snapshot, ChangePacketFixtures.SPRING_SUBJECT),
                budgetTokens, Intent.NEUTRAL);

        // Terminated within the bounded correction-pass ceiling (<= optional-section count).
        assertThat(model.lastCorrectionPasses).isLessThanOrEqualTo(ChangePacketReadModel.OPTIONAL.size());
        // The mandatory tier fits this budget, so the packet honors the byte budget (no mandatory overflow).
        assertThat(packet.budgetExceededByMandatory()).isFalse();
        assertThat(packet.serializedByteSize()).isEqualTo(ChangePacketTestSupport.actualBytes(packet));
        assertThat(packet.serializedByteSize()).isLessThanOrEqualTo(budgetTokens * 4);
        // Some optional sections were dropped (a true trim).
        assertThat(packet.omitted()).isNotEmpty();
    }

    @Test
    void absentBudgetOnLargeNeighborhoodIsBoundedBy256KiBCeiling() {
        // F4: with NO token budget the only ceiling is the 256 KiB structural ceiling.
        GraphSnapshot snapshot = ChangePacketFixtures.springReachablePersistedEntityMethod(80, 80, 40);

        FixContextPacket packet = ChangePacketTestSupport.assemble(
                snapshot, ChangePacketFixtures.SPRING_SUBJECT, null, Intent.NEUTRAL);

        assertThat(packet.effectiveTokenBudget()).isNull();
        assertThat(packet.serializedByteSize())
                .isLessThanOrEqualTo(ChangePacketReadModel.RESPONSE_SIZE_CEILING);
        // The neighbor lists themselves are still capped by the 086 count caps (<=50), so the full packet fits
        // comfortably under 256 KiB and nothing is omitted by a token budget (omitted empty).
        assertThat(packet.omitted()).isEmpty();
    }
}
