package io.effective.retrieval.core.runtime.fixcontext;

import io.effective.retrieval.core.api.model.GraphSnapshot;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 168 US1 (core compose/reconcile path, FR-013) — with a generous budget on the Spring idiom the
 * evolved packet carries EXACT section membership with each embedded record preserved BY VALUE (evidence/
 * confidence/caveat verbatim; the composing layer mints no facts).
 */
class ChangePacketReadModelTest {

    @Test
    void generousBudgetYieldsExactSectionMembershipWithEmbeddedRecordsPreservedVerbatim() {
        GraphSnapshot snapshot = ChangePacketFixtures.springReachablePersistedEntityMethod(6, 4, 3);

        FixContextPacket base = ChangePacketTestSupport.basePacket(snapshot, ChangePacketFixtures.SPRING_SUBJECT);
        FixContextPacket packet = ChangePacketTestSupport.assemble(
                snapshot, ChangePacketFixtures.SPRING_SUBJECT, 100_000, Intent.NEUTRAL);

        assertThat(packet.status()).isEqualTo(FixContextPacket.STATUS_OK);

        // tierMembership lists every surviving section in the fixed ladder order; with a generous budget ALL
        // sections survive.
        assertThat(packet.tierMembership()).containsExactly(
                "subject", "callers", "callEvidenceTests", "negativeConstraints",
                "risk", "uncertainty", "callees", "extendedTests", "likelyChangeFiles",
                "doNotTouchFiles", "crossModule");
        assertThat(packet.omitted()).isEmpty();

        // Embedded sections preserved BY VALUE from the base packet (no re-derivation, no relabel).
        assertThat(packet.subject()).isEqualTo(base.subject());
        assertThat(packet.callers().neighbors()).isEqualTo(base.callers().neighbors());
        assertThat(packet.callees().neighbors()).isEqualTo(base.callees().neighbors());
        assertThat(packet.risk()).isEqualTo(base.risk());
        assertThat(packet.negativeConstraints()).isEqualTo(base.negativeConstraints());
        assertThat(packet.uncertaintyBlock()).isEqualTo(base.uncertaintyBlock());
        assertThat(packet.crossModule()).isEqualTo(base.crossModule());

        // The reconciled test view carries call-evidence tests (the negative constraint fired on @Generated).
        assertThat(packet.testView()).isNotNull();
        assertThat(packet.testView().mandatoryTests()).isNotEmpty();
        assertThat(packet.negativeConstraints().clean()).isFalse();
    }
}
