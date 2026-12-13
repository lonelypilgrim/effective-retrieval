package contract;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class ContractMcpSchemaResourceTest {
    private static final ObjectMapper JSON = new ObjectMapper();

    @Test
    void schemaResourcesExactlyMatchRegisteredDescriptors() {
        Set<String> registered = new TreeSet<>();
        ContractSnapshotSupport.registeredMcpToolDescriptors().forEach(
                descriptor -> registered.add(descriptor.name() + ".schema.json"));

        assertThat(ContractSnapshotSupport.schemaResourceNames()).containsExactlyElementsOf(registered);
    }

    @Test
    void schemaResourceNamesMatchEmbeddedToolNames() {
        for (String schema : ContractSnapshotSupport.schemaResourceNames()) {
            String expectedName = schema.substring(0, schema.indexOf(".schema.json"));
            assertThat(ContractSnapshotSupport.readSchema(schema))
                    .as(schema)
                    .contains("\"" + expectedName + "\"");
        }
    }

    @Test
    void noToolInputSchemaHasTopLevelCombinator() throws Exception {
        // The Anthropic API requires each tool's "parameters" (inputSchema) to be a plain object
        // schema: type must be "object" and there must be NO top-level anyOf/oneOf/allOf/enum/not.
        // (Alias/at-least-one requirements are enforced at runtime, e.g. McpServerMain.requiredString.)
        for (String schemaName : ContractSnapshotSupport.schemaResourceNames()) {
            JsonNode input = JSON.readTree(ContractSnapshotSupport.readSchema(schemaName)).path("inputSchema");
            assertThat(input.path("type").asText()).as(schemaName + " inputSchema.type").isEqualTo("object");
            for (String combinator : java.util.List.of("anyOf", "oneOf", "allOf", "enum", "not")) {
                assertThat(input.has(combinator))
                        .as(schemaName + " inputSchema must not have top-level " + combinator)
                        .isFalse();
            }
        }
    }

    @Test
    void manageProjectIndexSchemaIsFlatActionRoutedAndBounded() throws Exception {
        // Feature 176: index_project + index_status + switch_project + diagnostics merged into the
        // action-routed manage_project_index. Flat optional props, NO snake aliases, NO top-level
        // combinators (the Anthropic API rejects anyOf/oneOf/allOf/enum/not on a tool inputSchema).
        JsonNode schema = JSON.readTree(ContractSnapshotSupport.readSchema("manage_project_index.schema.json"));

        JsonNode inputSchema = schema.path("inputSchema");
        assertThat(inputSchema.path("type").asText()).isEqualTo("object");
        for (String combinator : java.util.List.of("anyOf", "oneOf", "allOf", "not")) {
            assertThat(inputSchema.has(combinator))
                    .as("manage_project_index inputSchema must not have top-level " + combinator).isFalse();
        }
        // action is the required enum; projectRoot is bounded; snake project_root is gone.
        assertThat(inputSchema.path("required")).extracting(JsonNode::asText).containsExactly("action");
        assertThat(inputSchema.path("properties").path("action").path("enum"))
                .extracting(JsonNode::asText) // Feature 533: + receipts (contracts/receipts.md).
                .containsExactly("inspect", "reindex", "bind", "diagnose", "receipts");
        assertThat(inputSchema.path("properties").path("projectRoot").path("maxLength").intValue())
                .isEqualTo(4096);
        assertThat(inputSchema.path("properties").has("project_root")).isFalse();
        // The output reuses the concise index_status status shape (diagnosticCount required). Feature 518: that
        // shape is branch 0; branch 1 is the diagnose reply ({recoveryHintTypes}).
        JsonNode status = schema.path("outputSchema").path("oneOf").path(0);
        java.util.List<String> required = new java.util.ArrayList<>();
        status.path("required").forEach(n -> required.add(n.asText()));
        assertThat(required).contains("diagnosticCount").doesNotContain("diagnostics", "validationSummary");
        assertThat(status.path("properties").has("validationSummary")).isTrue();
        assertThat(status.path("properties").has("diagnostics")).isTrue();
    }

    @Test
    void newlyWiredMcpOnlySchemasDeclareConcreteBoundedOutputs() throws Exception {
        // Feature 176: the three plugin-metadata tools merged into get_plugin_info (flat optional props).
        JsonNode pluginInfo = JSON.readTree(ContractSnapshotSupport.readSchema("get_plugin_info.schema.json"));
        assertThat(pluginInfo.path("inputSchema").path("properties").path("pluginId").path("type").asText())
                .isEqualTo("string");
        assertThat(pluginInfo.path("inputSchema").path("properties").path("includeTools").path("type").asText())
                .isEqualTo("boolean");

        assertRequiredFields("quality_report.schema.json", "projectRoot", "baseRef", "productionJavaLoc",
                "executableTestLoc", "testToProductionRatio", "minimumRatio", "passed", "testLocGap");
    }

    private static void assertRequiredFields(String schemaName, String... fields) throws Exception {
        JsonNode schema = JSON.readTree(ContractSnapshotSupport.readSchema(schemaName));
        assertThat(java.util.stream.StreamSupport.stream(
                        schema.path("outputSchema").path("required").spliterator(), false)
                .map(JsonNode::asText)
                .toList())
                .containsExactly(fields);
    }
}
