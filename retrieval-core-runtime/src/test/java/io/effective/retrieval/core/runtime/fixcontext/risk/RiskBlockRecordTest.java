package io.effective.retrieval.core.runtime.fixcontext.risk;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 153 (T006) — the {@link RiskBlock} / {@link SubScore} record shapes + the CLOSED code vocabularies.
 */
class RiskBlockRecordTest {

    @Test
    void riskBlockCarriesTheMandatoryShape() {
        SubScore sub = new SubScore(ChangeRiskCodes.AXIS_BLAST_RADIUS, 100, ChangeRiskCodes.BAND_HIGH,
                List.of(ChangeRiskCodes.MANY_CALLERS), List.of());
        RiskBlock block = new RiskBlock(new RiskBlock.Overall(ChangeRiskCodes.BAND_HIGH, 100),
                ChangeRiskCodes.AXIS_BLAST_RADIUS, List.of(sub), Map.of(ChangeRiskCodes.AXIS_BLAST_RADIUS, 10000),
                RiskBlock.BASIS, List.of());
        assertThat(block.overall().band()).isEqualTo(ChangeRiskCodes.BAND_HIGH);
        assertThat(block.overall().score()).isEqualTo(100);
        assertThat(block.dominantAxis()).isEqualTo(ChangeRiskCodes.AXIS_BLAST_RADIUS);
        assertThat(block.subScores()).containsExactly(sub);
        assertThat(block.weights()).containsEntry(ChangeRiskCodes.AXIS_BLAST_RADIUS, 10000);
        assertThat(block.basis()).isNotBlank();
        assertThat(block.configWarnings()).isEmpty();
    }

    @Test
    void subScoreDefensivelyCopiesAndDefaultsNullLists() {
        SubScore sub = new SubScore(ChangeRiskCodes.AXIS_TEST_GAP, 0, ChangeRiskCodes.BAND_LOW, null, null);
        assertThat(sub.reasons()).isEmpty();
        assertThat(sub.missingEvidence()).isEmpty();
    }

    @Test
    void closedEnumsHaveTheExpectedMembers() {
        assertThat(ChangeRiskCodes.REASON_CODES).containsExactlyInAnyOrder(
                "NO_COVERING_TESTS", "NAMING_ONLY_COVERAGE", "MANY_CALLERS", "PUBLIC_ENTRYPOINT",
                "PERSISTED_ENTITY_MEMBER", "DEPRECATED_DECLARATION", "HEURISTIC_LINKS_ONLY",
                "UNRESOLVED_CANDIDATES", "INTERFACE_AMBIGUITY");
        assertThat(ChangeRiskCodes.REASON_CODES).doesNotContain("WRITES_TABLES");
        assertThat(ChangeRiskCodes.MISSING_EVIDENCE_CODES).containsExactlyInAnyOrder(
                "no-persistence-link", "no-churn-data", "no-exact-call-edges");
        assertThat(ChangeRiskCodes.CONFIG_WARNING_CODES).containsExactlyInAnyOrder(
                "changeRisk.malformed_settings", "changeRisk.unknown_key");
        assertThat(ChangeRiskCodes.AXIS_ORDER).containsExactly(
                "testGap", "blastRadius", "dataRisk", "uncertainty");
    }
}
