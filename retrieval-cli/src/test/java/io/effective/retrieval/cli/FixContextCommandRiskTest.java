package io.effective.retrieval.cli;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.cli.commands.FixContextCommand;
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
 * Feature 153 (T025) — the CLI {@code fix-context} render surfaces the {@code risk} block (overall band +
 * dominantAxis + the four sub-scores with reasons/missingEvidence + weights + basis + any configWarnings).
 */
class FixContextCommandRiskTest {

    @Test
    void rendersTheRiskBlock() {
        Subject subject = new Subject("java.method:a.S#m()", "m", "a.S#m()", "java.method", "java.class:a.S",
                "a/S.java", 1, 2, "EXACT");
        SubScore blast = new SubScore(ChangeRiskCodes.AXIS_BLAST_RADIUS, 75, ChangeRiskCodes.BAND_HIGH,
                List.of(ChangeRiskCodes.MANY_CALLERS), List.of());
        SubScore dataRisk = new SubScore(ChangeRiskCodes.AXIS_DATA_RISK, 0, ChangeRiskCodes.BAND_LOW,
                List.of(), List.of(ChangeRiskCodes.NO_PERSISTENCE_LINK));
        RiskBlock risk = new RiskBlock(new RiskBlock.Overall(ChangeRiskCodes.BAND_HIGH, 75),
                ChangeRiskCodes.AXIS_BLAST_RADIUS, List.of(blast, dataRisk),
                Map.of(ChangeRiskCodes.AXIS_BLAST_RADIUS, 10000), RiskBlock.BASIS,
                List.of(ChangeRiskCodes.MALFORMED_SETTINGS));
        FixContextPacket packet = new FixContextPacket(FixContextPacket.STATUS_OK, subject,
                new NeighborList(List.of(), false, 0, null), new NeighborList(List.of(), false, 0, null),
                null, true, new FileList(List.of(), false, 0, null), new FileList(List.of(), false, 0, null),
                new Uncertainty(0, 0, 0, 0), risk, null, FixContextPacket.CrossModule.EMPTY, null, null);

        String out = new FixContextCommand().render(packet);

        assertThat(out).contains("risk: overall=high (75), dominantAxis=blastRadius");
        assertThat(out).contains("blastRadius=75 [high] reasons=[MANY_CALLERS]");
        assertThat(out).contains("dataRisk=0 [low] missingEvidence=[no-persistence-link]");
        assertThat(out).contains("configWarnings=[changeRisk.malformed_settings]");
        assertThat(out).contains("basis: " + RiskBlock.BASIS);
    }

    @Test
    void omitsRiskOnErrorPackets() {
        FixContextPacket packet = new FixContextPacket(FixContextPacket.STATUS_NOT_INDEXED, null,
                new NeighborList(List.of(), false, 0, null), new NeighborList(List.of(), false, 0, null),
                null, false, new FileList(List.of(), false, 0, null), new FileList(List.of(), false, 0, null),
                new Uncertainty(0, 0, 0, 0), null, FixContextPacket.NOT_INDEXED_HINT,
                FixContextPacket.CrossModule.EMPTY, null, null);
        String out = new FixContextCommand().render(packet);
        assertThat(out).doesNotContain("risk:");
    }
}
