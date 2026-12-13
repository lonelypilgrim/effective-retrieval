package io.effective.retrieval.core.runtime.fixcontext;

import io.effective.retrieval.core.api.model.GraphSnapshot;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 168 — read-model edge cases distinct from the user-story behavior tests: non-ok base passthrough,
 * null recommend_tests result, each intent's optional re-ordering, and the no-budget full-membership invariant.
 */
class ChangePacketReadModelEdgeTest {

    private final ChangePacketReadModel model = new ChangePacketReadModel();

    @Test
    void nonOkBaseEnvelopeIsPassedThroughUnchangedWithNoTestViewOrPacking() {
        GraphSnapshot snapshot = ChangePacketFixtures.plainLibraryMethod();
        // Feature 235 (FR-003b): an unknown id on a PRESENT (non-empty) index yields a subject_not_found
        // (non-ok) base envelope — the packer still passes any non-ok envelope through unchanged.
        String unknownId = "java.method:com.acme.Absent#nope()";
        FixContextPacket base = ChangePacketTestSupport.basePacket(snapshot, unknownId);
        assertThat(base.status()).isEqualTo(FixContextPacket.STATUS_SUBJECT_NOT_FOUND);
        assertThat(FixContextPacket.STATUS_OK.equals(base.status())).isFalse();

        FixContextPacket out = model.assemble(base,
                ChangePacketTestSupport.tests(snapshot, unknownId), 6000,
                io.effective.retrieval.core.runtime.fixcontext.Intent.NEUTRAL);

        // Error envelope passes through: no testView, no packing fields stamped.
        assertThat(out).isSameAs(base);
        assertThat(out.testView()).isNull();
        assertThat(out.tierMembership()).isEmpty();
    }

    @Test
    void nullRecommendTestsResultYieldsNullTestViewButStillPacks() {
        GraphSnapshot snapshot = ChangePacketFixtures.plainLibraryMethod();
        FixContextPacket base = ChangePacketTestSupport.basePacket(snapshot, ChangePacketFixtures.PLAIN_SUBJECT);

        FixContextPacket out = model.assemble(base, null, null, null);

        assertThat(out.status()).isEqualTo(FixContextPacket.STATUS_OK);
        assertThat(out.testView()).isNull();
        // No budget → full membership; no coverageGap-driven nextStep (testView absent).
        assertThat(out.tierMembership()).containsExactly(
                "subject", "callers", "callEvidenceTests", "negativeConstraints",
                "risk", "uncertainty", "callees", "extendedTests", "likelyChangeFiles",
                "doNotTouchFiles", "crossModule");
    }

    @Test
    void eachIntentReordersTheOptionalLadderHeadDistinctly() {
        GraphSnapshot snapshot = ChangePacketFixtures.springReachablePersistedEntityMethod(2, 1, 1);
        FixContextPacket base = ChangePacketTestSupport.basePacket(snapshot, ChangePacketFixtures.SPRING_SUBJECT);
        ChangePacketTestView view =
                ChangePacketTestView.from(ChangePacketTestSupport.tests(snapshot, ChangePacketFixtures.SPRING_SUBJECT));

        // The optional order's FIRST element reflects the intent's lifted section.
        assertThat(firstOptional(base, view, io.effective.retrieval.core.runtime.fixcontext.Intent.ADD_TEST))
                .isEqualTo("extendedTests");
        assertThat(firstOptional(base, view, io.effective.retrieval.core.runtime.fixcontext.Intent.ASSESS_RISK))
                .isEqualTo("risk");
        assertThat(firstOptional(base, view, io.effective.retrieval.core.runtime.fixcontext.Intent.RENAME))
                .isEqualTo("doNotTouchFiles");
        assertThat(firstOptional(base, view, io.effective.retrieval.core.runtime.fixcontext.Intent.MODIFY_BEHAVIOR))
                .isEqualTo("callees");
        // NEUTRAL keeps the fixed ladder head (risk).
        assertThat(firstOptional(base, view, io.effective.retrieval.core.runtime.fixcontext.Intent.NEUTRAL))
                .isEqualTo("risk");
    }

    @Test
    void noBudgetPacketTierMembershipIsTheFullLadderRegardlessOfIntent() {
        GraphSnapshot snapshot = ChangePacketFixtures.springReachablePersistedEntityMethod(2, 1, 1);
        FixContextPacket neutral = ChangePacketTestSupport.assemble(
                snapshot, ChangePacketFixtures.SPRING_SUBJECT, null,
                io.effective.retrieval.core.runtime.fixcontext.Intent.NEUTRAL);
        FixContextPacket addTest = ChangePacketTestSupport.assemble(
                snapshot, ChangePacketFixtures.SPRING_SUBJECT, null,
                io.effective.retrieval.core.runtime.fixcontext.Intent.ADD_TEST);

        // With no budget EVERY section survives; intent only changes ORDER, not membership — so the SET is equal.
        assertThat(neutral.tierMembership()).containsExactlyInAnyOrderElementsOf(addTest.tierMembership());
        assertThat(neutral.omitted()).isEmpty();
        assertThat(addTest.omitted()).isEmpty();
    }

    private static String firstOptional(FixContextPacket base, ChangePacketTestView view,
            io.effective.retrieval.core.runtime.fixcontext.Intent intent) {
        List<String> ordered = ChangePacketReadModel.orderedOptional(base, view, intent);
        return ordered.get(0);
    }
}
