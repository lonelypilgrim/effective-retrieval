package io.effective.retrieval.mcp.tools;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.runtime.fixcontext.FixContextPacket;
import io.effective.retrieval.core.runtime.fixcontext.FixContextPacket.FileList;
import io.effective.retrieval.core.runtime.fixcontext.FixContextPacket.NeighborList;
import io.effective.retrieval.core.runtime.fixcontext.FixContextPacket.Subject;
import io.effective.retrieval.core.runtime.fixcontext.FixContextPacket.Uncertainty;
import io.effective.retrieval.core.runtime.fixcontext.risk.ChangeRiskCodes;
import io.effective.retrieval.core.runtime.fixcontext.risk.RiskBlock;
import io.effective.retrieval.core.runtime.fixcontext.risk.SubScore;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 153 (T022) — {@code AssembleFixContextTool.toPayload} maps the {@code risk} block (overall /
 * dominantAxis / subScores[name,score,band,reasons,missingEvidence] / weights / basis / configWarnings) AFTER
 * {@code uncertainty}; null on error packets; the descriptor description names the risk block + the
 * attention-not-verdict honesty.
 */
class AssembleFixContextToolRiskTest {

    private static FixContextPacket okPacketWithRisk(RiskBlock risk) {
        Subject subject = new Subject("java.method:a.S#m()", "m", "a.S#m()", "java.method", "java.class:a.S",
                "a/S.java", 1, 2, "EXACT");
        return new FixContextPacket(FixContextPacket.STATUS_OK, subject,
                new NeighborList(List.of(), false, 0, null), new NeighborList(List.of(), false, 0, null),
                null, false, new FileList(List.of(), false, 0, null), new FileList(List.of(), false, 0, null),
                new Uncertainty(0, 0, 0, 0), risk, null, FixContextPacket.CrossModule.EMPTY, null, null);
    }

    @SuppressWarnings("unchecked")
    @Test
    void toPayloadMapsTheRiskBlockAfterUncertainty() {
        SubScore blast = new SubScore(ChangeRiskCodes.AXIS_BLAST_RADIUS, 100, ChangeRiskCodes.BAND_HIGH,
                List.of(ChangeRiskCodes.MANY_CALLERS), List.of());
        SubScore dataRisk = new SubScore(ChangeRiskCodes.AXIS_DATA_RISK, 0, ChangeRiskCodes.BAND_LOW,
                List.of(), List.of(ChangeRiskCodes.NO_PERSISTENCE_LINK));
        RiskBlock risk = new RiskBlock(new RiskBlock.Overall(ChangeRiskCodes.BAND_HIGH, 100),
                ChangeRiskCodes.AXIS_BLAST_RADIUS, List.of(blast, dataRisk),
                Map.of(ChangeRiskCodes.AXIS_BLAST_RADIUS, 10000), RiskBlock.BASIS,
                List.of(ChangeRiskCodes.MALFORMED_SETTINGS));

        Map<String, Object> payload = AssembleFixContextTool.toPayload(okPacketWithRisk(risk));

        // ordering: risk comes after uncertainty.
        List<String> keys = List.copyOf(payload.keySet());
        assertThat(keys.indexOf("risk")).isGreaterThan(keys.indexOf("uncertainty"));

        Map<String, Object> riskPayload = (Map<String, Object>) payload.get("risk");
        Map<String, Object> overall = (Map<String, Object>) riskPayload.get("overall");
        assertThat(overall).containsEntry("band", "high").containsEntry("score", 100);
        assertThat(riskPayload.get("dominantAxis")).isEqualTo("blastRadius");
        assertThat(riskPayload.get("basis")).isEqualTo(RiskBlock.BASIS);
        assertThat((Map<String, Object>) riskPayload.get("weights")).containsEntry("blastRadius", 10000);
        assertThat((List<String>) riskPayload.get("configWarnings"))
                .containsExactly(ChangeRiskCodes.MALFORMED_SETTINGS);

        List<Map<String, Object>> subs = (List<Map<String, Object>>) riskPayload.get("subScores");
        assertThat(subs).hasSize(2);
        assertThat(subs.get(0)).containsEntry("name", "blastRadius").containsEntry("score", 100)
                .containsEntry("band", "high");
        assertThat((List<String>) subs.get(0).get("reasons")).containsExactly("MANY_CALLERS");
        assertThat((List<String>) subs.get(1).get("missingEvidence")).containsExactly("no-persistence-link");
    }

    @Test
    void riskIsNullOnErrorPackets() {
        FixContextPacket notIndexed = new FixContextPacket(FixContextPacket.STATUS_NOT_INDEXED, null,
                new NeighborList(List.of(), false, 0, null), new NeighborList(List.of(), false, 0, null),
                null, false, new FileList(List.of(), false, 0, null), new FileList(List.of(), false, 0, null),
                new Uncertainty(0, 0, 0, 0), null, FixContextPacket.NOT_INDEXED_HINT,
                FixContextPacket.CrossModule.EMPTY, null, null);
        Map<String, Object> payload = AssembleFixContextTool.toPayload(notIndexed);
        assertThat(payload).containsKey("risk");
        assertThat(payload.get("risk")).isNull();
    }

    @Test
    void descriptionNamesTheRiskBlockAndTheAttentionNotVerdictHonesty() {
        // Feature 177 (FIX 1): the rich risk-block honesty prose moved to the lossless MANUAL.
        String description = AssembleFixContextTool.MANUAL;
        assertThat(description).contains("risk").contains("dominantAxis")
                .contains("ORDER REVIEW ATTENTION").contains("NOT a verdict");
    }
}
