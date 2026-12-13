package io.effective.retrieval.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.core.api.model.QueryGuardBounds;
import org.junit.jupiter.api.Test;

/**
 * Feature 384 (T018, FR-007/FR-014): what the SERVED {@code search_artifacts} schema says about
 * {@code queryMode} and {@code queryReduction}.
 *
 * <p>Asserted against the served descriptor, never against a hand-written map — the failure mode
 * ROADMAP {@code #270} records for the six booleans that already carry defaults, where the parity
 * check pinned a copy of the value instead of the value.
 */
class SearchArtifactsQueryModeSchemaTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    /**
     * Read through {@code get_tool_docs}, which is the SERVED surface an agent actually sees — not
     * the resource file on disk. A test that parsed the file would pass while the gateway served
     * something else, which is the whole class of defect this feature already hit once with the
     * central allow-map.
     */
    private static JsonNode servedInput() {
        return JSON.valueToTree(io.effective.retrieval.mcp.tools.ToolDocsService
                .docs("search_artifacts", "params"));
    }

    private static JsonNode servedOutput() {
        return JSON.valueToTree(io.effective.retrieval.mcp.tools.ToolDocsService
                .docs("search_artifacts", "output"));
    }

    @Test
    void queryModeIsDeclaredWithTheShippedDefault() throws Exception {
        JsonNode property = servedInput().path("properties").path("queryMode");
        assertThat(property.isMissingNode()).isFalse();
        assertThat(property.path("type").asText()).isEqualTo("string");
        assertThat(property.path("default").asText()).isEqualTo(QueryGuardBounds.MODE_AUTO);
    }

    @Test
    void queryModeIsDeliberatelyNotAnEnum() {
        // FR-007 requires an unrecognised value to RESOLVE to the default, not to be refused. A
        // schema-faithful MCP client would reject `nonsense` against an enum while the CLI accepts
        // it — a Principle V divergence introduced by the schema alone. tieBreak and appendixWindow
        // are open strings for exactly this reason.
        try {
            assertThat(servedInput().path("properties").path("queryMode").has("enum"))
                    .as("an enum here contradicts the documented unknown-value fallback")
                    .isFalse();
        } catch (Exception ex) {
            throw new AssertionError(ex);
        }
    }

    @Test
    void theDescriptionStatesTheRealThresholdAndDoesNotDriftFromTheConstant() throws Exception {
        // The one number a caller uses to predict the guard. QueryGuardBounds exists to stop two
        // copies of a value drifting; a schema that hard-codes it is a second copy, so the drift is
        // caught here rather than discovered by a caller whose query was rewritten unexpectedly.
        String description = servedInput().path("properties").path("queryMode").path("description").asText();
        assertThat(description).contains(String.valueOf(QueryGuardBounds.THRESHOLD));
        assertThat(description).contains(QueryGuardBounds.MODE_VERBATIM);
    }

    @Test
    void queryReductionIsDeclaredOnTheOutputSchemaAndIsNeverRequired() throws Exception {
        JsonNode branch = servedOutput().path("oneOf").get(0);
        JsonNode reduction = branch.path("properties").path("queryReduction");
        assertThat(reduction.isMissingNode())
                .as("the envelope field is a public contract and must be discoverable")
                .isFalse();
        assertThat(reduction.path("properties").fieldNames()).toIterable()
                .containsExactly("mode", "reason", "executedQuery", "originalLength",
                        "extractedTermCount");
        assertThat(branch.path("required").toString())
                .as("absent-when-silent, exactly like queryGrounding")
                .doesNotContain("queryReduction");
    }
}
