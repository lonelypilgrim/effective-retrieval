package io.effective.retrieval.core.runtime.fixcontext;

import io.effective.retrieval.core.api.model.GraphSnapshot;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 168 US1 (C-FULL-EVOLVED-IDENTITY / C1 re-scoped) — absent {@code tokenBudget} applies NO token budget:
 * the FULL evolved packet is emitted (no {@code DEFAULT_TOKEN_BUDGET} truncation), byte-identical to an explicit
 * {@code tokenBudget} large enough to fit it. The absent run carries {@code effectiveTokenBudget=null}, empty
 * {@code omitted}, {@code budgetExceededByMandatory=false}. It is NOT the pre-168 packet shape (testView present).
 */
class ChangePacketAbsentBudgetIdentityTest {

    @Test
    void absentBudgetEqualsExplicitLargeBudgetByteForByteAndIsFull() {
        GraphSnapshot snapshot = ChangePacketFixtures.springReachablePersistedEntityMethod(3, 2, 2);

        FixContextPacket absent = ChangePacketTestSupport.assemble(
                snapshot, ChangePacketFixtures.SPRING_SUBJECT, null, Intent.NEUTRAL);
        // 100_000 tokens * 4 = 400_000 bytes — above the 256 KiB ceiling, so it fits the full packet.
        FixContextPacket large = ChangePacketTestSupport.assemble(
                snapshot, ChangePacketFixtures.SPRING_SUBJECT, 100_000, Intent.NEUTRAL);

        // Same composed value EXCEPT the budget-specific scalars: compare the section content + byte stream of
        // the SECTIONS (everything but effectiveTokenBudget). Easiest: assert omitted empty + no mandatory
        // overflow on both, and the section payloads are byte-identical when effectiveTokenBudget is normalized.
        assertThat(absent.omitted()).isEmpty();
        assertThat(absent.budgetExceededByMandatory()).isFalse();
        assertThat(absent.effectiveTokenBudget()).isNull();

        assertThat(large.omitted()).isEmpty();
        assertThat(large.budgetExceededByMandatory()).isFalse();
        assertThat(large.effectiveTokenBudget()).isEqualTo(100_000);

        // The full set of sections is identical (same tierMembership, same testView, same neighbors).
        assertThat(absent.tierMembership()).isEqualTo(large.tierMembership());
        assertThat(absent.callers().neighbors()).isEqualTo(large.callers().neighbors());
        assertThat(absent.callees().neighbors()).isEqualTo(large.callees().neighbors());
        assertThat(absent.testView()).isEqualTo(large.testView());
        assertThat(absent.nextSteps()).isEqualTo(large.nextSteps());

        // NOT the pre-168 shape: the evolved packet carries a reconciled testView.
        assertThat(absent.testView()).isNotNull();
    }

    @Test
    void absentBudgetByteIdenticalToExplicitLargeBudgetAfterNormalizingTheBudgetScalar() {
        GraphSnapshot snapshot = ChangePacketFixtures.plainLibraryMethod();

        FixContextPacket absent = ChangePacketTestSupport.assemble(
                snapshot, ChangePacketFixtures.PLAIN_SUBJECT, null, Intent.NEUTRAL);
        FixContextPacket large = ChangePacketTestSupport.assemble(
                snapshot, ChangePacketFixtures.PLAIN_SUBJECT, 100_000, Intent.NEUTRAL);

        // Re-stamp BOTH budget scalars (effectiveTokenBudget + serializedByteSize) to null on both, then assert
        // FULL byte identity of the section content (the only intended difference is the budget scalars).
        assertThat(ChangePacketTestSupport.actualBytes(withoutBudgetScalars(absent)))
                .isEqualTo(ChangePacketTestSupport.actualBytes(withoutBudgetScalars(large)));
    }

    private static FixContextPacket withoutBudgetScalars(FixContextPacket p) {
        return new FixContextPacket(
                p.status(), p.subject(), p.callers(), p.callees(), p.coverage(), p.coverageGap(),
                p.likelyChangeFiles(), p.doNotTouchFiles(), p.uncertainty(), p.risk(), p.recoveryHint(),
                p.crossModule(), p.packingEvidence(), p.negativeConstraints(), p.uncertaintyBlock(),
                p.testView(), p.omitted(), p.nextSteps(), p.tierMembership(), p.budgetExceededByMandatory(),
                /* effectiveTokenBudget */ null, /* serializedByteSize */ null);
    }
}
