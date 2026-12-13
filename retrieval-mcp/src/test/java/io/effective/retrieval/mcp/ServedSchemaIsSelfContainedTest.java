package io.effective.retrieval.mcp;

import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Conformance guard over the REAL served payload: MCP types a tool's {@code inputSchema} as
 * {@code {type: "object"; properties?: {[key: string]: object}; required?: string[]}}, so anything
 * a schema needs must live inside those three keys. A root {@code definitions} is outside the
 * declared type; a {@code $ref} into it dangles for every client that deserializes faithfully.
 */
class ServedSchemaIsSelfContainedTest {

    @Test
    @SuppressWarnings("unchecked")
    void noServedInputSchemaCarriesARefOrRootDefinitions() {
        for (Map<String, Object> tool : McpServerMain.servedToolDefinitions(McpServerMain.gatewayForTier(true))) {
            String name = String.valueOf(tool.get("name"));
            Object schema = tool.get("inputSchema");

            assertThat(ToolsListRefInliner.containsRef(schema))
                    .as("%s inputSchema still has a $ref; MCP's Tool.inputSchema has no place to "
                            + "resolve it from", name)
                    .isFalse();
            assertThat(schema).isInstanceOf(Map.class);
            assertThat((Map<String, Object>) schema)
                    .as("%s inputSchema keeps a root key outside {type, properties, required}", name)
                    .doesNotContainKey("definitions")
                    .doesNotContainKey("$defs");
        }
    }

    /**
     * structural_search is the only tool that used a {@code $ref}; its predicate must still describe
     * real structure after inlining rather than collapsing to an opaque object at the top level.
     */
    @Test
    @SuppressWarnings("unchecked")
    void structuralSearchMatchStillDescribesThePredicate() {
        Map<String, Object> tool = McpServerMain.servedToolDefinitions(McpServerMain.gatewayForTier(true))
                .stream()
                .filter(t -> "structural_search".equals(t.get("name")))
                .findFirst()
                .orElseThrow();
        Map<String, Object> schema = (Map<String, Object>) tool.get("inputSchema");
        Map<String, Object> properties = (Map<String, Object>) schema.get("properties");
        Map<String, Object> match = (Map<String, Object>) properties.get("match");

        assertThat(match)
                .as("match collapsed to an opaque object; the inliner should describe the predicate")
                .containsKey("oneOf");
    }
}
