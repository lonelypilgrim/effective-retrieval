package io.effective.retrieval.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.core.api.model.PluginToolDescriptor;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.mcp.tools.StructuralSearchTool;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 272 (T041, US3, RC-003, FR-025b) — the {@code structural_search} MCP tool contract. Asserts the
 * advanced-tier descriptor (a positive {@code maxResponseSize}, SUPPORTED CLI status), the PUBLISHED
 * request/response JSON schema resource (it declares the predicate tree + the bound controls and the
 * matchedAttributes response shape), the self-validating nested-param reject (unknown top-level key ->
 * stable {@code structural_search.unknown_parameter}; malformed predicate -> {@code structural_search.invalid_match}),
 * the success envelope's EXACT field set over a real indexed corpus, and that a validator rejection is
 * surfaced through the same envelope (NOT a silent empty success).
 */
class StructuralSearchToolContractTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    // ===== descriptor =====

    @Test
    void descriptorIsAdvancedTierWithPositiveMaxResponseSizeAndSupportedCli() {
        PluginToolDescriptor descriptor = new StructuralSearchTool().descriptor();
        assertThat(descriptor.name()).isEqualTo("structural_search");
        assertThat(descriptor.maxResponseSize()).isGreaterThan(0).isEqualTo(65_536);
        assertThat(descriptor.cliEquivalentStatus()).isEqualTo("SUPPORTED");
        assertThat(descriptor.inputSchemaRef()).isEqualTo("mcp/tools/structural_search.schema.json");
        assertThat(descriptor.outputSchemaRef()).isEqualTo("mcp/tools/structural_search.schema.json");

        var advanced = McpServerMain.gatewayForTier(true).descriptors().stream()
                .map(PluginToolDescriptor::name).toList();
        assertThat(advanced).contains("structural_search");
        var core = McpServerMain.defaultGateway().descriptors().stream()
                .map(PluginToolDescriptor::name).toList();
        assertThat(core).doesNotContain("structural_search");
    }

    // ===== published schema (FR-025b) =====

    @Test
    void publishedSchemaDeclaresThePredicateTreeBoundControlsAndResponseEnvelope() throws IOException {
        JsonNode schema = loadPublishedSchema();
        JsonNode input = schema.path("inputSchema");
        // The request requires `match`; rejects unknown top-level keys (additionalProperties:false).
        assertThat(toList(input.path("required"))).containsExactly("match");
        assertThat(input.path("additionalProperties").asBoolean()).isFalse();
        // The bound controls are declared with their schema bounds.
        assertThat(input.path("properties").path("maxResults").path("minimum").asInt()).isEqualTo(1);
        assertThat(input.path("properties").path("maxResponseSize").path("minimum").asInt()).isEqualTo(1024);
        // The predicate definition is the AND/OR/leaf oneOf.
        JsonNode oneOf = input.path("definitions").path("predicate").path("oneOf");
        assertThat(oneOf.isArray()).isTrue();
        assertThat(oneOf.size()).isEqualTo(3);
        // The normative bounds (depth 8 / nodes 64) ride the published contract.
        assertThat(schema.path("x-bounds").path("maxDepth").asInt()).isEqualTo(8);
        assertThat(schema.path("x-bounds").path("maxNodes").asInt()).isEqualTo(64);
        // The response declares the matchedAttributes disclosure + pageInfo.
        JsonNode rowProps = schema.path("outputSchema").path("properties").path("data")
                .path("items").path("properties");
        assertThat(rowProps.has("matchedAttributes")).isTrue();
        assertThat(rowProps.path("matchedAttributes").path("items").path("properties").has("anyMatch")).isTrue();
        assertThat(schema.path("outputSchema").path("properties").has("pageInfo")).isTrue();
    }

    @Test
    void publishedSchemaListsEveryStableRejectAndAdvisoryCode() throws IOException {
        JsonNode schema = loadPublishedSchema();
        List<String> errorCodes = toList(schema.path("x-error-codes"));
        assertThat(errorCodes).contains(
                "structural_search.unknown_parameter", "structural_search.invalid_match",
                "structural_search.unknown_attribute", "structural_search.attribute_kind_mismatch",
                "structural_search.contradictory_kind", "structural_search.glob_on_exact_attribute",
                "structural_search.unbounded_predicate", "structural_search.predicate_too_large",
                "structural_search.malformed_predicate");
        assertThat(toList(schema.path("x-advisory-codes")))
                .containsExactly("structural_search.leading_wildcard_scan");
    }

    // ===== self-validating nested params (the query_graph posture) =====

    @Test
    void unknownTopLevelKeyIsSelfRejectedWithStableCode(@TempDir Path root) throws IOException {
        Map<String, Object> payload = tool(root).handle(Map.of(
                "match", Map.of("kind", "java.class"), "__bogus__", 1));
        assertThat(payload.get("error")).isEqualTo("invalid_parameters");
        assertThat(payload.get("code")).isEqualTo("structural_search.unknown_parameter");
        assertThat(payload.get("tool")).isEqualTo("structural_search");
        assertThat(String.valueOf(payload.get("message"))).contains("__bogus__").contains("allowed:");
    }

    @Test
    void missingMatchBodyIsSelfRejectedWithInvalidMatch(@TempDir Path root) throws IOException {
        Map<String, Object> payload = tool(root).handle(Map.of("maxResults", 10));
        assertThat(payload.get("error")).isEqualTo("invalid_parameters");
        assertThat(payload.get("code")).isEqualTo("structural_search.invalid_match");
        assertThat(String.valueOf(payload.get("message"))).contains("match");
    }

    @Test
    void multiKeyLeafBodyIsSelfRejectedAsInvalidMatch(@TempDir Path root) throws IOException {
        // A leaf object with TWO key->glob entries is a malformed predicate shape (not a single leaf).
        Map<String, Object> payload = tool(root).handle(Map.of(
                "match", Map.of("kind", "java.class", "name", "*Service")));
        assertThat(payload.get("error")).isEqualTo("invalid_parameters");
        assertThat(payload.get("code")).isEqualTo("structural_search.invalid_match");
    }

    @Test
    void nonStringLeafValueIsSelfRejectedAsInvalidMatch(@TempDir Path root) throws IOException {
        Map<String, Object> payload = tool(root).handle(Map.of(
                "match", Map.of("AND", List.of(Map.of("kind", List.of("java.class"))))));
        assertThat(payload.get("error")).isEqualTo("invalid_parameters");
        assertThat(payload.get("code")).isEqualTo("structural_search.invalid_match");
    }

    // ===== success envelope EXACT field set =====

    @Test
    void successEnvelopeCarriesExactlyTheContractFields(@TempDir Path root) throws IOException {
        Map<String, Object> payload = tool(root).handle(Map.of(
                "match", Map.of("AND", List.of(
                        Map.of("kind", "java.class"), Map.of("name", "*Service")))));
        assertThat(payload).doesNotContainKey("error");
        assertThat(payload.keySet()).containsExactly(
                "generationId", "data", "summary", "truncated", "diagnostics",
                "responseConfidence", "refinementHints", "pageInfo");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> data = (List<Map<String, Object>>) payload.get("data");
        assertThat(data).isNotEmpty();
        Map<String, Object> row = data.get(0);
        assertThat(row).containsKeys("id", "kind", "rank", "score", "confidence",
                "evidenceAvailable", "matchedAttributes");
        assertThat(row.get("id")).isEqualTo("java.class:org.openmrs.api.PatientService");
        assertThat(row.get("confidence")).isEqualTo("EXACT");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> matched = (List<Map<String, Object>>) row.get("matchedAttributes");
        assertThat(matched).containsExactly(Map.of(
                "key", "name", "matchedValues", List.of("PatientService"), "anyMatch", false));
    }

    @Test
    void validatorRejectionIsSurfacedThroughTheEnvelopeNotASilentEmptySuccess(@TempDir Path root)
            throws IOException {
        // An attribute no plugin declared (no conjunctive kind context) -> the service rejects with
        // structural_search.unknown_attribute, surfaced in the response diagnostics (NOT a self-reject
        // envelope, NOT a silent empty success). The literal-bearing glob keeps the branch bounded (FR-009).
        Map<String, Object> payload = tool(root).handle(Map.of(
                "match", Map.of("noSuchAttribute", "hibernateValue")));
        assertThat(payload).doesNotContainKey("error"); // it is a structured envelope, not a parse-reject
        @SuppressWarnings("unchecked")
        List<String> diagnostics = (List<String>) payload.get("diagnostics");
        assertThat(diagnostics).contains("structural_search.unknown_attribute");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> data = (List<Map<String, Object>>) payload.get("data");
        assertThat(data).isEmpty();
        // The pageInfo total is an honest zero (rejected), not an error envelope.
        @SuppressWarnings("unchecked")
        Map<String, Object> pageInfo = (Map<String, Object>) payload.get("pageInfo");
        assertThat(pageInfo.get("total")).isEqualTo(0);
    }

    @Test
    void notIndexedFacadeReportsFreshnessOnAWellFormedQuery() {
        // A bare unbound service -> honest not-indexed (empty data + freshness diagnostic), never a reject.
        StructuralSearchTool tool = new StructuralSearchTool(new McpRetrievalFacade(new RetrievalService()));
        Map<String, Object> payload = tool.handle(Map.of("match", Map.of("kind", "java.class")));
        assertThat(payload).doesNotContainKey("error");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> data = (List<Map<String, Object>>) payload.get("data");
        assertThat(data).isEmpty();
        @SuppressWarnings("unchecked")
        List<String> diagnostics = (List<String>) payload.get("diagnostics");
        assertThat(diagnostics).contains("generation.not_indexed");
    }

    // ===== helpers =====

    private static StructuralSearchTool tool(Path root) throws IOException {
        writeFixture(root);
        RetrievalService service = RetrievalRuntimeFactory.localDefault().create(root);
        service.indexProject(root);
        return new StructuralSearchTool(new McpRetrievalFacade(service));
    }

    private static JsonNode loadPublishedSchema() throws IOException {
        try (InputStream in = StructuralSearchToolContractTest.class.getClassLoader()
                .getResourceAsStream("mcp/tools/structural_search.schema.json")) {
            assertThat(in).as("published schema resource must exist").isNotNull();
            return JSON.readTree(in.readAllBytes());
        }
    }

    private static List<String> toList(JsonNode array) {
        return array.isArray()
                ? java.util.stream.StreamSupport.stream(array.spliterator(), false).map(JsonNode::asText).toList()
                : List.of();
    }

    private static void writeFixture(Path root) throws IOException {
        write(root, "src/main/java/org/openmrs/api/PatientService.java",
                "package org.openmrs.api;\n"
                        + "public class PatientService {\n"
                        + "    public int countAll() { return 0; }\n"
                        + "}\n");
    }

    private static void write(Path root, String relative, String content) throws IOException {
        Path file = root.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content, StandardCharsets.UTF_8);
    }
}
