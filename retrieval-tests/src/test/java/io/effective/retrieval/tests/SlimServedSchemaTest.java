package io.effective.retrieval.tests;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.mcp.McpServerMain;
import io.effective.retrieval.mcp.McpToolGateway;
import java.io.InputStream;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 177 (US1, FR-002/FR-004/SC-006): the served {@code inputSchema} is the rich on-disk schema with ONLY
 * per-property prose {@code description} annotations stripped — every validation-bearing keyword
 * ({@code type}/{@code enum}/{@code required}/property names) is preserved, so a real call built from the slim
 * schema validates identically. Determinism: the served bytes are byte-identical across two fresh builds.
 */
class SlimServedSchemaTest {
    private static final ObjectMapper JSON = new ObjectMapper();

    @Test
    void noServedInputSchemaContainsAnyDescriptionAnnotation() {
        McpToolGateway advanced = McpServerMain.gatewayForTier(true);

        List<Map<String, Object>> served = McpServerMain.servedToolDefinitions(advanced);

        assertThat(served).isNotEmpty();
        for (Map<String, Object> tool : served) {
            String name = String.valueOf(tool.get("name"));
            assertThat(containsAnnotationDescription(tool.get("inputSchema")))
                    .as("served inputSchema for %s must carry no prose description annotation", name)
                    .isFalse();
        }
    }

    @Test
    void servedSchemaPreservesRequiredTypeAndEnumFromTheOnDiskSchema() throws Exception {
        McpToolGateway advanced = McpServerMain.gatewayForTier(true);

        for (Map<String, Object> tool : McpServerMain.servedToolDefinitions(advanced)) {
            String name = String.valueOf(tool.get("name"));
            JsonNode served = JSON.valueToTree(tool.get("inputSchema"));
            JsonNode onDisk = loadOnDiskInputSchema(name);

            // required arrays identical (validation-bearing).
            assertThat(served.path("required")).as("required for %s", name).isEqualTo(onDisk.path("required"));
            // property NAMES identical (no param dropped/renamed).
            assertThat(fieldNames(served.path("properties")))
                    .as("property names for %s", name)
                    .isEqualTo(fieldNames(onDisk.path("properties")));
            // per-property type + enum preserved.
            JsonNode props = onDisk.path("properties");
            props.fieldNames().forEachRemaining(prop -> {
                JsonNode onDiskProp = props.path(prop);
                JsonNode servedProp = served.path("properties").path(prop);
                if (onDiskProp.has("type")) {
                    assertThat(servedProp.path("type"))
                            .as("%s.%s type", name, prop).isEqualTo(onDiskProp.path("type"));
                }
                if (onDiskProp.has("enum")) {
                    assertThat(servedProp.path("enum"))
                            .as("%s.%s enum", name, prop).isEqualTo(onDiskProp.path("enum"));
                }
            });
        }
    }

    @Test
    void servedToolsListIsByteIdenticalAcrossTwoFreshBuilds() {
        byte[] first = McpServerMain.serializedToolsList(McpServerMain.gatewayForTier(true));
        byte[] second = McpServerMain.serializedToolsList(McpServerMain.gatewayForTier(true));

        assertThat(first).isEqualTo(second);
    }

    private static List<String> fieldNames(JsonNode node) {
        List<String> names = new java.util.ArrayList<>();
        node.fieldNames().forEachRemaining(names::add);
        return names;
    }

    private static JsonNode loadOnDiskInputSchema(String toolName) throws Exception {
        String ref = "mcp/tools/" + toolName + ".schema.json";
        try (InputStream input = SlimServedSchemaTest.class.getClassLoader().getResourceAsStream(ref)) {
            assertThat(input).as("on-disk schema for %s", toolName).isNotNull();
            return JSON.readTree(input).path("inputSchema");
        }
    }

    /** True if a `description` annotation (sibling of type/properties/items/enum) appears anywhere. */
    @SuppressWarnings("unchecked")
    private static boolean containsAnnotationDescription(Object node) {
        if (node instanceof Map<?, ?> map) {
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                String key = String.valueOf(entry.getKey());
                if ("description".equals(key) && entry.getValue() instanceof String) {
                    return true;
                }
                if ("properties".equals(key) && entry.getValue() instanceof Map<?, ?> props) {
                    // Each child key is a parameter NAME; recurse into its VALUE only.
                    for (Object propValue : props.values()) {
                        if (containsAnnotationDescription(propValue)) {
                            return true;
                        }
                    }
                } else if (containsAnnotationDescription(entry.getValue())) {
                    return true;
                }
            }
        } else if (node instanceof List<?> list) {
            for (Object element : list) {
                if (containsAnnotationDescription(element)) {
                    return true;
                }
            }
        }
        return false;
    }
}
