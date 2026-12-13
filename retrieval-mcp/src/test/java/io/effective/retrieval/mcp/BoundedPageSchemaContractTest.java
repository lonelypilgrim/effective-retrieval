package io.effective.retrieval.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import io.effective.retrieval.mcp.tools.SearchArtifactsTool;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Feature 387 (FR-011, SC-006) — a page-shaped bounded page validates against the tool's OWN direct
 * output-schema branch, and both schemas declare the two additive keys without touching
 * {@code required}. No JSON-Schema validator exists in the reactor, so the check is the same
 * hand-rolled one {@code SearchArtifactsQueryGroundingContractTest} uses: every required name is
 * present on the SERVED text with its declared JSON type.
 */
class BoundedPageSchemaContractTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final List<String> REASONS =
            List.of("response_too_large", "first_item_too_large", "envelope_too_large");

    private static JsonNode schema(String tool) throws IOException {
        try (InputStream in = BoundedPageSchemaContractTest.class.getClassLoader()
                .getResourceAsStream("mcp/tools/" + tool + ".schema.json")) {
            assertThat(in).as("schema resource for " + tool).isNotNull();
            return JSON.readTree(in);
        }
    }

    private static JsonNode directBranch(String tool) throws IOException {
        JsonNode out = schema(tool).path("outputSchema");
        return out.has("oneOf") ? out.path("oneOf").get(0) : out;
    }

    private static JsonNode serve(String tool, Map<String, Object> page, int bound) throws IOException {
        Object enforced = new McpResponseTruncator().enforce(MaddSeamTestSupport.descriptor(tool, bound), page);
        // The wire form: the same ResponseJson choke point wrapToolCallResult uses (Rule 3 hoist, Rule 1 strip).
        return JSON.readTree(ResponseJson.toJson(enforced));
    }

    private static void assertRequiredKeysPresentWithDeclaredTypes(String tool, JsonNode branch, JsonNode served,
                                                                     Map<String, Object> input) {
        List<String> checked = new ArrayList<>();
        List<String> required = new ArrayList<>();
        branch.path("required").forEach(n -> required.add(n.asText()));
        for (String name : required) {
            Object inputValue = input.get(name);
            boolean emptyOnInput = inputValue == null
                    || (inputValue instanceof java.util.Collection<?> c && c.isEmpty())
                    || (inputValue instanceof Map<?, ?> m && m.isEmpty());
            // The page under test carries EVERY required key non-empty, so no key is ever skipped —
            // a skip here would be a fixture defect, and the exact-count assertion below catches it.
            assertThat(emptyOnInput).as("%s fixture carries required key `%s` non-empty", tool, name).isFalse();
            assertThat(served.has(name)).as("%s bounded page carries required key `%s`", tool, name).isTrue();
            JsonNode declared = branch.path("properties").path(name).path("type");
            String type = declared.isArray() ? declared.get(0).asText() : declared.asText();
            JsonNode value = served.path(name);
            switch (type) {
                case "array" -> assertThat(value.isArray()).as("%s.%s is an array", tool, name).isTrue();
                case "object" -> assertThat(value.isObject()).as("%s.%s is an object", tool, name).isTrue();
                case "boolean" -> assertThat(value.isBoolean()).as("%s.%s is a boolean", tool, name).isTrue();
                case "string" -> assertThat(value.isTextual()).as("%s.%s is a string", tool, name).isTrue();
                case "integer" -> assertThat(value.isIntegralNumber()).as("%s.%s is an integer", tool, name).isTrue();
                default -> { }
            }
            checked.add(name);
        }
        assertThat(checked).as("every required key was checked, none skipped").isEqualTo(required);
    }

    /** A page carrying every direct-branch required key NON-EMPTY (the fixture omits followupHandles by default). */
    private static Map<String, Object> pageWithEveryRequiredKey(Map<String, Object> page) {
        page.put("followupHandles", List.of("java.class:com.example.Row5", "java.class:com.example.Row1"));
        return page;
    }

    @Test
    @DisplayName("a bounded search_artifacts page carries every direct-branch required key with its declared type")
    void boundedSearchPageCarriesEveryDirectBranchRequiredKey() throws IOException {
        Map<String, Object> page = pageWithEveryRequiredKey(RowCarryingPages.search(100, 800));
        JsonNode served = serve("search_artifacts", page, new SearchArtifactsTool().descriptor().maxResponseSize());
        assertThat(served.path("truncated").asBoolean()).isTrue();
        assertThat(served.path("data").size()).isBetween(1, 99);
        assertRequiredKeysPresentWithDeclaredTypes("search_artifacts", directBranch("search_artifacts"), served, page);
        assertThat(REASONS).contains(served.path("truncation").path("reason").asText());
    }

    @Test
    @DisplayName("a bounded structural_search page carries every outputSchema required key with its declared type")
    void boundedStructuralPageCarriesEveryRequiredKey() throws IOException {
        Map<String, Object> page = RowCarryingPages.structural(100, 800); // structural requires no followupHandles
        JsonNode served = serve("structural_search", page, 16_384);
        assertThat(served.path("truncated").asBoolean()).isTrue();
        assertThat(served.path("data").size()).isBetween(1, 99);
        assertRequiredKeysPresentWithDeclaredTypes("structural_search", directBranch("structural_search"), served, page);
    }

    @Test
    @DisplayName("a bounded traverse page carries every direct-branch required key with its declared type")
    void boundedTraversePageCarriesEveryRequiredKey() throws IOException {
        Map<String, Object> page = RowCarryingPages.traverse(60, 1_200);
        page.put("followupHandles", List.of("java.class:com.example.A1"));
        JsonNode served = serve("traverse", page, 16_384);
        assertThat(served.path("responseSizeBytes").asInt())
                .as("reconciled to the served size, not the untruncated payload's")
                .isEqualTo(served.path("truncation").path("returnedSize").asInt());
        assertThat(served.path("truncated").asBoolean()).isTrue();
        assertThat(served.path("data").size()).isBetween(1, 59);
        assertRequiredKeysPresentWithDeclaredTypes("traverse", directBranch("traverse"), served, page);
        JsonNode truncation = directBranch("traverse").path("properties").path("truncation");
        assertThat(truncation.isObject()).as("traverse declares truncation").isTrue();
        assertThat(directBranch("traverse").path("properties").path("followUpHints").path("type").asText()).isEqualTo("array");
    }

    @Test
    @DisplayName("both schemas declare truncation + followUpHints as optional, with the three reasons, and required is unchanged")
    void schemaDeclaresTruncationAndFollowUpHintsAndNothingRequired() throws IOException {
        for (String tool : List.of("search_artifacts", "structural_search")) {
            JsonNode branch = directBranch(tool);
            JsonNode truncation = branch.path("properties").path("truncation");
            assertThat(truncation.isObject()).as("%s declares truncation", tool).isTrue();
            List<String> reasons = new ArrayList<>();
            truncation.path("properties").path("reason").path("enum").forEach(n -> reasons.add(n.asText()));
            assertThat(reasons).as("%s truncation.reason enum", tool).containsExactlyElementsOf(REASONS);
            assertThat(truncation.path("properties").has("droppedResults")).isTrue();
            assertThat(branch.path("properties").path("followUpHints").path("type").asText()).isEqualTo("array");
            List<String> required = new ArrayList<>();
            branch.path("required").forEach(n -> required.add(n.asText()));
            assertThat(required).doesNotContain("truncation", "followUpHints");
        }
        List<String> searchRequired = new ArrayList<>();
        directBranch("search_artifacts").path("required").forEach(n -> searchRequired.add(n.asText()));
        // Feature 398 (FR-006): data/followupHandles/responseConfidence are Rule-1-droppable and
        // were absent on ordinary served pages while listed here as required.
        assertThat(searchRequired).containsExactly("generationId", "summary",
                "truncated", "refinementHints", "pageInfo");
        List<String> structuralRequired = new ArrayList<>();
        directBranch("structural_search").path("required").forEach(n -> structuralRequired.add(n.asText()));
        assertThat(structuralRequired).containsExactly("generationId", "summary", "truncated",
                "pageInfo");
        assertThat(directBranch("search_artifacts").path("properties").path("diagnostics").path("description").asText())
                .contains("retrieval.response_truncated");
    }

    @Test
    @DisplayName("envelope_too_large is documented as the degenerate case on both schemas")
    void envelopeTooLargeIsDocumentedAsTheDegenerateCase() throws IOException {
        for (String tool : List.of("search_artifacts", "structural_search")) {
            JsonNode truncation = directBranch(tool).path("properties").path("truncation");
            List<String> reasons = new ArrayList<>();
            truncation.path("properties").path("reason").path("enum").forEach(n -> reasons.add(n.asText()));
            assertThat(reasons).contains("envelope_too_large");
            assertThat(truncation.path("description").asText())
                    .contains("envelope_too_large")
                    .contains("{truncated, generationId, truncation, diagnostics, followUpHints}");
        }
    }
}
