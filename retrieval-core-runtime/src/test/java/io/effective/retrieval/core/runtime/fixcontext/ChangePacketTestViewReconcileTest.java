package io.effective.retrieval.core.runtime.fixcontext;

import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.runtime.recommendtests.RecommendTestsResult;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 168 US1 (C-RECONCILE/D3) — the evolved packet emits ONLY the reconciled {@code testView} (the 152
 * tiers + the verbatim caveat); the legacy fix-context coverage is superseded. On the naming-only-covered
 * subject the recommend_tests view has NO call-evidence test, so the reconciled view stands alone.
 */
class ChangePacketTestViewReconcileTest {

    @Test
    void evolvedPacketEmitsReconciledTestViewWithVerbatimCaveatAndTiers() {
        GraphSnapshot snapshot = ChangePacketFixtures.namingOnlyCovered();

        FixContextPacket packet = ChangePacketTestSupport.assemble(
                snapshot, ChangePacketFixtures.NAMING_SUBJECT, null, Intent.NEUTRAL);

        ChangePacketTestView view = packet.testView();
        assertThat(view).isNotNull();
        // The 152 caveat is carried VERBATIM (no synthetic EXACT, no Tier1..4).
        assertThat(view.caveat()).isEqualTo(RecommendTestsResult.CAVEAT);
        // No call-evidence tier present (naming-only) → mandatoryTests empty.
        assertThat(view.mandatoryTests()).isEmpty();
        assertThat(view.status()).isEqualTo(RecommendTestsResult.STATUS_OK);
    }

    @Test
    void springSubjectReconciledViewCarriesCallEvidenceTests() {
        GraphSnapshot snapshot = ChangePacketFixtures.springReachablePersistedEntityMethod(2, 1, 2);

        FixContextPacket packet = ChangePacketTestSupport.assemble(
                snapshot, ChangePacketFixtures.SPRING_SUBJECT, null, Intent.NEUTRAL);

        ChangePacketTestView view = packet.testView();
        assertThat(view).isNotNull();
        assertThat(view.mandatoryTests()).isNotEmpty(); // call-evidence tests present
        assertThat(view.coverageGap()).isFalse();
        assertThat(view.caveat()).isEqualTo(RecommendTestsResult.CAVEAT);
    }
}
