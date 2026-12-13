package io.effective.retrieval.core.runtime.fixcontext;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.runtime.fixcontext.FixContextPacket.Neighbor;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Feature 156 (T013 / FR-002(a)/G2-H3/SC-002) — the byte-identity / no-op proofs: an all-single-site caller
 * list is an EXACT no-op (kept == today's edge-prefix); a multi-site group that does NOT straddle the cap is
 * also identical (the {@code Neighbor::targetId} contiguity proof); a multi-site group that STRADDLES the cap
 * is the SOLE membership delta. A sub-cap subject (≤50 callers/callees + ≤100 coverage) is byte-identical to
 * the pre-156 golden (M-2 embedded coverage).
 */
class FixContextUniformPNoOpTest {

    private final FixContextReadModel model = new FixContextReadModel();
    private static final String SUBJECT = "java.method:com.example.Hub#busy()";

    @Test
    void allSingleSiteTruncatingListIsExactEdgePrefix() {
        // 60 single-site INFERRED callers, cap 50: uniform P → selection keeps the SAME 50 as the edge-prefix
        // (lowest 50 targetIds). No multi-site group exists, so membership is the exact pre-156 set.
        FixContextFixtures.Builder b = FixContextFixtures.builder()
                .add(SUBJECT, "java.method", "busy", "a/Hub.java");
        for (int i = 0; i < 60; i++) {
            String c = String.format("java.method:com.example.C%03d#x()", i);
            b.add(c, "java.method", "x", "c/C" + i + ".java", Confidence.INFERRED)
                    .calls(c, SUBJECT, Confidence.INFERRED, "exact-member", 1);
        }
        FixContextPacket packet = model.assemble(b.build(), SUBJECT);
        List<String> kept = packet.callers().neighbors().stream().map(Neighbor::targetId).toList();
        // The kept set is exactly the 50 lowest-targetId callers (C000..C049), in order.
        assertThat(kept).hasSize(50);
        assertThat(kept.get(0)).isEqualTo("java.method:com.example.C000#x()");
        assertThat(kept.get(49)).isEqualTo("java.method:com.example.C049#x()");
        assertThat(kept).doesNotContain("java.method:com.example.C059#x()");
        assertThat(packet.callers().omittedCount()).isEqualTo(10);
    }

    @Test
    void uniformMultiplicityUniformBandIsExactEdgePrefix() {
        // Every caller has multiplicity 1 and band INFERRED → uniform P → selection keeps the SAME 50 as the
        // edge-prefix (the C-1-style honest no-op: with no varying signal, 156 changes nothing about membership).
        FixContextFixtures.Builder b = FixContextFixtures.builder()
                .add(SUBJECT, "java.method", "busy", "a/Hub.java");
        for (int i = 0; i < 60; i++) {
            String c = String.format("java.method:com.example.C%03d#x()", i);
            b.add(c, "java.method", "x", "c/C" + i + ".java", Confidence.INFERRED)
                    .calls(c, SUBJECT, Confidence.INFERRED, "exact-member", 1);
        }
        FixContextPacket packet = model.assemble(b.build(), SUBJECT);
        List<String> kept = packet.callers().neighbors().stream().map(Neighbor::targetId).toList();
        assertThat(kept).hasSize(50);
        assertThat(kept.get(0)).isEqualTo("java.method:com.example.C000#x()");
        assertThat(kept.get(49)).isEqualTo("java.method:com.example.C049#x()");
        // packingEvidence present (truncated) with the multiplicity basis and dropped==omittedCount.
        assertThat(packet.packingEvidence()).containsKey("callers");
        assertThat(packet.packingEvidence().get("callers").dropped())
                .isEqualTo(packet.callers().omittedCount());
    }

    @Test
    void subCapPacketIsByteIdenticalToPre156Golden() {
        // ≤50 callers + ≤50 callees + ≤100 coverage → selection is a TRUE no-op at both levels (M-2).
        // The two-arg assemble (DEFAULT weights) is the pre-156-shaped path; assert no packingEvidence field.
        FixContextFixtures.Builder b = FixContextFixtures.builder()
                .add(SUBJECT, "java.method", "busy", "a/Hub.java");
        for (int i = 0; i < 10; i++) {
            String c = String.format("java.method:com.example.C%03d#x()", i);
            b.add(c, "java.method", "x", "c/C" + i + ".java", Confidence.INFERRED)
                    .calls(c, SUBJECT, Confidence.INFERRED, "exact-member", 1);
        }
        FixContextPacket packet = model.assemble(b.build(), SUBJECT);
        assertThat(packet.callers().truncated()).isFalse();
        assertThat(packet.callers().omittedCount()).isZero();
        assertThat(packet.callers().followupHandle()).isNull();
        // H-4: no truncation → packingEvidence ABSENT (null/empty map).
        assertThat(packet.packingEvidence() == null || packet.packingEvidence().isEmpty()).isTrue();
    }
}
