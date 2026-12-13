package io.effective.retrieval.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.effective.retrieval.core.api.model.SearchDiagnosticCodes;
import io.effective.retrieval.mcp.golden.SchemaValidator;
import io.effective.retrieval.mcp.schema.ServedSchemas;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 508 (FR-001, FR-007, T014): what the SERVED {@code search_artifacts} schema says about
 * {@code bm25Tail}, and that every control-on panel response conforms to the served {@code outputSchema}.
 *
 * <p>Both halves read the served descriptors ({@code get_tool_docs} and {@link ServedSchemas}), never the
 * resource file, so a property the gateway did not serve fails here.
 */
class SearchArtifactsBm25TailSchemaTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    @TempDir
    Path projectRoot;

    private static JsonNode servedInput() {
        return JSON.valueToTree(io.effective.retrieval.mcp.tools.ToolDocsService.docs("search_artifacts", "params"));
    }

    @Test
    void bm25TailIsAServedBooleanThatDefaultsToFalse() {
        JsonNode property = servedInput().path("properties").path("bm25Tail");

        assertThat(property.isMissingNode()).isFalse();
        assertThat(property.path("type").asText()).isEqualTo("boolean");
        assertThat(property.path("default").isBoolean()).isTrue();
        assertThat(property.path("default").asBoolean()).isFalse();
    }

    @Test
    void theDescriptionNamesEveryCodeAndReasonByTheirConstants() {
        String description = servedInput().path("properties").path("bm25Tail").path("description").asText();

        assertThat(description).contains(SearchDiagnosticCodes.BM25_TAIL_APPLIED,
                SearchDiagnosticCodes.BM25_TAIL_NOT_APPLIED);
        assertThat(description).contains(SearchDiagnosticCodes.BM25_TAIL_NOT_APPLIED_REASONS);
        // The reasons are stated in ladder order, as the code checks them.
        List<Integer> at = SearchDiagnosticCodes.BM25_TAIL_NOT_APPLIED_REASONS.stream()
                .map(description::indexOf).toList();
        assertThat(at).isSorted();
    }

    @Test
    void everyControlOnPanelResponseConformsToTheServedOutputSchema() throws Exception {
        MaddSeamTestSupport seam = Bm25TailFixture.seam(projectRoot);
        JsonNode schema = ServedSchemas.served().outputSchema("search_artifacts");
        int applied = 0;
        int notApplied = 0;
        for (Map.Entry<String, Map<String, Object>> e : Bm25TailFixture.panel().entrySet()) {
            Map<String, Object> request = new LinkedHashMap<>(e.getValue());
            request.put("bm25Tail", true);
            JsonNode wire = JSON.readTree(seam.callText("search_artifacts", request));
            String codes = wire.path("diagnostics").toString();
            applied += codes.contains(SearchDiagnosticCodes.BM25_TAIL_APPLIED) ? 1 : 0;
            notApplied += codes.contains(SearchDiagnosticCodes.BM25_TAIL_NOT_APPLIED) ? 1 : 0;

            assertThat(violations(schema, wire)).as(e.getKey()).isEmpty();
        }
        // Precondition: the panel reaches both outcomes, so the conformance above covers both hint shapes.
        assertThat(applied).isPositive();
        assertThat(notApplied).isPositive();
    }

    @Test
    void NEGATIVE_CONTROL_theValidatorRejectsAMistypedHintReason() throws Exception {
        MaddSeamTestSupport seam = Bm25TailFixture.seam(projectRoot);
        Map<String, Object> request = new LinkedHashMap<>(Bm25TailFixture.panel().get("short-circuit"));
        request.put("bm25Tail", true);
        JsonNode wire = JSON.readTree(seam.callText("search_artifacts", request));
        // `data[].rank` is untyped in the served schema; a hint's `reason` is a required string.
        ObjectNode tailHint = null;
        for (JsonNode hint : wire.path("refinementHints")) {
            if (SearchDiagnosticCodes.BM25_TAIL_APPLIED.equals(hint.path("reason").asText())) {
                tailHint = (ObjectNode) hint;
            }
        }
        assertThat(tailHint).as("precondition: the short-circuit case carries the applied hint").isNotNull();
        tailHint.put("reason", 7);

        assertThat(violations(ServedSchemas.served().outputSchema("search_artifacts"), wire)).isNotEmpty();
    }

    private static List<String> violations(JsonNode schema, JsonNode wire) {
        return SchemaValidator.validate(schema, OutputClosureReplyTest.restore(wire)).stream()
                .map(SchemaValidator.Violation::toString).toList();
    }
}
