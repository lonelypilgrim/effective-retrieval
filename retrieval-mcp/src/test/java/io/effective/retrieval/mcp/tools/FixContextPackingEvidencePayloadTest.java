package io.effective.retrieval.mcp.tools;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.runtime.fixcontext.FixContextPacket;
import io.effective.retrieval.core.runtime.fixcontext.FixContextPacket.FileList;
import io.effective.retrieval.core.runtime.fixcontext.FixContextPacket.NeighborList;
import io.effective.retrieval.core.runtime.fixcontext.FixContextPacket.Subject;
import io.effective.retrieval.core.runtime.fixcontext.FixContextPacket.Uncertainty;
import io.effective.retrieval.core.runtime.fixcontext.packing.PackingEvidence;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 156 (T027 / FR-009/FR-014/SC-006) — {@code AssembleFixContextTool.toPayload} emits a top-level
 * section-keyed {@code packingEvidence} map ONLY when ≥1 section truncated (absent otherwise → byte-identical),
 * with the exact field values + the active {@code scoreBasis}.
 */
class FixContextPackingEvidencePayloadTest {

    private static Subject subject() {
        return new Subject("java.method:a.S#m()", "m", "a.S#m()", "java.method", "java.class:a.S",
                "a/S.java", 1, 2, "EXACT");
    }

    private static FixContextPacket packet(Map<String, PackingEvidence> evidence) {
        return new FixContextPacket(FixContextPacket.STATUS_OK, subject(),
                new NeighborList(List.of(), true, 13, "callers@after=z"), new NeighborList(List.of(), false, 0, null),
                null, false, new FileList(List.of(), false, 0, null), new FileList(List.of(), false, 0, null),
                new Uncertainty(0, 0, 0, 0), null, null, FixContextPacket.CrossModule.EMPTY, evidence, null);
    }

    @SuppressWarnings("unchecked")
    @Test
    void sectionKeyedPackingEvidenceEmittedOnlyWhenTruncated() {
        PackingEvidence callers = PackingEvidence.builder("multiplicity+confidence")
                .truncated(true).kept(50).dropped(13).minKeptScore(6000).maxDroppedScore(5999).byteTrimmed(0)
                .addDropped("java.method:a.Z#x()", 5999)
                .weights(Map.of("role.service", 20000))
                .build();
        Map<String, Object> payload = AssembleFixContextTool.toPayload(packet(Map.of("callers", callers)));
        assertThat(payload).containsKey("packingEvidence");
        Map<String, Object> sections = (Map<String, Object>) payload.get("packingEvidence");
        assertThat(sections).containsOnlyKeys("callers");
        Map<String, Object> ev = (Map<String, Object>) sections.get("callers");
        assertThat(ev.get("scoreBasis")).isEqualTo("multiplicity+confidence");
        assertThat(ev.get("kept")).isEqualTo(50);
        assertThat(ev.get("dropped")).isEqualTo(13);
        assertThat(ev.get("minKeptScore")).isEqualTo(6000);
        assertThat(ev.get("maxDroppedScore")).isEqualTo(5999);
        assertThat(ev.get("byteTrimmed")).isEqualTo(0);
        assertThat(ev.get("weights")).isEqualTo(Map.of("role.service", 20000));
        assertThat((List<Map<String, Object>>) ev.get("topDropped")).hasSize(1);
    }

    @Test
    void noPackingEvidenceFieldWhenNothingTruncated() {
        Map<String, Object> payload = AssembleFixContextTool.toPayload(packet(null));
        assertThat(payload).doesNotContainKey("packingEvidence");
    }

    @SuppressWarnings("unchecked")
    @Test
    void degenerateNoneBasisOmitsBoundaryScores() {
        PackingEvidence callers = PackingEvidence.builder("none").truncated(true).kept(50).dropped(5)
                .addDropped("x", 1).build();
        Map<String, Object> payload = AssembleFixContextTool.toPayload(packet(Map.of("callers", callers)));
        Map<String, Object> ev = (Map<String, Object>)
                ((Map<String, Object>) payload.get("packingEvidence")).get("callers");
        assertThat(ev).doesNotContainKey("minKeptScore").doesNotContainKey("maxDroppedScore");
    }
}
