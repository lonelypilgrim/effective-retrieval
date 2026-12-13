package io.effective.retrieval.mcp;

import static io.effective.retrieval.mcp.McpEntrypointFixture.JSON;
import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.effective.retrieval.core.api.model.PluginToolDescriptor;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import io.effective.retrieval.mcp.tools.GetToolDocsTool;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class RowDefaultsDocumentationTest {
    private static final String MCP_REFERENCE = "toolName=get_tool_docs section=manual";
    private static final String CLI_REFERENCE = "er tool-docs get_tool_docs --section manual";

    @Test
    void everyRegisteredOutputSchemaPointsToTheSharedManual() {
        var tools = McpServerMain.gatewayForTier(true).descriptors().stream()
                .map(PluginToolDescriptor::name).toList();
        assertThat(tools).contains("get_tool_docs", "impact", "read_cached_result", "search_artifacts");
        tools.forEach(RowDefaultsDocumentationTest::documentedOutput);

        assertThat(documentedOutput("impact").path("oneOf").size()).isEqualTo(3);
        // Feature 518: get_artifact's success reply is branch 0 (branch 1 is not-found).
        assertThat(documentedOutput("get_artifact").path("oneOf").get(0).path("description").asText())
                .startsWith("Keys the shared serializer omits when empty");
        assertThat(documentedOutput("search_artifacts").findPath("files").path("description").asText())
                .contains("filesDefaults", "artifactDefaults", "rebuild location", "sort all members by rank");
    }

    @Test
    void initializeAndTheCallableManualPublishTheSameReconstructionRule() throws Exception {
        var gateway = McpServerMain.gatewayForTier(false);
        var invocation = McpEntrypointFixture.invoke(gateway, McpEntrypointFixture.frame("""
                {"jsonrpc":"2.0","id":1,"method":"initialize","params":{}}
                """) + McpEntrypointFixture.frame("""
                {"jsonrpc":"2.0","id":2,"method":"tools/call","params":{"name":"get_tool_docs",
                  "arguments":{"toolName":"get_tool_docs","section":"manual"}}}
                """));
        assertThat(invocation.exitCode()).isZero();
        var frames = McpEntrypointFixture.responses(invocation.stdout());
        assertThat(frames).hasSize(2);
        String manual = McpEntrypointFixture.toolCallContent(frames.get(1)).asText();
        String descriptor = new GetToolDocsTool().descriptor().description();
        assertThat(manual).startsWith(descriptor + "\n");
        String rule = manual.substring(descriptor.length() + 1);
        assertThat(rule).contains("sibling KDefaults in the same object", "{...KDefaults, ...rawRow}",
                "{...KDefaults.location, ...rawRow.location}", "missing raw location as empty",
                "Restore outer rows before nested arrays", "files[].artifacts", "page-level artifactDefaults",
                "search_artifacts output schema", "originating tool's output schema");
        assertThat(frames.getFirst().path("result").path("instructions").asText().lines())
                .contains(rule);
    }

    @ParameterizedTest
    @CsvSource({"search_artifacts,data", "impact,impacted", "traverse,data",
            "trace_boundary_flow,downstreamCalls", "explain_stack_trace,frames"})
    void eachNamedWireCarrierUsesSiblingDefaults(String tool, String key) throws Exception {
        var rows = fixtureRows("row-");
        var server = new MaddSeamTestSupport();
        server.register(tool, 65_536, ignored -> Map.of(key, rows));
        JsonNode wire = server.call(tool, Map.of());

        assertThat(wire.path(key + "Defaults").path("confidence").asText()).isEqualTo("EXACT");
        assertThat(wire.path(key).get(0).path("confidence").asText()).isEqualTo("HEURISTIC");
        assertThat(wire.path(key).get(1).has("location")).isFalse();
        ObjectNode shallow = ((ObjectNode) wire.path(key + "Defaults")).deepCopy()
                .setAll((ObjectNode) wire.path(key).get(2));
        assertThat(shallow.path("location").has("rangePrecision")).as("shallow merge loses precision").isFalse();
        assertThat(JSON.<JsonNode>valueToTree(restoreRows(wire, key))).isEqualTo(JSON.valueToTree(rows));
        assertWireDefaults(tool, wire, key + "Defaults");
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void outerRowsMustBeRestoredBeforeInnerDefaults(boolean shareHops) throws Exception {
        var paths = IntStream.range(0, 8)
                .mapToObj(i -> Map.of("id", "path-" + i, "hops", fixtureRows(shareHops ? "hop-" : "hop-" + i + "-")))
                .toList();
        JsonNode wire = JSON.readTree(ResponseJson.toJson(Map.of("data", paths)));
        assertThat(wire.path("dataDefaults").has("hops")).isEqualTo(shareHops);
        assertThat(wire.path("dataDefaults").path("hopsDefaults").path("confidence").asText())
                .isEqualTo("EXACT");
        JsonNode rawPath = wire.path("data").get(0);
        // An inner-first read cannot see the defaults, even when the nested array stays on the row.
        assertThat(rawPath.has("hopsDefaults")).isFalse();
        assertThat(rawPath.has("hops")).isEqualTo(!shareHops);
        var restored = restoreRows(wire, "data");
        for (ObjectNode path : restored) {
            path.set("hops", JSON.valueToTree(restoreRows(path, "hops")));
            path.remove("hopsDefaults");
        }
        assertThat(JSON.<JsonNode>valueToTree(restored)).isEqualTo(JSON.valueToTree(paths));
        assertWireDefaults("traverse", wire, "dataDefaults", "hopsDefaults");
    }

    static void assertWireDefaults(String tool, JsonNode wire, String... expected) {
        Set<String> keys = new TreeSet<>();
        collectDefaults(wire, keys);
        assertThat(keys).as("observed defaults in %s", tool).contains(expected);
        documentedOutput(tool);
    }

    private static void collectDefaults(JsonNode node, Set<String> keys) {
        node.fields().forEachRemaining(field -> {
            String name = field.getKey();
            if (name.endsWith("Defaults")) {
                String array = name.equals("artifactDefaults") ? "files"
                        : name.substring(0, name.length() - "Defaults".length());
                if (node.path(array).isArray()) {
                    assertThat(field.getValue().isObject()).as("defaults object for %s", array).isTrue();
                    keys.add(name);
                }
            } else if (field.getValue().isArray() && node.path(name + "Defaults").isObject()) {
                // A defaults template may carry an inner defaults object whose array is still on the row.
                restoreRows(node, name).forEach(row -> collectDefaults(row, keys));
            } else {
                collectDefaults(field.getValue(), keys);
            }
        });
        if (node.isArray()) node.forEach(element -> collectDefaults(element, keys));
    }

    private static JsonNode documentedOutput(String tool) {
        JsonNode schema = JSON.valueToTree(new GetToolDocsTool().handle(Map.of("toolName", tool, "section", "output")));
        assertThat(schema.path("description").asText()).as("output docs for %s", tool)
                .contains(MCP_REFERENCE, CLI_REFERENCE);
        return schema;
    }

    private static List<Map<String, Object>> fixtureRows(String idPrefix) {
        return IntStream.range(0, 10).mapToObj(i -> Map.<String, Object>of(
                "id", idPrefix + i, "confidence", i == 0 ? "HEURISTIC" : "EXACT",
                "location", i == 1 ? Map.of("rangePrecision", "EXACT")
                        : Map.of("path", "A.java", "rangePrecision", i == 0 ? "FILE_ONLY" : "EXACT")))
                .toList();
    }

    private static List<ObjectNode> restoreRows(JsonNode parent, String key) {
        ObjectNode defaults = (ObjectNode) parent.path(key + "Defaults");
        List<ObjectNode> rows = new ArrayList<>();
        for (JsonNode raw : parent.path(key)) {
            ObjectNode row = defaults.deepCopy().setAll((ObjectNode) raw);
            if (defaults.path("location") instanceof ObjectNode baseLocation
                    && raw.path("location") instanceof ObjectNode rawLocation) {
                row.set("location", baseLocation.deepCopy().setAll(rawLocation));
            }
            rows.add(row);
        }
        return rows;
    }
}
