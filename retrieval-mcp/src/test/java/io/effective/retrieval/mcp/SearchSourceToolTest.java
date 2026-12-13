package io.effective.retrieval.mcp;

import io.effective.retrieval.core.api.model.SourceDiagnosticCodes;
import io.effective.retrieval.mcp.tools.SearchSourceTool;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Feature 105 US5: the search_source MCP tool delegates to the shared SourceContentSearchService, declares a
 * bounded subordinate descriptor, and returns a bounded JSON payload + the stable source.empty_query code.
 */
class SearchSourceToolTest {
    @TempDir
    Path projectRoot;

    private final SearchSourceTool tool = new SearchSourceTool();

    @Test
    void descriptorNamesTheToolAndDeclaresSubordinateBoundedFallback() {
        assertThat(tool.name()).isEqualTo("search_source");
        var descriptor = tool.descriptor();
        assertThat(descriptor.name()).isEqualTo("search_source");
        // Feature 177: the slim served description keeps the "fallback" discriminator; the "subordinate to
        // search_artifacts" detail lives in the lossless MANUAL (recoverable via get_tool_docs).
        assertThat(descriptor.description().toLowerCase()).contains("fallback");
        assertThat(SearchSourceTool.MANUAL.toLowerCase()).contains("subordinate");
        assertThat(descriptor.maxResponseSize()).isGreaterThan(0);
        assertThat(descriptor.cliEquivalentStatus()).isEqualTo("SUPPORTED");
    }

    @Test
    void handleReturnsBoundedHitPayloadForALiteralMatch() throws IOException {
        write("src/main/webapp/banner.css", ".patient-banner { color: red; }");

        Map<String, Object> payload = tool.handle(Map.of(
                "query", "patient-banner", "projectRoot", projectRoot.toString()));

        assertThat(payload).containsKeys("hits", "total", "returned", "hasMore", "followupHandles", "diagnostics");
        assertThat(payload.get("total")).isEqualTo(1);
        assertThat(payload.get("hasMore")).isEqualTo(false);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> hits = (List<Map<String, Object>>) payload.get("hits");
        assertThat(hits).hasSize(1);
        assertThat(hits.get(0)).containsEntry("path", "src/main/webapp/banner.css").containsEntry("line", 1);
        assertThat(hits.get(0)).containsKeys("column", "snippet");
        assertThat(hits.get(0)).doesNotContainKeys("score", "confidence", "rank");
        assertThat(payload.get("followupHandles")).isEqualTo(List.of("src/main/webapp/banner.css:1"));
    }

    @Test
    void emptyQueryYieldsTheStableDiagnosticCode() throws IOException {
        write("src/a.txt", "anything");

        Map<String, Object> payload = tool.handle(Map.of("query", "  ", "projectRoot", projectRoot.toString()));

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> diagnostics = (List<Map<String, Object>>) payload.get("diagnostics");
        assertThat(diagnostics).hasSize(1);
        assertThat(diagnostics.get(0)).containsEntry("code", SourceDiagnosticCodes.EMPTY_QUERY)
                .containsEntry("producer", SourceDiagnosticCodes.PRODUCER);
    }

    @Test
    void missingProjectRootIsRejectedWithAStableMessage() {
        assertThatThrownBy(() -> tool.handle(Map.of("query", "x")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("projectRoot");
    }

    @Test
    void parsesBoundAndNarrowingParametersFromBothCamelAndSnakeCase() throws IOException {
        write("src/keep/A.css", "needle here");
        write("src/keep/B.java", "needle here");
        write("other/C.css", "needle elsewhere");

        // snake_case max_results + camelCase narrowing applied together.
        Map<String, Object> payload = tool.handle(Map.of(
                "query", "needle", "projectRoot", projectRoot.toString(),
                "max_results", 5, "extension", "css", "pathPrefix", "src/"));

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> hits = (List<Map<String, Object>>) payload.get("hits");
        assertThat(hits).extracting(h -> h.get("path")).containsExactly("src/keep/A.css");
        assertThat(payload.get("total")).isEqualTo(1);
    }

    @Test
    void reportsTrueTotalAndHasMoreWhenCappedBelowTheMatchCount() throws IOException {
        StringBuilder body = new StringBuilder();
        for (int i = 0; i < 10; i++) {
            body.append("needle ").append(i).append('\n');
        }
        write("src/big.txt", body.toString());

        Map<String, Object> payload = tool.handle(Map.of(
                "query", "needle", "projectRoot", projectRoot.toString(), "maxResults", 3));

        assertThat(payload.get("total")).isEqualTo(10);
        assertThat(payload.get("returned")).isEqualTo(3);
        assertThat(payload.get("hasMore")).isEqualTo(true);
        @SuppressWarnings("unchecked")
        List<String> handles = (List<String>) payload.get("followupHandles");
        assertThat(handles).hasSize(3).allMatch(h -> h.startsWith("src/big.txt:"));
    }

    @Test
    void diagnosticPayloadEntriesCarryTheStableShape() throws IOException {
        write("src/a.txt", "x");
        Map<String, Object> payload = tool.handle(Map.of(
                "query", " ", "projectRoot", projectRoot.toString()));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> diagnostics = (List<Map<String, Object>>) payload.get("diagnostics");
        assertThat(diagnostics.get(0)).containsKeys("code", "severity", "message", "recommendedAction", "producer");
        assertThat(diagnostics.get(0).get("severity")).isEqualTo("WARN");
    }

    @Test
    void payloadIsDeterministicAcrossIdenticalCalls() throws IOException {
        write("src/z.txt", "needle z");
        write("src/a.txt", "needle a");

        Map<String, Object> first = tool.handle(Map.of(
                "query", "needle", "projectRoot", projectRoot.toString()));
        Map<String, Object> second = tool.handle(Map.of(
                "query", "needle", "projectRoot", projectRoot.toString()));

        assertThat(second.get("followupHandles")).isEqualTo(first.get("followupHandles"));
        assertThat(second.get("hits")).isEqualTo(first.get("hits"));
        @SuppressWarnings("unchecked")
        List<String> handles = (List<String>) first.get("followupHandles");
        assertThat(handles).containsExactly("src/a.txt:1", "src/z.txt:1");
    }

    @Test
    void schemaResourceIsPresentAndDeclaresBoundedOutput() throws IOException {
        String schema = new String(getClass().getResourceAsStream(
                "/mcp/tools/search_source.schema.json").readAllBytes());
        assertThat(schema).contains("\"name\": \"search_source\"");
        assertThat(schema).contains("maxResponseBytes");
        assertThat(schema).contains("\"maxItems\"");
        assertThat(schema.toLowerCase()).contains("fallback");
    }

    private void write(String relativePath, String content) throws IOException {
        Path file = projectRoot.resolve(relativePath);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }
}
