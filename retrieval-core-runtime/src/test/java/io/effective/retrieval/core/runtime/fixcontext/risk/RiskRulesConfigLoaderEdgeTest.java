package io.effective.retrieval.core.runtime.fixcontext.risk;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.runtime.schema.EdgeTypeRegistry;
import io.effective.retrieval.core.runtime.schema.SchemaRegistry;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 181 — additional loader/validation edge cases (each a DISTINCT behavior, not a renamed copy): operand
 * coercion, multiple project rules, all-four weight override, partial band cutoffs, missingEvidence list/scalar
 * parsing, non-list rules block, null registry conservatism, the {@code <}/{@code <=}/{@code <=} operators,
 * boolean operand on a bool fact, and the bucket-on-edgeCount path.
 */
class RiskRulesConfigLoaderEdgeTest {

    private final RiskRulesConfigLoader loader = new RiskRulesConfigLoader();
    private final RiskRuleEngine engine = new RiskRuleEngine();

    private static EdgeTypeRegistry registry() {
        PluginDescriptor descriptor = new PluginDescriptor("test-plugin", "1",
                List.of(), List.of(), List.of(), List.of("calls"), List.of(),
                List.of(), List.of(), List.of());
        return EdgeTypeRegistry.build(List.of(descriptor), new SchemaRegistry());
    }

    private List<String> warnings;

    private RiskRuleSet resolve(Path root, EdgeTypeRegistry reg) {
        warnings = new ArrayList<>();
        return loader.resolve(root, reg, warnings::add);
    }

    private static void write(Path root, String yaml) throws Exception {
        Path file = root.resolve(".er").resolve("risk-rules.yaml");
        Files.createDirectories(file.getParent());
        Files.writeString(file, yaml);
    }

    @Test
    void allFourAxisWeightsOverrideLoad(@TempDir Path root) throws Exception {
        write(root, "weights:\n  testGap: 1000\n  blastRadius: 2000\n  dataRisk: 3000\n  uncertainty: 4000\n");
        RiskRuleSet set = resolve(root, registry());
        assertThat(warnings).isEmpty();
        assertThat(set.weights()).isEqualTo(new ChangeRiskWeights(1000, 2000, 3000, 4000));
    }

    @Test
    void partialBandCutoffsKeepDefaultForMissing(@TempDir Path root) throws Exception {
        write(root, "bandCutoffs:\n  high: 80\n");
        RiskRuleSet set = resolve(root, registry());
        assertThat(set.bandCutoffs()).containsExactly(34, 80); // medium keeps the default
    }

    @Test
    void multipleProjectRulesAllLoadAndFire(@TempDir Path root) throws Exception {
        write(root, "rules:\n"
                + "  - id: a\n    axis: blastRadius\n"
                + "    conditions: [{ fact: inboundCallerCount, op: \">\", operand: 5 }]\n"
                + "    score: 60\n    reasonCode: project.a\n"
                + "  - id: b\n    axis: blastRadius\n"
                + "    conditions: [{ fact: inboundCallerCount, op: \">\", operand: 5 }]\n"
                + "    scoreDelta: 10\n    reasonCode: project.b\n");
        RiskRuleSet set = resolve(root, registry());
        assertThat(warnings).isEmpty();
        RiskFacts facts = new RiskFacts(1, 0, 10, false, false, false, 0, false, 0, 0, Map.of());
        RiskBlock block = engine.evaluate(facts, set);
        SubScore blast = block.subScores().stream()
                .filter(s -> s.name().equals(ChangeRiskCodes.AXIS_BLAST_RADIUS)).findFirst().orElseThrow();
        assertThat(blast.reasons()).contains("project.a", "project.b");
        // base bucket(10)=50, project a max(60), + delta 10 = min(100, 60+10) = 70.
        assertThat(blast.score()).isEqualTo(70);
    }

    @Test
    void missingEvidenceListParses(@TempDir Path root) throws Exception {
        write(root, "rules:\n"
                + "  - id: miss\n    axis: uncertainty\n    conditions: []\n"
                + "    score: 0\n    missingEvidence: [no-exact-call-edges, no-churn-data]\n");
        RiskRuleSet set = resolve(root, registry());
        RiskRule rule = set.rules().stream().filter(r -> r.id().equals("miss")).findFirst().orElseThrow();
        assertThat(rule.missingEvidenceCodes()).containsExactly(
                ChangeRiskCodes.NO_EXACT_CALL_EDGES, ChangeRiskCodes.NO_CHURN_DATA);
    }

    @Test
    void missingEvidenceScalarParses(@TempDir Path root) throws Exception {
        write(root, "rules:\n"
                + "  - id: miss1\n    axis: dataRisk\n    conditions: []\n"
                + "    score: 0\n    missingEvidence: no-persistence-link\n");
        RiskRuleSet set = resolve(root, registry());
        RiskRule rule = set.rules().stream().filter(r -> r.id().equals("miss1")).findFirst().orElseThrow();
        assertThat(rule.missingEvidenceCodes()).containsExactly(ChangeRiskCodes.NO_PERSISTENCE_LINK);
    }

    @Test
    void nonListRulesBlockIsMalformed(@TempDir Path root) throws Exception {
        write(root, "rules: not-a-list\n");
        resolve(root, registry());
        assertThat(warnings).contains(ChangeRiskCodes.MALFORMED_SETTINGS);
    }

    @Test
    void edgeCountWithNullRegistryRejectsAsUnknown(@TempDir Path root) throws Exception {
        write(root, "rules:\n"
                + "  - id: e\n    axis: blastRadius\n"
                + "    conditions: [{ fact: 'edgeCount(\"calls\")', op: \">\", operand: 0 }]\n"
                + "    score: 50\n    reasonCode: project.e\n");
        resolve(root, null); // null registry → conservative: edge type cannot be validated → unknown
        assertThat(warnings).contains(RiskRuleCodes.UNKNOWN_EDGE_TYPE);
    }

    @Test
    void lessThanOperatorEvaluates(@TempDir Path root) throws Exception {
        write(root, "rules:\n"
                + "  - id: lowCallers\n    axis: blastRadius\n"
                + "    conditions: [{ fact: inboundCallerCount, op: \"<\", operand: 2 }]\n"
                + "    score: 5\n    reasonCode: project.low\n");
        RiskRuleSet set = resolve(root, registry());
        assertThat(warnings).isEmpty();
        RiskFacts oneCaller = new RiskFacts(1, 0, 1, false, false, false, 0, false, 0, 0, Map.of());
        SubScore blast = engine.evaluate(oneCaller, set).subScores().stream()
                .filter(s -> s.name().equals(ChangeRiskCodes.AXIS_BLAST_RADIUS)).findFirst().orElseThrow();
        assertThat(blast.reasons()).contains("project.low");
    }

    @Test
    void lessThanOrEqualAndBooleanOperandEvaluate(@TempDir Path root) throws Exception {
        write(root, "rules:\n"
                + "  - id: notEntry\n    axis: blastRadius\n"
                + "    conditions:\n"
                + "      - { fact: publicEntrypoint, op: \"==\", operand: false }\n"
                + "      - { fact: inboundCallerCount, op: \"<=\", operand: 3 }\n"
                + "    score: 7\n    reasonCode: project.not_entry\n");
        RiskRuleSet set = resolve(root, registry());
        assertThat(warnings).isEmpty();
        RiskFacts facts = new RiskFacts(1, 0, 3, false, false, false, 0, false, 0, 0, Map.of());
        SubScore blast = engine.evaluate(facts, set).subScores().stream()
                .filter(s -> s.name().equals(ChangeRiskCodes.AXIS_BLAST_RADIUS)).findFirst().orElseThrow();
        assertThat(blast.reasons()).contains("project.not_entry");
    }

    @Test
    void bucketOutcomeOnEdgeCountFact(@TempDir Path root) throws Exception {
        write(root, "rules:\n"
                + "  - id: callsBucket\n    axis: blastRadius\n    conditions: []\n"
                + "    bucket:\n      fact: 'edgeCount(\"calls\")'\n"
                + "      steps:\n        - { ge: 0, score: 0 }\n        - { ge: 3, score: 60 }\n");
        // NOTE: bucket fact validation uses the raw fact name; an edgeCount-with-arg in a bucket is not in
        // FACT_NAMES verbatim → unknown_fact. This documents that buckets use plain facts (defaults never use
        // edgeCount in a bucket).
        resolve(root, registry());
        assertThat(warnings).contains(RiskRuleCodes.UNKNOWN_FACT);
    }

    @Test
    void blankIdRuleIsRejected(@TempDir Path root) throws Exception {
        write(root, "rules:\n"
                + "  - id: ''\n    axis: blastRadius\n    conditions: []\n    score: 10\n    reasonCode: project.x\n");
        RiskRuleSet set = resolve(root, registry());
        assertThat(warnings).contains(RiskRuleCodes.INVALID_RULE);
        assertThat(set.rules()).hasSize(DefaultRiskRules.RULES.size());
    }

    @Test
    void ruleWithNoOutcomeIsRejected(@TempDir Path root) throws Exception {
        write(root, "rules:\n"
                + "  - id: noOut\n    axis: blastRadius\n    conditions: []\n    reasonCode: project.no_out\n");
        resolve(root, registry());
        assertThat(warnings).contains(RiskRuleCodes.INVALID_RULE);
    }
}
