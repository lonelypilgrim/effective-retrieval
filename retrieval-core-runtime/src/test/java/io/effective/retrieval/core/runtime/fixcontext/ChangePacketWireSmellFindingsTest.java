package io.effective.retrieval.core.runtime.fixcontext;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.smell.SmellEvidence;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 268 (T031a — FR-015/RC-003): the SHARED {@link ChangePacketWire#toWire} projection (used by BOTH
 * the MCP {@code AssembleFixContextTool} and the CLI fix-context render) emits the {@code smellFindings}
 * section present-when-populated and ABSENT when null — so the MCP and CLI surfaces are byte-identical.
 */
class ChangePacketWireSmellFindingsTest {

    @Test
    void wirePayloadEmitsThePopulatedSmellFindingsSection() {
        FixContextPacket.SmellFindingView view = new FixContextPacket.SmellFindingView(
                "dependency.hub:java.method:C#x", "dependency.hub", "EXACT",
                List.of(SmellEvidence.source("X.java", 12, 14)));
        FixContextPacket.SmellFindingsBlock block =
                new FixContextPacket.SmellFindingsBlock(List.of(view), false, 0);
        FixContextPacket packet = okPacketWith(block);

        Map<String, Object> wire = ChangePacketWire.toWire(packet);
        assertThat(wire).containsKey("smellFindings");
        @SuppressWarnings("unchecked")
        Map<String, Object> section = (Map<String, Object>) wire.get("smellFindings");
        assertThat(section).containsEntry("truncated", false).containsEntry("omittedCount", 0);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> findings = (List<Map<String, Object>>) section.get("findings");
        assertThat(findings).hasSize(1);
        assertThat(findings.get(0)).containsEntry("smellId", "dependency.hub:java.method:C#x")
                .containsEntry("smellKind", "dependency.hub")
                .containsEntry("confidence", "EXACT");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> ev = (List<Map<String, Object>>) findings.get(0).get("evidence");
        assertThat(ev.get(0)).containsEntry("structural", false).containsEntry("path", "X.java")
                .containsEntry("lineStart", 12).containsEntry("lineEnd", 14);
    }

    @Test
    void wirePayloadOmitsAnAbsentSmellFindingsSection() {
        FixContextPacket packet = okPacketWith(null); // null block → canonical ctor keeps it null → absent key.
        Map<String, Object> wire = ChangePacketWire.toWire(packet);
        assertThat(wire).doesNotContainKey("smellFindings");
    }

    private static FixContextPacket okPacketWith(FixContextPacket.SmellFindingsBlock block) {
        return new FixContextPacket(FixContextPacket.STATUS_OK,
                new FixContextPacket.Subject("java.class:C", "C", "com.example.C", "java.class", null,
                        "C.java", 10, 20, "EXACT"),
                new FixContextPacket.NeighborList(List.of(), false, 0, null),
                new FixContextPacket.NeighborList(List.of(), false, 0, null),
                null, false,
                new FixContextPacket.FileList(List.of(), false, 0, null),
                new FixContextPacket.FileList(List.of(), false, 0, null),
                new FixContextPacket.Uncertainty(0, 0, 0, 0), null, null,
                FixContextPacket.CrossModule.EMPTY, null, null, null, null, List.of(), List.of(), List.of(),
                false, null, null, block);
    }
}
