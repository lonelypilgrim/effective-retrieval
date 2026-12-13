package io.effective.retrieval.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.InputStream;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class AsyncIndexingSchemaContractTest {
    private static final ObjectMapper JSON = new ObjectMapper();

    @Test
    void manageProjectIndexSchemaExposesAsyncInputAndOutputFields() throws Exception {
        // Feature 176: index_project + index_status merged into manage_project_index (action-routed).
        JsonNode schema = schema("mcp/tools/manage_project_index.schema.json");

        JsonNode inputProperties = schema.path("inputSchema").path("properties");
        assertThat(inputProperties.path("action").path("enum")).extracting(JsonNode::textValue)
                .containsExactly("inspect", "reindex", "bind", "diagnose", "receipts"); // 533: + receipts
        assertThat(inputProperties.path("projectRoot").path("type").textValue()).isEqualTo("string");
        assertThat(inputProperties.path("force").path("type").textValue()).isEqualTo("boolean");
        assertThat(inputProperties.path("verbose").path("type").textValue()).isEqualTo("boolean");

        // Feature 518: action=diagnose is branch 1; the job/status reply this test means is branch 0.
        JsonNode output = schema.path("outputSchema").path("oneOf").get(0);
        // Feature 399: this asserted MEMBERSHIP OF `required` as a proxy for "the schema exposes
        // these output fields". Four of them (startedAt, completedAt, queuePosition, requestedAt)
        // are `["string","null"]` / `["integer","null"]`, and Rule 1 removes null unconditionally —
        // so they were `required` and routinely absent from the served page. They are still
        // DECLARED, which is what this test means; the assertion moved to `properties` and now says
        // it directly.
        assertThat(output.path("properties").fieldNames()).toIterable()
                .contains("state", "projectRoot", "jobId", "freshness", "startedAt", "completedAt",
                        "queuePosition", "timeInStateSeconds", "diagnosticCount");
        // Feature 345 (final review round 4): `state` is NOT the async job vocabulary alone. McpServerMain
        // renders `status.state() == null ? status.freshness() : status.state()`, so on the embedded/sync
        // wiring — which has no job at all — the field carries the served freshness aggregate verbatim.
        // This pin asserted the eight job states exactly and was therefore a green declaration of a
        // contract the tool had never honoured: `FRESH` has been emitted here since the field was added,
        // and 345 added `INVALID`. The enum is now the union, and the pin says so.
        assertThat(output.path("properties").path("state").path("enum")).extracting(JsonNode::textValue)
                .containsExactly("ACCEPTED", "RUNNING", "SUCCEEDED", "REUSED", "FAILED", "STALE_LOCK",
                        "NOT_INDEXED", "INCOMPATIBLE",
                        "FRESH", "STALE", "CURRENT", "PARTIAL", "INVALID");
        assertThat(output.path("properties").path("jobId").path("pattern").textValue())
                .isEqualTo("^index-job-[0-9a-fA-F-]{36}$");
    }

    @Test
    void manageProjectIndexSchemaRequiresActionAndExposesProjectRoot() throws Exception {
        JsonNode schema = schema("mcp/tools/manage_project_index.schema.json");

        JsonNode inputProperties = schema.path("inputSchema").path("properties");
        assertThat(inputProperties.path("projectRoot").path("type").textValue()).isEqualTo("string");
        // Feature 176: action is the one required input (it never defaults to a destructive op).
        assertThat(schema.path("inputSchema").path("required")).extracting(JsonNode::textValue)
                .containsExactly("action");
        assertThat(schema.path("outputSchema").path("oneOf").get(0).path("properties").path("queuePosition")
                .path("type")).extracting(JsonNode::textValue).containsExactly("integer", "null");
    }

    private JsonNode schema(String resource) throws Exception {
        try (InputStream input = getClass().getClassLoader().getResourceAsStream(resource)) {
            assertThat(input).as(resource).isNotNull();
            return JSON.readTree(input);
        }
    }
}
