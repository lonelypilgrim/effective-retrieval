package io.effective.retrieval.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import io.effective.retrieval.mcp.tools.ToolDocsService;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Feature 269 (US1/US2, FR-003/FR-004a/FR-011): the bounded-response + slicing + determinism guards. All
 * measurements use the SERVED compact bytes — {@code ResponseJson.toJson(ToolDocsService.docs(null, …))},
 * the exact serialization the MCP/CLI surface emits, including the {@code {"families":…}}/{@code
 * {"workflows":…}} wrapper — NOT the raw resource, so a served response that exceeds 4 KiB while the source
 * file is smaller cannot false-green.
 */
class RoutingCatalogBoundsTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    private static final int LIMIT = 4096;

    private static List<String> topLevelKeys(Object served) {
        JsonNode node = JSON.valueToTree(served);
        List<String> keys = new ArrayList<>();
        node.fieldNames().forEachRemaining(keys::add);
        return keys;
    }

    private static String servedCatalog() {
        return ResponseJson.toJson(ToolDocsService.docs(null, "catalog"));
    }

    private static String servedWorkflows() {
        return ResponseJson.toJson(ToolDocsService.docs(null, "workflows"));
    }

    @Test
    void servedCatalogIsUnder4KiB() {
        int bytes = servedCatalog().getBytes(StandardCharsets.UTF_8).length;
        assertThat(bytes).as("served catalog UTF-8 byte length must be < 4096 (was %d)", bytes)
                .isLessThan(LIMIT);
    }

    @Test
    void servedWorkflowsIsUnder4KiB() {
        int bytes = servedWorkflows().getBytes(StandardCharsets.UTF_8).length;
        assertThat(bytes).as("served workflows UTF-8 byte length must be < 4096 (was %d)", bytes)
                .isLessThan(LIMIT);
    }

    @Test
    void catalogInlinesNoSchemasOrExamples() {
        String json = servedCatalog();
        assertThat(json)
                .as("catalog is a routing map, never a schema dump")
                .doesNotContain("inputSchema")
                .doesNotContain("outputSchema")
                .doesNotContain("examples");
    }

    @Test
    void catalogSectionReturnsOnlyTheFamiliesSubtree() {
        // Structural check on the top-level keys — prose may legitimately mention the word "routing" or
        // "workflows" (e.g. a nextCallHint), so a substring check would false-fail. The slicing contract is
        // that NO other top-level subtree key is present.
        assertThat(topLevelKeys(ToolDocsService.docs(null, "catalog")))
                .as("section=catalog must return ONLY the families subtree")
                .containsExactly("families");
    }

    @Test
    void workflowsSectionReturnsOnlyTheWorkflowsSubtree() {
        assertThat(topLevelKeys(ToolDocsService.docs(null, "workflows")))
                .as("section=workflows must return ONLY the workflows subtree")
                .containsExactly("workflows");
    }

    @Test
    void catalogIsByteIdenticalAcrossRepeatedCalls() {
        assertThat(servedCatalog()).isEqualTo(servedCatalog());
    }

    @Test
    void workflowsIsByteIdenticalAcrossRepeatedCalls() {
        assertThat(servedWorkflows()).isEqualTo(servedWorkflows());
    }
}
