package io.effective.retrieval.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.Set;
import java.util.TreeSet;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 266 US3 (FR-013..018) — the CENTRAL unknown-parameter seam at {@code callTool} → {@code gateway.invoke}.
 * <ul>
 *   <li>Every in-scope tool (Groups A+B+C) rejects an unknown top-level key with the consistent
 *       {@code invalid_parameters} envelope (offending key named, allowed keys sorted, tool identified).</li>
 *   <li>An empty/absent arg map is NEVER rejected (FR-018).</li>
 *   <li>{@code query_graph} keeps its distinct {@code graph_query.unknown_parameter} code and is the negative
 *       lenient control — NOT routed through the bare envelope (FR-015 / RC-005).</li>
 *   <li>{@code assemble_review_context} validates TOP-LEVEL keys only; an unknown NESTED sub-key is lenient.</li>
 *   <li>The coverage guard locks the exact in-scope tool set (FR-017).</li>
 * </ul>
 */
class UnknownParameterSeamTest {

    // The exact documented in-scope set (Groups A + B + C). query_graph is DELIBERATELY ABSENT.
    private static final Set<String> EXPECTED_CENTRAL_TOOLS = Set.of(
            // Group A (7)
            "get_cluster_info", "get_plugin_info", "quality_report", "traverse", "trace_boundary_flow",
            "manage_project_index", "manage_snapshot",
            // Group B (7) — Feature 321: + check_facts.
            "read_cached_result", "assemble_related_context", "find_unreferenced", "explain_stack_trace",
            "detect_smells", "get_tool_docs", "check_facts",
            // Group C (14) — Feature 292: + resolve_symbol.
            "search_artifacts", "get_artifact", "search_source", "get_architecture", "get_test_coverage",
            "assemble_fix_context", "assemble_review_context", "get_code_fragment", "validate_refactoring",
            "recommend_tests", "describe_artifact_structure", "impact", "explain_related", "resolve_symbol");

    @ParameterizedTest
    @ValueSource(strings = {
            // Group C (the previously-lenient 14 — Feature 292: + resolve_symbol):
            "search_artifacts", "get_artifact", "search_source", "get_architecture", "get_test_coverage",
            "assemble_fix_context", "assemble_review_context", "get_code_fragment", "validate_refactoring",
            "recommend_tests", "describe_artifact_structure", "impact", "explain_related", "resolve_symbol",
            // Group B (the converged 7 — Feature 321: + check_facts):
            "read_cached_result", "assemble_related_context", "find_unreferenced", "explain_stack_trace",
            "detect_smells", "get_tool_docs", "check_facts"})
    void unknownKeyIsRejectedWithTheConsistentEnvelope(String tool) throws Exception {
        JsonNode r = call(tool, "{\"__totally_unknown_key__\":1}");
        assertThat(r.path("error").textValue())
                .as("expected invalid_parameters for " + tool + ", got " + r)
                .isEqualTo("invalid_parameters");
        assertThat(r.path("tool").textValue()).isEqualTo(tool);
        assertThat(r.path("message").textValue())
                .contains("__totally_unknown_key__").contains("allowed:");
        // The envelope must NOT carry the query_graph-specific code (it is the bare shared envelope).
        assertThat(r.path("code").textValue()).isNull();
    }

    @Test
    void implExpandIsAcceptedOnSearchArtifactsButRejectedElsewhere() throws Exception {
        JsonNode accepted = call("search_artifacts", "{\"query\":\"order\",\"implExpand\":true}");
        assertThat(accepted.path("error").textValue())
                .as("implExpand must be accepted on search_artifacts, got " + accepted)
                .isNotEqualTo("invalid_parameters");

        JsonNode rejected = call("get_architecture", "{\"implExpand\":true}");
        assertThat(rejected.path("error").textValue())
                .as("implExpand is NOT allow-listed on get_architecture")
                .isEqualTo("invalid_parameters");
        assertThat(rejected.path("message").textValue()).contains("implExpand");
    }

    @Test
    void searchArtifactsAllowedKeysIncludeImplExpand() {
        assertThat(McpServerMain.allowedKeysFor("search_artifacts")).contains("implExpand");
        assertThat(McpServerMain.allowedKeysFor("get_artifact")).doesNotContain("implExpand");
    }

    @Test
    void recallFloorIsAcceptedOnSearchArtifactsButRejectedElsewhere() throws Exception {
        JsonNode accepted = call("search_artifacts", "{\"query\":\"order\",\"recallFloor\":true}");
        assertThat(accepted.path("error").textValue())
                .as("recallFloor must be accepted on search_artifacts, got " + accepted)
                .isNotEqualTo("invalid_parameters");

        JsonNode rejected = call("get_architecture", "{\"recallFloor\":true}");
        assertThat(rejected.path("error").textValue())
                .as("recallFloor is NOT allow-listed on get_architecture")
                .isEqualTo("invalid_parameters");
        assertThat(rejected.path("message").textValue()).contains("recallFloor");
    }

    @Test
    void searchArtifactsAllowedKeysIncludeRecallFloor() {
        assertThat(McpServerMain.allowedKeysFor("search_artifacts")).contains("recallFloor");
        assertThat(McpServerMain.allowedKeysFor("get_artifact")).doesNotContain("recallFloor");
    }

    @Test
    void roleDemoteIsAcceptedOnSearchArtifactsButRejectedElsewhere() throws Exception {
        JsonNode accepted = call("search_artifacts", "{\"query\":\"order\",\"roleDemote\":false}");
        assertThat(accepted.path("error").textValue())
                .as("roleDemote must be accepted on search_artifacts, got " + accepted)
                .isNotEqualTo("invalid_parameters");

        JsonNode rejected = call("get_architecture", "{\"roleDemote\":false}");
        assertThat(rejected.path("error").textValue())
                .as("roleDemote is NOT allow-listed on get_architecture")
                .isEqualTo("invalid_parameters");
        assertThat(rejected.path("message").textValue()).contains("roleDemote");
    }

    @Test
    void searchArtifactsAllowedKeysIncludeRoleDemote() {
        assertThat(McpServerMain.allowedKeysFor("search_artifacts")).contains("roleDemote");
        assertThat(McpServerMain.allowedKeysFor("get_artifact")).doesNotContain("roleDemote");
    }

    @Test
    void collapseMembersIsAcceptedOnSearchArtifactsButRejectedElsewhere() throws Exception {
        JsonNode accepted = call("search_artifacts", "{\"query\":\"order\",\"collapseMembers\":true}");
        assertThat(accepted.path("error").textValue())
                .as("collapseMembers must be accepted on search_artifacts, got " + accepted)
                .isNotEqualTo("invalid_parameters");

        JsonNode rejected = call("get_architecture", "{\"collapseMembers\":true}");
        assertThat(rejected.path("error").textValue())
                .as("collapseMembers is NOT allow-listed on get_architecture")
                .isEqualTo("invalid_parameters");
        assertThat(rejected.path("message").textValue()).contains("collapseMembers");
    }

    @Test
    void searchArtifactsAllowedKeysIncludeCollapseMembers() {
        assertThat(McpServerMain.allowedKeysFor("search_artifacts")).contains("collapseMembers");
        assertThat(McpServerMain.allowedKeysFor("get_artifact")).doesNotContain("collapseMembers");
    }

    @Test
    void groupByIsAcceptedOnSearchArtifactsButRejectedElsewhere() throws Exception {
        JsonNode accepted = call("search_artifacts", "{\"query\":\"order\",\"groupBy\":\"file\"}");
        assertThat(accepted.path("error").textValue())
                .as("groupBy must be accepted on search_artifacts, got " + accepted)
                .isNotEqualTo("invalid_parameters");

        JsonNode rejected = call("get_architecture", "{\"groupBy\":\"file\"}");
        assertThat(rejected.path("error").textValue())
                .as("groupBy is NOT allow-listed on get_architecture")
                .isEqualTo("invalid_parameters");
        assertThat(rejected.path("message").textValue()).contains("groupBy");
    }

    @Test
    void searchArtifactsAllowedKeysIncludeGroupBy() {
        assertThat(McpServerMain.allowedKeysFor("search_artifacts")).contains("groupBy");
        assertThat(McpServerMain.allowedKeysFor("get_artifact")).doesNotContain("groupBy");
    }

    @Test
    void subjectSeedIsAcceptedOnSearchArtifactsButRejectedElsewhere() throws Exception {
        // Feature 299 (T010): subjectSeed is allow-listed ONLY on search_artifacts.
        JsonNode accepted = call("search_artifacts", "{\"query\":\"order\",\"subjectSeed\":true}");
        assertThat(accepted.path("error").textValue())
                .as("subjectSeed must be accepted on search_artifacts, got " + accepted)
                .isNotEqualTo("invalid_parameters");

        JsonNode rejected = call("get_architecture", "{\"subjectSeed\":true}");
        assertThat(rejected.path("error").textValue())
                .as("subjectSeed is NOT allow-listed on get_architecture")
                .isEqualTo("invalid_parameters");
        assertThat(rejected.path("message").textValue()).contains("subjectSeed");
    }

    @Test
    void searchArtifactsAllowedKeysIncludeSubjectSeed() {
        assertThat(McpServerMain.allowedKeysFor("search_artifacts")).contains("subjectSeed");
        assertThat(McpServerMain.allowedKeysFor("get_artifact")).doesNotContain("subjectSeed");
    }

    @Test
    void memberSeedIsAcceptedOnSearchArtifactsButRejectedElsewhere() throws Exception {
        // Feature 309 (S1/FR-017): memberSeed is allow-listed ONLY on search_artifacts, exactly as
        // subjectSeed is — extending the seam, not bypassing it.
        JsonNode accepted = call("search_artifacts", "{\"query\":\"order\",\"memberSeed\":true}");
        assertThat(accepted.path("error").textValue())
                .as("memberSeed must be accepted on search_artifacts, got " + accepted)
                .isNotEqualTo("invalid_parameters");

        JsonNode rejected = call("get_architecture", "{\"memberSeed\":true}");
        assertThat(rejected.path("error").textValue())
                .as("memberSeed is NOT allow-listed on get_architecture")
                .isEqualTo("invalid_parameters");
        assertThat(rejected.path("message").textValue()).contains("memberSeed");
    }

    @Test
    void searchArtifactsAllowedKeysIncludeMemberSeed() {
        assertThat(McpServerMain.allowedKeysFor("search_artifacts")).contains("memberSeed");
        assertThat(McpServerMain.allowedKeysFor("get_artifact")).doesNotContain("memberSeed");
    }

    @Test
    void aMisspeltMemberSeedIsStillRejectedOnSearchArtifacts() throws Exception {
        // Feature 309 regression: adding memberSeed to the allow-list must not loosen the central
        // unknown-key rejection — a near-miss key is the case a looser matcher would let through.
        JsonNode rejected = call("search_artifacts", "{\"query\":\"order\",\"memberSeeed\":true}");
        assertThat(rejected.path("error").textValue()).isEqualTo("invalid_parameters");
        assertThat(rejected.path("message").textValue()).contains("memberSeeed");
    }

    @Test
    void subjectAnchorIsAcceptedOnSearchArtifactsButRejectedElsewhere() throws Exception {
        // Feature 402 (FR-003): subjectAnchor is allow-listed ONLY on search_artifacts, extending the seam
        // exactly as subjectSeed (299) and memberSeed (309) did.
        JsonNode accepted = call("search_artifacts", "{\"query\":\"order\",\"subjectAnchor\":true}");
        assertThat(accepted.path("error").textValue())
                .as("subjectAnchor must be accepted on search_artifacts, got " + accepted)
                .isNotEqualTo("invalid_parameters");

        JsonNode rejected = call("get_architecture", "{\"subjectAnchor\":true}");
        assertThat(rejected.path("error").textValue())
                .as("subjectAnchor is NOT allow-listed on get_architecture")
                .isEqualTo("invalid_parameters");
        assertThat(rejected.path("message").textValue()).contains("subjectAnchor");
    }

    @Test
    void searchArtifactsAllowedKeysIncludeSubjectAnchor() {
        assertThat(McpServerMain.allowedKeysFor("search_artifacts")).contains("subjectAnchor");
        assertThat(McpServerMain.allowedKeysFor("get_artifact")).doesNotContain("subjectAnchor");
    }

    @Test
    void aMisspeltSubjectAnchorIsStillRejectedOnSearchArtifacts() throws Exception {
        JsonNode rejected = call("search_artifacts", "{\"query\":\"order\",\"subjectAnchorr\":true}");
        assertThat(rejected.path("error").textValue()).isEqualTo("invalid_parameters");
        assertThat(rejected.path("message").textValue()).contains("subjectAnchorr");
    }

    @Test
    void unknownKeyStillRejectedOnSearchArtifacts() throws Exception {
        // Feature 299 regression: adding subjectSeed to the allow-list must NOT loosen the central
        // unknown-key rejection for a genuinely unknown key.
        JsonNode rejected = call("search_artifacts", "{\"query\":\"order\",\"subjectSeeed\":true}");
        assertThat(rejected.path("error").textValue()).isEqualTo("invalid_parameters");
        assertThat(rejected.path("message").textValue()).contains("subjectSeeed");
    }

    @Test
    void graphExpandIsAcceptedOnSearchArtifactsButRejectedElsewhere() throws Exception {
        // Feature 280 (FR-018/FR-019): graphExpand is allow-listed ONLY on search_artifacts. The central
        // seam must NOT reject it on search_artifacts (it is a known key now), and MUST still reject it on a
        // tool that does not allow-list it (e.g. get_architecture).
        JsonNode accepted = call("search_artifacts", "{\"query\":\"order\",\"graphExpand\":true}");
        assertThat(accepted.path("error").textValue())
                .as("graphExpand must be accepted on search_artifacts, got " + accepted)
                .isNotEqualTo("invalid_parameters");

        JsonNode rejected = call("get_architecture", "{\"graphExpand\":true}");
        assertThat(rejected.path("error").textValue())
                .as("graphExpand is NOT allow-listed on get_architecture")
                .isEqualTo("invalid_parameters");
        assertThat(rejected.path("message").textValue()).contains("graphExpand");
    }

    @Test
    void searchArtifactsAllowedKeysIncludeGraphExpand() {
        // The per-tool allowed-keys contract must reflect graphExpand on search_artifacts ONLY.
        assertThat(McpServerMain.allowedKeysFor("search_artifacts")).contains("graphExpand");
        assertThat(McpServerMain.allowedKeysFor("get_artifact")).doesNotContain("graphExpand");
    }

    @Test
    void emptyParameterMapIsNeverRejected() throws Exception {
        // FR-018: no keys ⇒ no unknown keys. A representative sample across groups.
        for (String tool : new String[] {"get_architecture", "search_artifacts", "detect_smells",
                "get_test_coverage"}) {
            JsonNode r = call(tool, "{}");
            assertThat(r.path("error").textValue())
                    .as(tool + " with {} must not be rejected")
                    .isNotEqualTo("invalid_parameters");
        }
    }

    @Test
    void queryGraphKeepsItsDistinctCodeAndIsNotRoutedThroughTheSharedEnvelope() throws Exception {
        // FR-015 / RC-005: the explicit negative lenient control. query_graph self-rejects with its OWN code.
        JsonNode r = call("query_graph", "{\"__totally_unknown_key__\":1}");
        assertThat(r.path("error").textValue()).isEqualTo("invalid_parameters");
        assertThat(r.path("code").textValue()).isEqualTo("graph_query.unknown_parameter");
        assertThat(r.path("tool").textValue()).isEqualTo("query_graph");
        // It is NOT routed through the central bare-envelope seam (which never sets a code).
        assertThat(McpServerMain.centralUnknownKeyTools()).doesNotContain("query_graph");
    }

    @Test
    void assembleReviewContextRejectsUnknownTopLevelKeyButIsLenientOnNestedSubKeys() throws Exception {
        // An unknown TOP-LEVEL key is rejected.
        JsonNode rejected = call("assemble_review_context", "{\"bogusTopLevel\":1,\"role\":\"reviewer\"}");
        assertThat(rejected.path("error").textValue()).isEqualTo("invalid_parameters");
        assertThat(rejected.path("message").textValue()).contains("bogusTopLevel");

        // An unknown NESTED sub-key (inside a known top-level object) is NOT rejected by the central seam
        // (deliberate top-level-only boundary; the tool parses nested keys itself).
        JsonNode lenient = call("assemble_review_context",
                "{\"role\":\"reviewer\",\"targets\":{\"unknownNested\":\"x\"}}");
        assertThat(lenient.path("error").textValue()).isNotEqualTo("invalid_parameters");
    }

    @Test
    void coverageGuardLocksTheExactInScopeToolSet() {
        // FR-017: the central seam covers EXACTLY Groups A+B+C; query_graph is the one preserved-distinct tool.
        assertThat(new TreeSet<>(McpServerMain.centralUnknownKeyTools()))
                .isEqualTo(new TreeSet<>(EXPECTED_CENTRAL_TOOLS));
        assertThat(McpServerMain.centralUnknownKeyTools()).doesNotContain("query_graph");
    }

    @Test
    void noRegisteredAdvancedTierToolIsSilentlyLenient() {
        // FR-013a / RC-005 mechanical negative guard: EVERY tool registered in the advanced-tier gateway must
        // be EITHER in the central in-scope set OR be query_graph (the one preserved-distinct rejector). No
        // registered tool may remain silently lenient (an unenforced unknown-key gap). This catches a future
        // tool that is added to the gateway but forgotten in CENTRAL_ALLOWED_KEYS.
        TreeSet<String> registered = new TreeSet<>();
        McpServerMain.gatewayForTier(true).descriptors()
                .forEach(d -> registered.add(d.name()));
        TreeSet<String> enforced = new TreeSet<>(McpServerMain.centralUnknownKeyTools());
        enforced.add("query_graph"); // its own distinct-code rejector (FR-015), still NOT silently lenient.
        // Feature 272: structural_search self-validates its NESTED predicate tree (the query_graph posture),
        // rejecting an unknown top-level key with its own structural_search.unknown_parameter code — EXCLUDED
        // from the central flat allow-list yet NOT silently lenient. Guarded by StructuralSearchToolContractTest.
        enforced.add("structural_search");
        assertThat(registered)
                .as("registered advanced-tier tools with no unknown-key enforcement: %s",
                        difference(registered, enforced))
                .allMatch(enforced::contains);
    }

    private static java.util.Set<String> difference(java.util.Set<String> a, java.util.Set<String> b) {
        java.util.Set<String> d = new TreeSet<>(a);
        d.removeAll(b);
        return d;
    }

    private static JsonNode call(String tool, String argumentsJson) throws Exception {
        JsonNode response = McpEntrypointFixture.responses(McpEntrypointFixture.invoke(
                McpServerMain.gatewayForTier(true),
                McpEntrypointFixture.frame(
                        "{\"jsonrpc\":\"2.0\",\"id\":\"t\",\"method\":\"tools/call\",\"params\":{\"name\":\""
                                + tool + "\",\"arguments\":" + argumentsJson + "}}")).stdout()).get(0);
        return McpEntrypointFixture.toolCallContent(response);
    }
}
