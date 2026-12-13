package contract;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.cli.commands.FixContextCommand;
import io.effective.retrieval.core.runtime.fixcontext.FixContextPacket;
import io.effective.retrieval.core.runtime.fixcontext.FixContextPacket.FileList;
import io.effective.retrieval.core.runtime.fixcontext.FixContextPacket.NeighborList;
import io.effective.retrieval.core.runtime.fixcontext.FixContextPacket.Subject;
import io.effective.retrieval.core.runtime.fixcontext.FixContextPacket.Uncertainty;
import io.effective.retrieval.core.runtime.fixcontext.packing.PackingEvidence;
import io.effective.retrieval.mcp.tools.AssembleFixContextTool;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 156 (T030 / FR-014/SC-006) — the {@code packingEvidence} block renders the SAME field set on the
 * MCP payload and the CLI text (constitution V parity). Asserts every MCP field value also appears in the CLI
 * rendering for a truncated fix-context section.
 */
class PackingEvidenceMcpCliParityTest {

    private static FixContextPacket truncatedPacket() {
        Subject subject = new Subject("java.method:a.S#m()", "m", "a.S#m()", "java.method", "java.class:a.S",
                "a/S.java", 1, 2, "EXACT");
        PackingEvidence ev = PackingEvidence.builder("multiplicity+confidence")
                .truncated(true).kept(50).dropped(13).minKeptScore(6000).maxDroppedScore(5999).byteTrimmed(2)
                .addDropped("java.method:a.Z#x()", 5999)
                .weights(Map.of("role.service", 20000))
                .configWarnings(List.of("packing.unknown_key"))
                .build();
        return new FixContextPacket(FixContextPacket.STATUS_OK, subject,
                new NeighborList(List.of(), true, 13, "callers@after=z"), new NeighborList(List.of(), false, 0, null),
                null, false, new FileList(List.of(), false, 0, null), new FileList(List.of(), false, 0, null),
                new Uncertainty(0, 0, 0, 0), null, null, FixContextPacket.CrossModule.EMPTY,
                Map.of("callers", ev), null);
    }

    @SuppressWarnings("unchecked")
    @Test
    void mcpAndCliRenderTheSamePackingEvidenceFields() {
        FixContextPacket packet = truncatedPacket();
        Map<String, Object> mcp = (Map<String, Object>)
                ((Map<String, Object>) AssembleFixContextTool.toPayload(packet).get("packingEvidence")).get("callers");
        String cli = new FixContextCommand().render(packet);

        // Every MCP scalar field value appears in the CLI text (same field set, constitution V parity).
        assertThat(cli).contains("packingEvidence[callers]");
        assertThat(cli).contains("scoreBasis=" + mcp.get("scoreBasis"));
        assertThat(cli).contains("kept=" + mcp.get("kept"));
        assertThat(cli).contains("dropped=" + mcp.get("dropped"));
        assertThat(cli).contains("minKeptScore=" + mcp.get("minKeptScore"));
        assertThat(cli).contains("maxDroppedScore=" + mcp.get("maxDroppedScore"));
        assertThat(cli).contains("byteTrimmed=" + mcp.get("byteTrimmed"));
        assertThat(cli).contains("weights=" + mcp.get("weights"));
        assertThat(cli).contains("configWarnings=" + mcp.get("configWarnings"));
        // the topDropped sample id + score render on both.
        List<Map<String, Object>> top = (List<Map<String, Object>>) mcp.get("topDropped");
        assertThat(cli).contains("id=" + top.get(0).get("id"));
        assertThat(cli).contains("score=" + top.get(0).get("score"));
    }
}
