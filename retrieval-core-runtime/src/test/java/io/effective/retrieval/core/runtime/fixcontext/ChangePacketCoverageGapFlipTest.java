package io.effective.retrieval.core.runtime.fixcontext;

import io.effective.retrieval.core.api.model.GraphSnapshot;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 168 US1 (C-COVERAGEGAP-FLIP / C2 NAMED golden) — on the naming-only-covered subject the LEGACY
 * {@code coverage.entries()} is non-empty (legacy {@code coverageGap=false}), but the reconciled
 * {@code testView.coverageGap()} is {@code true} (no call-evidence test). This pins the INTENDED
 * {@code false -> true} flip: naming-only HEURISTIC coverage is NOT real coverage.
 */
class ChangePacketCoverageGapFlipTest {

    @Test
    void namingOnlyCoveredFlipsLegacyFalseToReconciledTrue() {
        GraphSnapshot snapshot = ChangePacketFixtures.namingOnlyCovered();

        FixContextPacket base = ChangePacketTestSupport.basePacket(snapshot, ChangePacketFixtures.NAMING_SUBJECT);
        FixContextPacket evolved = ChangePacketTestSupport.assemble(
                snapshot, ChangePacketFixtures.NAMING_SUBJECT, null, Intent.NEUTRAL);

        // Legacy: a naming-only entry exists, so legacy coverageGap is FALSE today.
        assertThat(base.coverage().entries()).isNotEmpty();
        assertThat(base.coverageGap()).isFalse();

        // Reconciled: no call-evidence test, so the reconciled gap is TRUE (the owned flip).
        assertThat(evolved.testView()).isNotNull();
        assertThat(evolved.testView().coverageGap()).isTrue();

        // I1 — pin the INTENDED definition (NOT directEvidenceTests.isEmpty()): the class-naming HEURISTIC test
        // is PRESENT in directEvidenceTests, yet coverageGap is STILL true because no CALL-EVIDENCE test exists.
        // mandatoryTests() (the call-evidence tier) is empty; directEvidenceTests (naming-only) is NON-empty.
        assertThat(evolved.testView().directEvidenceTests()).isNotEmpty();
        assertThat(evolved.testView().mandatoryTests()).isEmpty();
        assertThat(evolved.testView().directEvidenceTests())
                .allMatch(t -> t.tier() != io.effective.retrieval.core.runtime.recommendtests.Tier.CALL_EVIDENCE);
    }
}
