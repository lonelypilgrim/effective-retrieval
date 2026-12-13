package io.effective.retrieval.mcp.tools;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Collection;
import java.util.List;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/**
 * Feature 529 (FR-007, plan D5): the three output schemas describe the {@code linkFields} envelope (an object on
 * impact rows, path-mode hops and proof hops; a list of objects parallel to {@code linkTypes} on traverse path rows)
 * and name no plugin key. The key list is read from the shipped plugins' accepted declaration at runtime, so neither
 * core nor this test holds the literals.
 */
class LinkFieldsSchemaContractTest {

    private static final List<String> TOOLS = List.of("impact", "traverse", "explain_related");

    private static JsonNode schema(String tool) throws Exception {
        try (InputStream in = LinkFieldsSchemaContractTest.class.getClassLoader()
                .getResourceAsStream("mcp/tools/" + tool + ".schema.json")) {
            return new ObjectMapper().readTree(in);
        }
    }

    private static String schemaText(String tool) throws Exception {
        try (InputStream in = LinkFieldsSchemaContractTest.class.getClassLoader()
                .getResourceAsStream("mcp/tools/" + tool + ".schema.json")) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    @Test
    void impactDescribesAnObjectOnItsRows() throws Exception {
        String description = schema("impact").findPath("impacted").path("description").asText();

        assertThat(description).contains("(529)", "linkFields", "an object of the fields the link's plugin declares");
    }

    @Test
    void traverseDescribesAParallelListOnPathRowsAndAnObjectOnPathModeHops() throws Exception {
        String description = schema("traverse").path("outputSchema").path("oneOf").path(0).path("properties")
                .path("data").path("description").asText();

        assertThat(description).contains("(529) linkFields, parallel to linkTypes",
                "in path mode, each hop over such an edge carries linkFields");
    }

    @Test
    void explainRelatedTypesTheHopPropertyAsAnObject() throws Exception {
        JsonNode linkFields = schema("explain_related").path("outputSchema").path("oneOf").path(0).path("properties")
                .path("paths").path("items").path("properties").path("hops").path("items").path("properties")
                .path("linkFields");

        assertThat(linkFields.path("type").asText()).isEqualTo("object");
        assertThat(linkFields.path("description").asText()).contains("(529)");
    }

    @Test
    void noSchemaOrToolManualNamesADeclaredKey() throws Exception {
        List<String> keys = RetrievalRuntimeFactory.localDefault().servedLinkFields().values().stream()
                .flatMap(Collection::stream).distinct().toList();
        assertThat(keys).as("the shipped plugins declare served keys").isNotEmpty();

        for (String tool : TOOLS) {
            String text = schemaText(tool) + "\n" + ToolDocsService.manual(tool);
            for (String key : keys) {
                assertThat(Pattern.compile("\\b" + Pattern.quote(key) + "\\b").matcher(text).find())
                        .as(tool + " names the plugin key " + key).isFalse();
            }
        }
    }
}
