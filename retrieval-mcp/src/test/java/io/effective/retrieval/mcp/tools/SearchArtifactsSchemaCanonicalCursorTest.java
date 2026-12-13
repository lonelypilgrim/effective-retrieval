package io.effective.retrieval.mcp.tools;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

/**
 * Feature 131 (FR-008/SC-004): the shipped {@code search_artifacts} MCP schema documents
 * {@code pageInfo.cursor} as THE canonical continuation cursor — both on the {@code cursor} input
 * (what to pass back) and the {@code pageInfo.cursor} output (where to read it). Asserts on the real
 * classpath resource so the agent-visible description cannot silently drift.
 */
class SearchArtifactsSchemaCanonicalCursorTest {

    private static final String RESOURCE = "/mcp/tools/search_artifacts.schema.json";

    private static JsonNode loadSchema() throws Exception {
        try (InputStream in = SearchArtifactsSchemaCanonicalCursorTest.class.getResourceAsStream(RESOURCE)) {
            assertThat(in).as("schema resource present on the classpath").isNotNull();
            return new ObjectMapper().readTree(new String(in.readAllBytes(), StandardCharsets.UTF_8));
        }
    }

    @Test
    void cursorInputDescribesPageInfoCursorAsCanonical() throws Exception {
        JsonNode cursorInput = loadSchema()
                .path("inputSchema").path("properties").path("cursor").path("description");

        assertThat(cursorInput.isTextual()).as("the cursor input carries a description").isTrue();
        String text = cursorInput.asText();
        assertThat(text).contains("pageInfo.cursor");
        assertThat(text).containsIgnoringCase("canonical");
        // The replay-survives-page-window contract is documented so agents know a different budget is safe.
        assertThat(text).contains("maxResponseSize");
    }

    @Test
    void pageInfoCursorOutputNamesItCanonical() throws Exception {
        // 187: the direct payload schema is now outputSchema.oneOf[0] (oneOf[1] = deferred envelope).
        JsonNode pageInfoCursor = loadSchema()
                .path("outputSchema").path("oneOf").path(0).path("properties").path("pageInfo")
                .path("properties").path("cursor").path("description");

        assertThat(pageInfoCursor.isTextual()).isTrue();
        assertThat(pageInfoCursor.asText())
                .contains("canonical")
                .contains("next page");
    }
}
