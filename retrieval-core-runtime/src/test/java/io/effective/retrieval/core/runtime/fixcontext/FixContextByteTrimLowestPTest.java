package io.effective.retrieval.core.runtime.fixcontext;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.runtime.fixcontext.FixContextPacket.Neighbor;
import io.effective.retrieval.core.runtime.fixcontext.packing.PackingEvidence;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Feature 156 (T015 / FR-008/M-1/G2.5-M3) — the {@code RESPONSE_SIZE_CEILING} byte trim drops the LOWEST-P
 * single edge (recomputed from the current kept set), not the display-last; the surviving display order is
 * preserved; {@code truncated}/{@code omittedCount}/{@code followupHandle} are re-marked; and the section's
 * {@link PackingEvidence} reports a non-zero {@code byteTrimmed} count with {@code dropped == omittedCount}.
 */
class FixContextByteTrimLowestPTest {

    private static final int CEILING = 262_144;
    private final FixContextReadModel model = new FixContextReadModel();
    private static final String SUBJECT = "java.method:com.example.Hub#busy()";

    @Test
    void byteCeilingDropsLowestPriorityEdgeAndRecordsByteTrim() {
        // Many long-id callers to blow the byte ceiling; one HEURISTIC caller (lowest band) must be the FIRST
        // dropped by the byte trim (band-primary lowest-P), not the display-last EXACT/INFERRED caller.
        FixContextFixtures.Builder b = FixContextFixtures.builder()
                .add(SUBJECT, "java.method", "busy", "a/Hub.java");
        String pad = "x".repeat(3000);
        // 49 INFERRED callers with very long ids (huge serialized size).
        for (int i = 0; i < 49; i++) {
            String c = "java.method:com.example." + pad + ".I" + i + "#x()";
            b.add(c, "java.method", "x", "c/" + pad + i + ".java", Confidence.INFERRED)
                    .calls(c, SUBJECT, Confidence.INFERRED, "exact-member", 1);
        }
        // One HEURISTIC caller whose id sorts EARLY (aaa) so display-last would NOT pick it — lowest-P must.
        String heur = "java.method:com.example.aaaHeuristic#x()";
        b.add(heur, "java.method", "x", "c/heur.java", Confidence.HEURISTIC)
                .calls(heur, SUBJECT, Confidence.HEURISTIC, "declaring-class-fallback", 3);
        FixContextPacket packet = model.assemble(b.build(), SUBJECT);

        // The packet fits within the ceiling.
        assertThat(serializedSize(packet)).isLessThanOrEqualTo(CEILING);
        // The byte trim engaged on callers and recorded a byteTrimmed count.
        assertThat(packet.callers().truncated()).isTrue();
        PackingEvidence ev = packet.packingEvidence().get("callers");
        assertThat(ev).isNotNull();
        assertThat(ev.byteTrimmed()).isPositive();
        assertThat(ev.dropped()).isEqualTo(packet.callers().omittedCount());
        // The HEURISTIC (lowest-band, lowest-P) caller is the one dropped — NOT a higher-band caller.
        List<String> kept = packet.callers().neighbors().stream().map(Neighbor::targetId).toList();
        assertThat(kept).doesNotContain(heur);
        // The surviving callers keep their existing display order.
        assertThat(kept).isSortedAccordingTo(String::compareTo);
        // followupHandle re-marked to the new display-last id.
        assertThat(packet.callers().followupHandle())
                .isEqualTo("callers@after=" + kept.get(kept.size() - 1));
    }

    private static int serializedSize(FixContextPacket packet) {
        try {
            return new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsBytes(packet).length;
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }
}
