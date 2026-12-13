package io.effective.retrieval.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 176 (US2/US1): routing + invalid_parameters contract for the consolidated tools. Each invalid
 * combination returns the structured {@code invalid_parameters} envelope (error/message/tool) naming the
 * offending parameter(s); each routing branch reaches its legacy workflow. The merged tools route via
 * flat optional props (no anyOf/oneOf), so these guards exercise the Java-side router directly.
 */
class ConsolidatedToolRoutingTest {

    // ---- get_cluster_info ----

    @Test
    void getClusterInfoRejectsBothClusterIdAndArtifactId() throws Exception {
        JsonNode r = call("get_cluster_info", "{\"clusterId\":\"c1\",\"artifactId\":\"a1\"}");
        assertInvalidParameters(r, "get_cluster_info", "clusterId");
    }

    @Test
    void getClusterInfoNoArgsRoutesToListAndDoesNotError() throws Exception {
        JsonNode r = call("get_cluster_info", "{}");
        // List behavior: a cluster packet envelope (NOT the invalid_parameters error).
        assertThat(r.path("error").textValue()).isNotEqualTo("invalid_parameters");
    }

    // ---- get_plugin_info ----

    @Test
    void getPluginInfoRejectsSectionIdAndIncludeToolsTogether() throws Exception {
        JsonNode r = call("get_plugin_info", "{\"pluginId\":\"java-source\",\"sectionId\":\"overview\",\"includeTools\":true}");
        assertInvalidParameters(r, "get_plugin_info", "mutually exclusive");
    }

    @Test
    void getPluginInfoRejectsIncludeToolsWithoutPluginId() throws Exception {
        JsonNode r = call("get_plugin_info", "{\"includeTools\":true}");
        assertInvalidParameters(r, "get_plugin_info", "includeTools");
    }

    // ---- manage_project_index ----

    @Test
    void manageProjectIndexRejectsMissingAction() throws Exception {
        JsonNode r = call("manage_project_index", "{}");
        assertInvalidParameters(r, "manage_project_index", "action");
    }

    @Test
    void manageProjectIndexRejectsUnknownAction() throws Exception {
        JsonNode r = call("manage_project_index", "{\"action\":\"obliterate\"}");
        assertInvalidParameters(r, "manage_project_index", "obliterate");
    }

    @Test
    void manageProjectIndexRejectsForceWithNonReindexAction() throws Exception {
        JsonNode r = call("manage_project_index", "{\"action\":\"inspect\",\"force\":true}");
        assertInvalidParameters(r, "manage_project_index", "force");
    }

    @Test
    void manageProjectIndexRejectsVerboseWithNonInspectAction() throws Exception {
        JsonNode r = call("manage_project_index", "{\"action\":\"diagnose\",\"verbose\":true}");
        assertInvalidParameters(r, "manage_project_index", "verbose");
    }

    @Test
    void manageProjectIndexDiagnoseReturnsRecoveryHints() throws Exception {
        JsonNode r = call("manage_project_index", "{\"action\":\"diagnose\"}");
        assertThat(r.path("recoveryHintTypes").isArray()).isTrue();
        assertThat(r.path("recoveryHintTypes")).extracting(JsonNode::textValue)
                .contains("narrow_query", "refresh_index");
    }

    // ---- manage_snapshot ----

    @Test
    void manageSnapshotRejectsMissingAction() throws Exception {
        JsonNode r = call("manage_snapshot", "{\"snapshotPath\":\"/tmp/x\"}");
        assertInvalidParameters(r, "manage_snapshot", "action");
    }

    @Test
    void manageSnapshotRejectsMissingSnapshotPath() throws Exception {
        JsonNode r = call("manage_snapshot", "{\"action\":\"export\"}");
        assertInvalidParameters(r, "manage_snapshot", "snapshotPath");
    }

    // ---- trace_boundary_flow ----

    @Test
    void traceBoundaryFlowRejectsBothEntrypointAndTable() throws Exception {
        JsonNode r = call("trace_boundary_flow", "{\"entrypoint\":\"/orders\",\"tableName\":\"orders\"}");
        assertInvalidParameters(r, "trace_boundary_flow", "mutually exclusive");
    }

    @Test
    void traceBoundaryFlowRejectsNeitherEntrypointNorTable() throws Exception {
        JsonNode r = call("trace_boundary_flow", "{}");
        assertInvalidParameters(r, "trace_boundary_flow", "exactly one");
    }

    // ---- unknown/legacy snake key rejection (C2/FR-014) ----

    @Test
    void traverseRejectsRemovedSnakeAlias() throws Exception {
        JsonNode r = call("traverse", "{\"from_artifact_id\":\"a:one\"}");
        assertInvalidParameters(r, "traverse", "from_artifact_id");
    }

    // ---- helpers ----

    private static void assertInvalidParameters(JsonNode payload, String tool, String messageSubstring) {
        assertThat(payload.path("error").textValue())
                .as("expected invalid_parameters for " + tool + ", got " + payload)
                .isEqualTo("invalid_parameters");
        assertThat(payload.path("tool").textValue()).isEqualTo(tool);
        assertThat(payload.path("message").textValue()).contains(messageSubstring);
    }

    private static JsonNode call(String tool, String argumentsJson) throws Exception {
        JsonNode response = McpEntrypointFixture.responses(McpEntrypointFixture.invoke(
                McpServerMain.gatewayForTier(true), // Feature 177: routing tests exercise Advanced tools too.
                McpEntrypointFixture.frame(
                        "{\"jsonrpc\":\"2.0\",\"id\":\"t\",\"method\":\"tools/call\",\"params\":{\"name\":\""
                                + tool + "\",\"arguments\":" + argumentsJson + "}}")).stdout()).get(0);
        return McpEntrypointFixture.toolCallContent(response);
    }
}
