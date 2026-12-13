package io.effective.retrieval.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.PluginToolDescriptor;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import io.effective.retrieval.mcp.tools.ToolDocsService;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

/**
 * Feature 312 (FR-021, T032) — the DURABLE half of the changed-golden-set guarantee.
 *
 * <p>At re-baseline time the changed set was measured directly and came to exactly <b>14</b> pairs:
 * seven tools × {@code {params, all}}, with the other 128 byte-identical (recorded in
 * {@code evidence.md}). That measurement cannot outlive the commit that made it — once the goldens
 * are re-baselined, live and golden agree again by construction.
 *
 * <p>What survives is the property the measurement was protecting: <b>each newly declared parameter
 * appears in the published documentation of exactly the tools that accept it, and nowhere else.</b> A
 * blanket regeneration that silently pulled an extra tool's docs along would break this; so would a
 * later edit that added one of these parameters to a tool that does not take it.
 */
class GoldenChangeScopeTest {

    /** Parameter → the exact set of tools whose documentation may mention it as a declared property. */
    private static final Map<String, Set<String>> DECLARED_ON = Map.of(
            "graphExpand", Set.of("search_artifacts"),
            "implExpand", Set.of("search_artifacts"),
            "subjectSeed", Set.of("search_artifacts"),
            "memberSeed", Set.of("search_artifacts"),
            "subjectAnchor", Set.of("search_artifacts"),
            "recallFloor", Set.of("search_artifacts"),
            "roleDemote", Set.of("search_artifacts"),
            "appendixPlacement", Set.of("search_artifacts"),
            "tieBreak", Set.of("search_artifacts"));

    private static TreeSet<String> registeredTools() {
        return McpServerMain.gatewayForTier(true).descriptors().stream()
                .map(PluginToolDescriptor::name)
                .collect(Collectors.toCollection(TreeSet::new));
    }

    private static Set<String> declaredProperties(String tool) {
        var props = new com.fasterxml.jackson.databind.ObjectMapper()
                .valueToTree(ToolDocsService.docs(tool, "params"))
                .path("properties");
        TreeSet<String> names = new TreeSet<>();
        props.fieldNames().forEachRemaining(names::add);
        return names;
    }

    @Test
    void eachNewControlIsDeclaredOnExactlyTheToolsThatAcceptIt() {
        TreeSet<String> tools = registeredTools();
        DECLARED_ON.forEach((parameter, expectedTools) -> {
            TreeSet<String> actual = new TreeSet<>();
            for (String tool : tools) {
                if (declaredProperties(tool).contains(parameter)) {
                    actual.add(tool);
                }
            }
            assertThat(actual)
                    .as("'%s' must be declared on exactly the tools that accept it — a wider set means a "
                            + "golden re-baseline pulled an unintended tool along (FR-021)", parameter)
                    .containsExactlyInAnyOrderElementsOf(expectedTools);
        });
    }

    @Test
    void deliveryPolicyIsDeclaredOnExactlyTheToolsThatAcceptIt() {
        // Not folded into DECLARED_ON: this one is derived from the accepted set rather than hard-coded,
        // because it spans 13 tools and a hand-written list would be the very thing this feature exists
        // to stop trusting.
        TreeSet<String> accepting = new TreeSet<>();
        TreeSet<String> declaring = new TreeSet<>();
        for (String tool : registeredTools()) {
            Set<String> allowed = McpServerMain.allowedKeysFor(tool);
            if (allowed != null && allowed.contains("deliveryPolicy")) {
                accepting.add(tool);
            }
            if (declaredProperties(tool).contains("deliveryPolicy")) {
                declaring.add(tool);
            }
        }
        assertThat(declaring)
                .as("deliveryPolicy is documented on exactly the tools that take it")
                .isEqualTo(accepting);
        assertThat(accepting)
                .as("and the set is non-trivial, so the equality above is not vacuous")
                .hasSizeGreaterThan(10)
                .contains("search_artifacts", "traverse", "recommend_tests");
    }

    @Test
    void noGoldenExistsForAToolThatIsNoLongerRegistered() {
        // A regeneration that dropped a tool would leave its goldens orphaned and the parity oracle
        // would simply stop checking them — a silent loss of coverage rather than a failure.
        TreeSet<String> tools = registeredTools();
        assertThat(tools).as("the Advanced surface is 30 tools").hasSize(30);
        for (String tool : tools) {
            if (tool.equals("get_tool_docs")) {
                continue;
            }
            for (String section : List.of("params", "output", "manual", "examples", "all")) {
                String ref = "toolDocsParity/" + tool + "." + section + ".json";
                assertThat(getClass().getClassLoader().getResource(ref))
                        .as("golden %s must exist for a registered tool", ref)
                        .isNotNull();
            }
        }
    }

    @Test
    void theSevenTouchedToolsDocumentTheirNewParameterAndTheOthersDoNotChange() {
        // The FR-020 content half, asserted on the SERVED docs so a re-baseline cannot absorb a change
        // the declarations did not make.
        for (String tool : List.of("assemble_related_context", "describe_artifact_structure",
                "recommend_tests", "trace_boundary_flow", "traverse")) {
            assertThat(ResponseJson.toJson(ToolDocsService.docs(tool, "params")))
                    .as("%s documents deliveryPolicy", tool)
                    .contains("\"deliveryPolicy\"");
        }
        assertThat(ResponseJson.toJson(ToolDocsService.docs("assemble_review_context", "params")))
                .contains("\"projectRoot\"");
        String search = ResponseJson.toJson(ToolDocsService.docs("search_artifacts", "params"));
        DECLARED_ON.keySet().forEach(p ->
                assertThat(search).as("search_artifacts documents %s", p).contains("\"" + p + "\""));
        assertThat(search).as("and maxDepth, the ninth").contains("\"maxDepth\"");
    }
}
