package io.effective.retrieval.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.core.api.model.PluginToolDescriptor;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import io.effective.retrieval.mcp.tools.GetToolDocsTool;
import io.effective.retrieval.mcp.tools.ToolDocsService;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

/**
 * Feature 269 (US4, FR-006/FR-007/FR-014/FR-015): the dispatch + unhappy-path + tier-independence contracts,
 * exercised through the REAL {@code GetToolDocsTool.handle(...)} MCP entrypoint (not a direct
 * {@code ToolDocsService} call).
 */
class GetToolDocsRoutingSectionsTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    private final GetToolDocsTool tool = new GetToolDocsTool();

    private Object handle(Map<String, Object> input) {
        return tool.handle(input);
    }

    private static Map<String, Object> input(String toolName, String section) {
        Map<String, Object> in = new LinkedHashMap<>();
        if (toolName != null) {
            in.put("toolName", toolName);
        }
        if (section != null) {
            in.put("section", section);
        }
        return in;
    }

    @Test
    void catalogSucceedsWithNoToolName() {
        Object result = handle(input(null, "catalog"));
        assertThat(JSON.valueToTree(result).has("families")).isTrue();
    }

    @Test
    void workflowsSucceedsWithNoToolName() {
        Object result = handle(input(null, "workflows"));
        assertThat(JSON.valueToTree(result).has("workflows")).isTrue();
    }

    @Test
    void catalogWithStaleToolNameIsByteIdenticalToWithout() {
        String without = ResponseJson.toJson(handle(input(null, "catalog")));
        String withStale = ResponseJson.toJson(handle(input("get_artifact", "catalog")));
        assertThat(withStale).as("FR-006: stale toolName ignored on catalog").isEqualTo(without);
    }

    @Test
    void workflowsWithStaleToolNameIsByteIdenticalToWithout() {
        String without = ResponseJson.toJson(handle(input(null, "workflows")));
        String withStale = ResponseJson.toJson(handle(input("nonexistent_tool", "workflows")));
        assertThat(withStale).as("FR-006: stale toolName ignored on workflows").isEqualTo(without);
    }

    @Test
    void routingWithoutToolNameIsInvalidParameters() {
        JsonNode result = JSON.valueToTree(handle(input(null, "routing")));
        assertThat(result.get("error").asText()).isEqualTo("invalid_parameters");
        assertThat(result.get("tool").asText()).isEqualTo("get_tool_docs");
        assertThat(result.get("message").asText()).contains("toolName is required");
    }

    @Test
    void routingWithUnknownToolNameIsInvalidParametersNamingTheTool() {
        JsonNode result = JSON.valueToTree(handle(input("does_not_exist", "routing")));
        assertThat(result.get("error").asText()).isEqualTo("invalid_parameters");
        assertThat(result.get("message").asText())
                .contains("unknown tool 'does_not_exist'")
                .contains("valid tools:");
    }

    @Test
    void routingForAKnownToolReturnsTheFiveFieldRecord() {
        JsonNode result = JSON.valueToTree(handle(input("describe_artifact_structure", "routing")));
        assertThat(result.get("toolName").asText()).isEqualTo("describe_artifact_structure");
        for (String field : List.of("whenToUse", "useInsteadOf", "pairsWith", "avoidWhen", "nextCalls")) {
            assertThat(result.has(field)).as("routing record must carry %s", field).isTrue();
        }
        // Feature 372 (FR-013/TQ-007): the example was get_artifact, asserting it prefers
        // describe_artifact_structure -- one half of a MUTUAL CYCLE, since the other tool declared
        // precedence right back. The direction is now asserted from the coherent side only:
        // describe_artifact_structure IS preferred over get_artifact (get_artifact's own avoidWhen
        // says "prefer the structured packet" and its nextCalls names this tool), and get_artifact
        // no longer claims the reverse.
        List<String> useInsteadOf = new ArrayList<>();
        result.get("useInsteadOf").forEach(n -> useInsteadOf.add(n.asText()));
        assertThat(useInsteadOf).contains("get_artifact");
    }

    @Test
    void unknownSectionListsAllEightSections() {
        JsonNode result = JSON.valueToTree(handle(input("get_artifact", "totally_bogus")));
        assertThat(result.get("error").asText()).isEqualTo("invalid_parameters");
        String message = result.get("message").asText();
        assertThat(message)
                .contains("catalog").contains("workflows").contains("routing")
                .contains("params").contains("output").contains("manual")
                .contains("examples").contains("all");
    }

    // ---- FR-015 tier-independence ----

    @Test
    void routingSectionsAreReachableAndCompleteUnderCoreTier() {
        // The catalog reads the Advanced-tier registry as its source of truth; even when the SERVER runs
        // Core-only, the served catalog must still cover all 27 tools. Drive the gateway directly to prove
        // tier-independence (the handler + ToolDocsService are themselves tier-independent — the gateway is
        // built here only to assert the Core surface still routes to the same docs path).
        Set<String> coreServed = McpServerMain.gatewayForTier(false).descriptors().stream()
                .map(PluginToolDescriptor::name)
                .collect(Collectors.toCollection(TreeSet::new));
        assertThat(coreServed).hasSize(13);

        // catalog/workflows/routing reachable (the docs surface is tier-independent today).
        assertThat(JSON.valueToTree(handle(input(null, "catalog"))).has("families")).isTrue();
        assertThat(JSON.valueToTree(handle(input(null, "workflows"))).has("workflows")).isTrue();
        assertThat(JSON.valueToTree(handle(input("get_artifact", "routing"))).get("toolName").asText())
                .isEqualTo("get_artifact");

        // The served catalog STILL covers all 27 Advanced tools regardless of the Core gateway.
        Set<String> advanced = McpServerMain.gatewayForTier(true).descriptors().stream()
                .map(PluginToolDescriptor::name)
                .collect(Collectors.toCollection(TreeSet::new));
        JsonNode families = JSON.valueToTree(ToolDocsService.docs(null, "catalog")).get("families");
        List<String> covered = new ArrayList<>();
        families.forEach(f -> {
            f.get("primary").forEach(n -> covered.add(n.asText()));
            f.get("secondary").forEach(n -> covered.add(n.asText()));
        });
        assertThat(new TreeSet<>(covered))
                .as("catalog must document all 29 Advanced tools even under Core tier")
                .isEqualTo(advanced);
    }
}
