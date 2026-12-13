package io.effective.retrieval.core.runtime.fixcontext;

import io.effective.retrieval.core.api.model.GraphSnapshot;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 168 US1 (C-EXACT) — the budget guarantee is on ACTUAL serialized BYTES (not estimated tokens, not
 * "tokens <= tokenBudget"). With {@code tokenBudget=B}, {@code serializedByteSize} equals the EXACT JSON byte
 * length AND is {@code <= B*4} bytes (mandatory-excepted). Asserted on BOTH idioms.
 */
class ChangePacketBudgetExactnessTest {

    @Test
    void serializedByteSizeEqualsActualJsonBytesAndIsWithinByteBudgetOnSpringIdiom() {
        GraphSnapshot snapshot = ChangePacketFixtures.springReachablePersistedEntityMethod();
        int budget = 4000; // 4000 tokens * 4 = 16000 bytes — comfortably above the mandatory tier here.

        FixContextPacket packet = ChangePacketTestSupport.assemble(
                snapshot, ChangePacketFixtures.SPRING_SUBJECT, budget, Intent.NEUTRAL);

        int actual = ChangePacketTestSupport.actualBytes(packet);
        assertThat(packet.serializedByteSize()).isEqualTo(actual);
        assertThat(actual).isLessThanOrEqualTo(budget * 4);
        assertThat(packet.budgetExceededByMandatory()).isFalse();
        assertThat(packet.effectiveTokenBudget()).isEqualTo(budget);
    }

    @Test
    void serializedByteSizeEqualsActualJsonBytesAndIsWithinByteBudgetOnPlainIdiom() {
        GraphSnapshot snapshot = ChangePacketFixtures.plainLibraryMethod();
        int budget = 3000;

        FixContextPacket packet = ChangePacketTestSupport.assemble(
                snapshot, ChangePacketFixtures.PLAIN_SUBJECT, budget, Intent.NEUTRAL);

        int actual = ChangePacketTestSupport.actualBytes(packet);
        assertThat(packet.serializedByteSize()).isEqualTo(actual);
        assertThat(actual).isLessThanOrEqualTo(budget * 4);
    }
}
