package io.effective.retrieval.mcp.tools;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

/**
 * Feature 446 (SCH-11, FR-001/FR-002/FR-006/FR-007): the served {@code search_artifacts} docs say HOW to
 * continue a search. {@code continuation.followupQuery} names only the query and a symbolic cursor
 * pointer, so running it literally after a filtered request trips the cursor fingerprint and restarts
 * at page one. The rule that works is to replay the ORIGINAL request with {@code cursor} set to
 * {@code pageInfo.cursor}, and the docs must say so.
 *
 * <p>Reads the SERVED docs through {@link ToolDocsService}, not the resource file, and asserts on rule
 * tokens rather than whole sentences: rewording survives, dropping the rule does not.
 */
class SearchContinuationReplayDocsTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String TOOL = "search_artifacts";

    private static JsonNode served(String section) {
        return JSON.valueToTree(ToolDocsService.docs(TOOL, section));
    }

    private static JsonNode followupQuery(JsonNode output) {
        return output.path("oneOf").path(0).path("properties").path("continuation")
                .path("properties").path("followupQuery");
    }

    @Test
    void cursorInputStatesTheReplayRule() {
        String text = served("params").path("properties").path("cursor").path("description").asText();

        assertThat(text).contains("pageInfo.cursor");
        assertThat(text).containsIgnoringCase("original request");
        assertThat(text).containsIgnoringCase("unchanged");
        assertThat(text).as("the replay rule names the follow-up as a reminder, not the request")
                .contains("followupQuery");
        // The 131/389 sentences this feature must keep: page-window survival and the reset list.
        assertThat(text).contains("maxResponseSize").contains("search.cursor_parameter_mismatch")
                .contains("search.stale_cursor");
        // Diff-gate fold (Opus): the reset list must not read as exhaustive ("only when ...") while the
        // fingerprint covers more controls than it names.
        assertThat(text).doesNotContain("only when");
    }

    @Test
    void followupQueryDescribesItselfAsAReminderThatOmitsControls() {
        JsonNode description = followupQuery(served("output")).path("description");

        assertThat(description.isTextual()).as("followupQuery carries a served description").isTrue();
        String text = description.asText();
        assertThat(text).contains("pageInfo.cursor");
        assertThat(text).containsIgnoringCase("original request");
        assertThat(text).containsIgnoringCase("unchanged");
        assertThat(text).as("it says what the string leaves out").containsIgnoringCase("omits")
                .contains("kindFilter");
        assertThat(text).as("it names the failure a literal replay meets")
                .contains("search.cursor_parameter_mismatch");
    }

    @Test
    void servedDocsAndClasspathSchemaAgree() throws Exception {
        JsonNode resource;
        try (InputStream in = getClass().getResourceAsStream("/mcp/tools/search_artifacts.schema.json")) {
            assertThat(in).isNotNull();
            resource = JSON.readTree(new String(in.readAllBytes(), StandardCharsets.UTF_8));
        }
        // Diff-gate fold (Opus): both sides present, so the equality below cannot pass on two absences.
        assertThat(followupQuery(resource.path("outputSchema")).path("description").isTextual()).isTrue();

        assertThat(served("params").path("properties").path("cursor").path("description"))
                .isEqualTo(resource.path("inputSchema").path("properties").path("cursor").path("description"));
        assertThat(followupQuery(served("output")).path("description"))
                .isEqualTo(followupQuery(resource.path("outputSchema")).path("description"));
    }

    @Test
    void followupQueryValueShapeIsUnchanged() {
        JsonNode type = followupQuery(served("output")).path("type");

        assertThat(type.isArray()).isTrue();
        assertThat(type).extracting(JsonNode::asText).containsExactly("string", "null");
    }

    @Test
    void theToolSentenceNamesTheReplay() {
        // tools/list strips property descriptions (feature 177), so this sentence is the one carrier
        // every client sees; it stays inside the 220-character description gate.
        assertThat(ToolDocsService.docs(TOOL, "manual").toString())
                .contains("repeat the call with pageInfo.cursor");
        assertThat(SearchArtifactsTool.MANUAL).contains("repeat the call with pageInfo.cursor");
        assertThat(SearchArtifactsTool.MANUAL.length()).isLessThanOrEqualTo(220);
    }
}
