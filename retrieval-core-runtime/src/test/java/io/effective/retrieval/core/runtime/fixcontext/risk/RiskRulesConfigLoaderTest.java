package io.effective.retrieval.core.runtime.fixcontext.risk;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.runtime.schema.EdgeTypeRegistry;
import io.effective.retrieval.core.runtime.schema.SchemaRegistry;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 181 (FR-005/009/010/011/014, SC-005) — the single resolver loads a REAL temp project-root
 * {@code .er/risk-rules.yaml} (not an in-memory map) so the malformed / unknown-edge / unknown-fact diagnostics
 * are proven production-reachable. Reject-and-default-per-element; never throws.
 */
class RiskRulesConfigLoaderTest {

    private final RiskRulesConfigLoader loader = new RiskRulesConfigLoader();

    private static EdgeTypeRegistry registry() {
        // A registry that knows "calls" (a declared engine edge type) — plus the manual.* wildcard from build().
        // The 10-arg PluginDescriptor overload derives one EdgeTypeDeclaration per linkTypes() name.
        PluginDescriptor descriptor = new PluginDescriptor("test-plugin", "1",
                List.of(), List.of(), List.of(), List.of("calls"), List.of(),
                List.of(), List.of(), List.of());
        return EdgeTypeRegistry.build(List.of(descriptor), new SchemaRegistry());
    }

    private List<String> warnings;

    private RiskRuleSet resolve(Path root) {
        warnings = new ArrayList<>();
        return loader.resolve(root, registry(), warnings::add);
    }

    private static void write(Path root, String yaml) throws Exception {
        Path file = root.resolve(".er").resolve("risk-rules.yaml");
        Files.createDirectories(file.getParent());
        Files.writeString(file, yaml);
    }

    // ===== absent / empty (T015) =====

    @Test
    void absentFileUsesDefaultsNoWarning(@TempDir Path root) {
        RiskRuleSet set = resolve(root);
        assertThat(warnings).isEmpty();
        assertThat(set.rules()).isEqualTo(DefaultRiskRules.RULES);
        assertThat(set.weights()).isEqualTo(ChangeRiskWeights.DEFAULT);
        assertThat(set.bandCutoffs()).containsExactly(34, 67);
    }

    @Test
    void emptyFileUsesDefaultsNoWarning(@TempDir Path root) throws Exception {
        write(root, "");
        RiskRuleSet set = resolve(root);
        assertThat(warnings).isEmpty();
        assertThat(set.rules()).isEqualTo(DefaultRiskRules.RULES);
    }

    @Test
    void malformedYamlFallsBackToDefaultsWithWarning(@TempDir Path root) throws Exception {
        write(root, "weights: [this is not a map\n  : :"); // unparseable
        RiskRuleSet set = resolve(root);
        assertThat(warnings).contains(ChangeRiskCodes.MALFORMED_SETTINGS);
        assertThat(set.rules()).isEqualTo(DefaultRiskRules.RULES);
    }

    @Test
    void nonIntegralWeightDefaultsThatValueWithWarning(@TempDir Path root) throws Exception {
        write(root, "weights:\n  blastRadius: 0.5\n");
        RiskRuleSet set = resolve(root);
        assertThat(warnings).contains(ChangeRiskCodes.MALFORMED_SETTINGS);
        assertThat(set.weights().blastRadius()).isEqualTo(ChangeRiskWeights.DEFAULT_WEIGHT_BP);
    }

    @Test
    void unknownWeightsKeySurfacesUnknownKey(@TempDir Path root) throws Exception {
        write(root, "weights:\n  speed: 5000\n");
        RiskRuleSet set = resolve(root);
        assertThat(warnings).contains(ChangeRiskCodes.UNKNOWN_KEY);
        assertThat(set.weights()).isEqualTo(ChangeRiskWeights.DEFAULT);
    }

    @Test
    void validWeightsAndCutoffsLoad(@TempDir Path root) throws Exception {
        write(root, "weights:\n  blastRadius: 3000\nbandCutoffs:\n  medium: 40\n  high: 80\n");
        RiskRuleSet set = resolve(root);
        assertThat(warnings).isEmpty();
        assertThat(set.weights().blastRadius()).isEqualTo(3000);
        assertThat(set.bandCutoffs()).containsExactly(40, 80);
    }

    // ===== project rules: fire / override / disable / shadow (T016) =====

    @Test
    void projectRuleWithProjectNamespacedCodeLoads(@TempDir Path root) throws Exception {
        write(root, "rules:\n"
                + "  - id: myRule\n"
                + "    axis: blastRadius\n"
                + "    conditions: [{ fact: inboundCallerCount, op: \">\", operand: 100 }]\n"
                + "    score: 90\n"
                + "    reasonCode: project.huge_fanout\n");
        RiskRuleSet set = resolve(root);
        assertThat(warnings).isEmpty();
        RiskRule project = set.rules().stream().filter(r -> r.id().equals("myRule")).findFirst().orElseThrow();
        assertThat(project.reasonCode()).isEqualTo("project.huge_fanout");
        assertThat(project.outcome()).isInstanceOf(RiskRule.Score.class);
    }

    @Test
    void projectRuleEmittingClosedCodeOnDefaultAxisIsRejected(@TempDir Path root) throws Exception {
        write(root, "rules:\n"
                + "  - id: badCode\n"
                + "    axis: blastRadius\n"
                + "    conditions: [{ fact: inboundCallerCount, op: \">\", operand: 100 }]\n"
                + "    score: 90\n"
                + "    reasonCode: MANY_CALLERS\n");
        RiskRuleSet set = resolve(root);
        assertThat(warnings).contains(RiskRuleCodes.INVALID_RULE);
        assertThat(set.rules()).noneMatch(r -> r.id().equals("badCode"));
        // the defaults still load
        assertThat(set.rules()).anyMatch(r -> r.id().equals("blastRadius.callers"));
    }

    @Test
    void projectRuleOverridesDefaultByIdInPlace(@TempDir Path root) throws Exception {
        write(root, "rules:\n"
                + "  - id: blastRadius.manyCallers\n"
                + "    axis: blastRadius\n"
                + "    conditions: [{ fact: inboundCallerCount, op: \">=\", operand: 20 }]\n"
                + "    score: 0\n"
                + "    reasonCode: MANY_CALLERS\n");
        RiskRuleSet set = resolve(root);
        assertThat(warnings).isEmpty();
        RiskRule overridden = set.rules().stream()
                .filter(r -> r.id().equals("blastRadius.manyCallers")).findFirst().orElseThrow();
        assertThat(((RiskRule.Condition) overridden.conditions().get(0)).operand()).isEqualTo(20);
        // override is in place: rule count unchanged (no append)
        assertThat(set.rules()).hasSize(DefaultRiskRules.RULES.size());
    }

    @Test
    void disableDefaultByIdLoadsAsDisabled(@TempDir Path root) throws Exception {
        write(root, "rules:\n"
                + "  - id: dataRisk.entity\n"
                + "    axis: dataRisk\n"
                + "    enabled: false\n"
                + "    conditions: [{ fact: persistedEntityMember, op: \"==\", operand: true }]\n"
                + "    score: 50\n"
                + "    reasonCode: PERSISTED_ENTITY_MEMBER\n");
        RiskRuleSet set = resolve(root);
        RiskRule disabled = set.rules().stream()
                .filter(r -> r.id().equals("dataRisk.entity")).findFirst().orElseThrow();
        assertThat(disabled.enabled()).isFalse();
    }

    // ===== edge-type + fact validation (T017) =====

    @Test
    void unknownEdgeTypeIsRejected(@TempDir Path root) throws Exception {
        write(root, "rules:\n"
                + "  - id: edgey\n"
                + "    axis: blastRadius\n"
                + "    conditions: [{ fact: 'edgeCount(\"no_such_edge\")', op: \">\", operand: 0 }]\n"
                + "    score: 50\n"
                + "    reasonCode: project.edgey\n");
        RiskRuleSet set = resolve(root);
        assertThat(warnings).contains(RiskRuleCodes.UNKNOWN_EDGE_TYPE);
        assertThat(set.rules()).noneMatch(r -> r.id().equals("edgey"));
    }

    @Test
    void knownEngineEdgeTypeLoads(@TempDir Path root) throws Exception {
        write(root, "rules:\n"
                + "  - id: callsEdge\n"
                + "    axis: blastRadius\n"
                + "    conditions: [{ fact: 'edgeCount(\"calls\")', op: \">\", operand: 5 }]\n"
                + "    score: 60\n"
                + "    reasonCode: project.calls_edge\n");
        RiskRuleSet set = resolve(root);
        assertThat(warnings).isEmpty();
        assertThat(set.rules()).anyMatch(r -> r.id().equals("callsEdge"));
        assertThat(set.referencedEdgeTypes()).contains("calls");
    }

    @Test
    void manualPrefixedEdgeTypeIsAccepted(@TempDir Path root) throws Exception {
        write(root, "rules:\n"
                + "  - id: manualEdge\n"
                + "    axis: blastRadius\n"
                + "    conditions: [{ fact: 'edgeCount(\"manual.reviewed_by\")', op: \">\", operand: 0 }]\n"
                + "    score: 10\n"
                + "    reasonCode: project.manual_edge\n");
        RiskRuleSet set = resolve(root);
        assertThat(warnings).isEmpty();
        assertThat(set.rules()).anyMatch(r -> r.id().equals("manualEdge"));
    }

    @Test
    void unknownFactIsRejected(@TempDir Path root) throws Exception {
        write(root, "rules:\n"
                + "  - id: bogus\n"
                + "    axis: blastRadius\n"
                + "    conditions: [{ fact: notAFact, op: \">\", operand: 0 }]\n"
                + "    score: 50\n"
                + "    reasonCode: project.bogus\n");
        RiskRuleSet set = resolve(root);
        assertThat(warnings).contains(RiskRuleCodes.UNKNOWN_FACT);
        assertThat(set.rules()).noneMatch(r -> r.id().equals("bogus"));
    }

    // Feature 189 REWRITE (was enabledRuleReferencingReservedFactIsRejected — the EXACT input this
    // feature makes loadable, FR-010/US2-AC1): crossed_boundary_count is computed now, so the enabled
    // boundary rule LOADS with zero rejection diagnostics and participates.
    @Test
    void enabledRuleReferencingBoundaryFactNowLoadsAndParticipates(@TempDir Path root) throws Exception {
        write(root, "rules:\n"
                + "  - id: boundaryActive\n"
                + "    axis: blastRadius\n"
                + "    conditions: [{ fact: crossed_boundary_count, op: \">\", operand: 0 }]\n"
                + "    scoreDelta: 25\n"
                + "    reasonCode: project.boundary\n");
        RiskRuleSet set = resolve(root);
        assertThat(warnings).isEmpty();
        RiskRule boundary = set.rules().stream()
                .filter(r -> r.id().equals("boundaryActive")).findFirst().orElseThrow();
        assertThat(boundary.enabled()).isTrue();
        assertThat(boundary.conditions()).hasSize(1);
        assertThat(boundary.conditions().get(0).fact()).isEqualTo(RiskRuleCodes.FACT_CROSSED_BOUNDARY_COUNT);
    }

    // Feature 189 (FR-010): the reserved-fact rejection MECHANISM is retained for future reserved facts
    // but is documented-inert — RESERVED_FACTS is empty, so no YAML input can trigger the
    // enabled-reserved INVALID_RULE branch today (no test-only sentinel: that would need a production
    // injection seam, the 171/175 fake-surface class).
    @Test
    void reservedFactGuardIsRetainedButInert() {
        assertThat(RiskRuleCodes.RESERVED_FACTS).isEmpty();
        assertThat(RiskRuleCodes.FACT_NAMES).contains(RiskRuleCodes.FACT_CROSSED_BOUNDARY_COUNT);
    }

    @Test
    void disabledReservedRuleLoadsAsDocumentedSlot(@TempDir Path root) throws Exception {
        write(root, "rules:\n"
                + "  - id: blastRadius.boundary\n"
                + "    axis: blastRadius\n"
                + "    enabled: false\n"
                + "    conditions: [{ fact: crossed_boundary_count, op: \">\", operand: 0 }]\n"
                + "    scoreDelta: 0\n"
                + "    reasonCode: CROSSED_MODULE_BOUNDARY\n");
        RiskRuleSet set = resolve(root);
        // No INVALID_RULE — a disabled reserved rule loads (overrides the default boundary slot by id).
        assertThat(warnings).doesNotContain(RiskRuleCodes.INVALID_RULE);
        RiskRule boundary = set.rules().stream()
                .filter(r -> r.id().equals("blastRadius.boundary")).findFirst().orElseThrow();
        assertThat(boundary.enabled()).isFalse();
    }

    @Test
    void ruleWithTwoOutcomesIsRejected(@TempDir Path root) throws Exception {
        write(root, "rules:\n"
                + "  - id: twoOut\n"
                + "    axis: blastRadius\n"
                + "    conditions: []\n"
                + "    score: 50\n"
                + "    scoreDelta: 10\n"
                + "    reasonCode: project.two\n");
        RiskRuleSet set = resolve(root);
        assertThat(warnings).contains(RiskRuleCodes.INVALID_RULE);
        assertThat(set.rules()).noneMatch(r -> r.id().equals("twoOut"));
    }

    @Test
    void badOperatorIsRejected(@TempDir Path root) throws Exception {
        write(root, "rules:\n"
                + "  - id: badOp\n"
                + "    axis: blastRadius\n"
                + "    conditions: [{ fact: inboundCallerCount, op: \"!=\", operand: 0 }]\n"
                + "    score: 50\n"
                + "    reasonCode: project.bad_op\n");
        RiskRuleSet set = resolve(root);
        assertThat(warnings).contains(RiskRuleCodes.INVALID_RULE);
        assertThat(set.rules()).noneMatch(r -> r.id().equals("badOp"));
    }

    @Test
    void bucketStepDeserializationGeAndScore(@TempDir Path root) throws Exception {
        write(root, "rules:\n"
                + "  - id: customBucket\n"
                + "    axis: blastRadius\n"
                + "    conditions: []\n"
                + "    bucket:\n"
                + "      fact: inboundCallerCount\n"
                + "      steps:\n"
                + "        - { ge: 0, score: 0 }\n"
                + "        - { ge: 5, score: 40 }\n"
                + "        - { ge: 50, score: 90 }\n");
        RiskRuleSet set = resolve(root);
        assertThat(warnings).isEmpty();
        RiskRule rule = set.rules().stream().filter(r -> r.id().equals("customBucket")).findFirst().orElseThrow();
        RiskRule.Bucket bucket = (RiskRule.Bucket) rule.outcome();
        assertThat(bucket.fact()).isEqualTo("inboundCallerCount");
        assertThat(bucket.steps()).containsExactly(
                new RiskRule.Step(0, 0), new RiskRule.Step(5, 40), new RiskRule.Step(50, 90));
    }

    @Test
    void rejectedRuleDoesNotDropTheRestOfTheValidSet(@TempDir Path root) throws Exception {
        write(root, "rules:\n"
                + "  - id: bogus\n"
                + "    axis: blastRadius\n"
                + "    conditions: [{ fact: notAFact, op: \">\", operand: 0 }]\n"
                + "    score: 50\n"
                + "    reasonCode: project.bogus\n"
                + "  - id: goodRule\n"
                + "    axis: blastRadius\n"
                + "    conditions: [{ fact: inboundCallerCount, op: \">\", operand: 200 }]\n"
                + "    score: 100\n"
                + "    reasonCode: project.good\n");
        RiskRuleSet set = resolve(root);
        assertThat(set.rules()).noneMatch(r -> r.id().equals("bogus"));
        assertThat(set.rules()).anyMatch(r -> r.id().equals("goodRule"));
    }
}
