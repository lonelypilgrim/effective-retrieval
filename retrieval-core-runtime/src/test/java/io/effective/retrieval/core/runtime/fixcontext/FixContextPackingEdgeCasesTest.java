package io.effective.retrieval.core.runtime.fixcontext;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.runtime.fixcontext.FixContextPacket.Neighbor;
import io.effective.retrieval.core.runtime.fixcontext.packing.PackingEvidence;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Feature 156 (Gate-3 remediation) — read-model-level edge cases the count-cap + byte-ceiling test matrix had
 * not yet pinned: a group exactly AT the cap (no truncation, no packingEvidence), the empty-/zero-neighbor
 * no-op at the SERVED packet level, the CALLEES truncation path (every prior selection test targets callers),
 * and the byte-ceiling firing SIMULTANEOUSLY with a count-cap drop (both signals in one section's evidence).
 */
class FixContextPackingEdgeCasesTest {

    private final FixContextReadModel model = new FixContextReadModel();
    private static final String SUBJECT = "java.method:com.example.Hub#busy()";

    @Test
    void exactlyCapCallersIsNoTruncationNoPackingEvidenceByteIdentical() {
        // Exactly 50 callers (== MAX_CALLERS): the list is full but NOT over the cap → no truncation, the
        // selection is a literal no-op, and packingEvidence is ABSENT (H-4). Case 1.
        FixContextFixtures.Builder b = FixContextFixtures.builder()
                .add(SUBJECT, "java.method", "busy", "a/Hub.java");
        for (int i = 0; i < FixContextReadModel.MAX_CALLERS; i++) {
            String c = String.format("java.method:com.example.C%03d#x()", i);
            b.add(c, "java.method", "x", "c/C" + i + ".java", Confidence.INFERRED)
                    .calls(c, SUBJECT, Confidence.INFERRED, "exact-member", 1);
        }
        FixContextPacket packet = model.assemble(b.build(), SUBJECT);
        assertThat(packet.callers().neighbors()).hasSize(FixContextReadModel.MAX_CALLERS);
        assertThat(packet.callers().truncated()).isFalse();
        assertThat(packet.callers().omittedCount()).isZero();
        assertThat(packet.callers().followupHandle()).isNull();
        assertThat(packet.packingEvidence() == null || packet.packingEvidence().isEmpty()).isTrue();
    }

    @Test
    void zeroCallersAndZeroCalleesIsServedNoOpNoPackingEvidence() {
        // The subject exists but has NO callers and NO callees → both neighbor lists empty, no truncation,
        // packingEvidence absent. The READ-MODEL-level no-op (not just the unit selectFirstFit). Case 2.
        FixContextFixtures.Builder b = FixContextFixtures.builder()
                .add(SUBJECT, "java.method", "busy", "a/Hub.java");
        FixContextPacket packet = model.assemble(b.build(), SUBJECT);
        assertThat(packet.status()).isEqualTo(FixContextPacket.STATUS_OK);
        assertThat(packet.callers().neighbors()).isEmpty();
        assertThat(packet.callees().neighbors()).isEmpty();
        assertThat(packet.callers().truncated()).isFalse();
        assertThat(packet.callees().truncated()).isFalse();
        assertThat(packet.packingEvidence()).isNull();
    }

    @Test
    void calleesTruncationSelectsByMultiplicityAndKeysEvidenceUnderCallees() {
        // The CALLEES selection path (linksFrom): the subject invokes 60 callees, one (zzzHeavy) from 4 sites.
        // cap 50: the mult-4 callee is retained over single-site callees it would sort behind; packingEvidence
        // is keyed under "callees", NOT "callers". Case 6 (every other selection test targets callers).
        FixContextFixtures.Builder b = FixContextFixtures.builder()
                .add(SUBJECT, "java.method", "busy", "a/Hub.java");
        String heavy = "java.method:com.example.zzzHeavy#y()"; // sorts LAST by targetId
        b.add(heavy, "java.method", "y", "d/Heavy.java", Confidence.INFERRED);
        for (int i = 0; i < 4; i++) {
            b.callsAt(SUBJECT, heavy, Confidence.INFERRED, "s" + i);
        }
        for (int i = 0; i < 60; i++) {
            String callee = String.format("java.method:com.example.D%03d#y()", i);
            b.add(callee, "java.method", "y", "d/D" + i + ".java", Confidence.INFERRED)
                    .calls(SUBJECT, callee, Confidence.INFERRED, "exact-member", 1);
        }
        FixContextPacket packet = model.assemble(b.build(), SUBJECT);
        List<String> kept = packet.callees().neighbors().stream().map(Neighbor::targetId).toList();
        assertThat(kept).hasSize(50);
        assertThat(packet.callees().truncated()).isTrue();
        // The mult-4 callee is retained despite sorting last.
        assertThat(kept).contains(heavy);
        // Evidence is keyed under "callees" (not "callers"); callers (empty here) carry no evidence.
        assertThat(packet.packingEvidence()).containsKey("callees");
        assertThat(packet.packingEvidence()).doesNotContainKey("callers");
        assertThat(packet.packingEvidence().get("callees").scoreBasis()).isEqualTo("multiplicity");
        assertThat(packet.packingEvidence().get("callees").dropped())
                .isEqualTo(packet.callees().omittedCount());
    }

    @Test
    void byteCeilingAndCountCapFireSimultaneouslyEvidenceCarriesBothSignals() {
        // 60 LONG-id INFERRED callers: the COUNT cap drops 10 (omitted >= 10), AND the long ids push the packet
        // over the byte ceiling so the byte trim ALSO fires (byteTrimmed > 0). The callers packingEvidence must
        // reflect BOTH: dropped == the final omittedCount (count-cap + byte trims) AND byteTrimmed > 0. Case 4.
        FixContextFixtures.Builder b = FixContextFixtures.builder()
                .add(SUBJECT, "java.method", "busy", "a/Hub.java");
        String pad = "p".repeat(3000);
        for (int i = 0; i < 60; i++) {
            String c = "java.method:com.example." + pad + ".C" + String.format("%03d", i) + "#x()";
            b.add(c, "java.method", "x", "c/" + pad + i + ".java", Confidence.INFERRED)
                    .calls(c, SUBJECT, Confidence.INFERRED, "exact-member", 1);
        }
        FixContextPacket packet = model.assemble(b.build(), SUBJECT);
        assertThat(packet.callers().truncated()).isTrue();
        // 60 callers, count cap 50 → at least 10 dropped by the count cap; the byte ceiling drops MORE.
        assertThat(packet.callers().omittedCount()).isGreaterThan(10);
        PackingEvidence ev = packet.packingEvidence().get("callers");
        assertThat(ev).isNotNull();
        // BOTH signals present: a non-zero byteTrimmed AND dropped == the cumulative omittedCount.
        assertThat(ev.byteTrimmed()).isPositive();
        assertThat(ev.dropped()).isEqualTo(packet.callers().omittedCount());
        // dropped exceeds byteTrimmed (the count cap contributed the first 10), proving both paths fired.
        assertThat(ev.dropped()).isGreaterThan(ev.byteTrimmed());
    }
}
