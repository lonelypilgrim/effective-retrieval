package io.effective.retrieval.core.runtime.fixcontext;

import io.effective.retrieval.core.api.model.GraphSnapshot;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 168 — exhaustive byte-budget matrix: across a sweep of budgets the EXACT actual-byte invariant holds
 * (serializedByteSize == actual JSON bytes AND <= budget*4 whenever the mandatory tier fits), the packet is
 * monotone (a larger budget never drops a section a smaller budget kept), and the self-referential
 * serializedByteSize fixed point is exact even for multi-digit byte counts.
 */
class ChangePacketBudgetMatrixTest {

    private static final GraphSnapshot SPRING =
            ChangePacketFixtures.springReachablePersistedEntityMethod(8, 6, 4);

    @ParameterizedTest
    @ValueSource(ints = {200, 400, 800, 1200, 1600, 2000, 4000, 8000, 50_000})
    void serializedByteSizeIsExactAndWithinBudgetUnlessMandatoryOverflows(int tokenBudget) {
        FixContextPacket packet = ChangePacketTestSupport.assemble(
                SPRING, ChangePacketFixtures.SPRING_SUBJECT, tokenBudget, Intent.NEUTRAL);

        int actual = ChangePacketTestSupport.actualBytes(packet);
        // The stored size is EXACTLY the wire byte length (self-referential fixed point holds).
        assertThat(packet.serializedByteSize()).isEqualTo(actual);
        // When the mandatory tier fits, the byte budget is honored; otherwise the overflow is disclosed.
        if (!packet.budgetExceededByMandatory()) {
            assertThat(actual).isLessThanOrEqualTo(tokenBudget * 4);
        } else {
            // Mandatory overflow: mandatory tier present, every optional omitted.
            assertThat(packet.tierMembership()).containsExactly(
                    "subject", "callers", "callEvidenceTests", "negativeConstraints");
        }
        assertThat(packet.effectiveTokenBudget()).isEqualTo(tokenBudget);
    }

    @Test
    void largerBudgetNeverDropsASectionASmallerBudgetKept() {
        // Monotonicity: kept-optional(smaller) is a SUBSET of kept-optional(larger) across the sweep.
        int[] budgets = {300, 600, 1000, 1500, 2500, 6000, 50_000};
        java.util.List<String> previousKept = java.util.List.of();
        for (int b : budgets) {
            FixContextPacket packet = ChangePacketTestSupport.assemble(
                    SPRING, ChangePacketFixtures.SPRING_SUBJECT, b, Intent.NEUTRAL);
            java.util.List<String> kept = packet.tierMembership().stream()
                    .filter(ChangePacketReadModel.OPTIONAL::contains).toList();
            assertThat(kept).as("budget %d keeps a superset of budget below", b)
                    .containsAll(previousKept);
            previousKept = kept;
        }
    }

    @Test
    void multiDigitByteCountFixedPointIsConsistentOnAFullLargePacket() {
        // A full packet with a large neighborhood → a 4-5 digit serializedByteSize; the stored value equals the
        // actual bytes INCLUDING the digits of that very field (the self-referential fixed point).
        FixContextPacket packet = ChangePacketTestSupport.assemble(
                ChangePacketFixtures.springReachablePersistedEntityMethod(40, 40, 20),
                ChangePacketFixtures.SPRING_SUBJECT, null, Intent.NEUTRAL);
        assertThat(packet.serializedByteSize()).isEqualTo(ChangePacketTestSupport.actualBytes(packet));
        assertThat(String.valueOf(packet.serializedByteSize()).length()).isGreaterThanOrEqualTo(4);
    }


    @Test
    void serializedByteSizeFixedPointStaysExactWhileNeighborhoodGrowsAcrossManyDigits() {
        // C1 — grow the neighborhood across a wide range; at EVERY size the stamped serializedByteSize equals
        // the canonical WIRE byte length EXACTLY (measured == emitted), regardless of how many digits the field
        // carries. The dedicated 9999 → 10000 single-digit-boundary case is pinned by
        // ChangePacketWireTest#withStampedByteSizeIsExactAcrossTheNineThousandNineToTenThousandBoundary.
        int prev = 0;
        for (int callers = 1; callers <= 50; callers += 7) {
            FixContextPacket packet = ChangePacketTestSupport.assemble(
                    ChangePacketFixtures.springReachablePersistedEntityMethod(callers, callers, callers / 2),
                    ChangePacketFixtures.SPRING_SUBJECT, null, Intent.NEUTRAL);
            int wireLen = ChangePacketTestSupport.actualBytes(packet);
            assertThat(packet.serializedByteSize()).isEqualTo(wireLen);
            assertThat(wireLen).isGreaterThanOrEqualTo(prev); // monotone non-decreasing with neighborhood size.
            prev = wireLen;
        }
    }
}
