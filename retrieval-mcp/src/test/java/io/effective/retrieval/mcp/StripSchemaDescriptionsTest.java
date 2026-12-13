package io.effective.retrieval.mcp;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 177 (FIX 2): the serve-time {@code stripSchemaDescriptions} projection drops ONLY annotation-position
 * {@code description} prose, never a parameter literally NAMED {@code description}, and preserves every
 * validation-bearing keyword in deterministic key order.
 */
class StripSchemaDescriptionsTest {

    @Test
    @SuppressWarnings("unchecked")
    void stripsAnnotationDescriptionsAtEveryDepthButKeepsValidationKeywords() {
        Map<String, Object> queryProp = new LinkedHashMap<>();
        queryProp.put("type", "string");
        queryProp.put("description", "The free-text query to run."); // annotation → stripped
        Map<String, Object> itemsSchema = new LinkedHashMap<>();
        itemsSchema.put("type", "string");
        itemsSchema.put("description", "One id."); // nested annotation under items → stripped
        Map<String, Object> idsProp = new LinkedHashMap<>();
        idsProp.put("type", "array");
        idsProp.put("items", itemsSchema);
        idsProp.put("description", "List of ids."); // annotation → stripped
        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put("query", queryProp);
        properties.put("ids", idsProp);
        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", "object");
        schema.put("description", "Top-level annotation."); // annotation → stripped
        schema.put("required", List.of("query"));
        schema.put("properties", properties);

        Map<String, Object> out = (Map<String, Object>) McpServerMain.stripSchemaDescriptions(schema);

        assertThat(out).doesNotContainKey("description");
        assertThat(out.get("type")).isEqualTo("object");
        assertThat(out.get("required")).isEqualTo(List.of("query"));
        Map<String, Object> outProps = (Map<String, Object>) out.get("properties");
        assertThat(outProps).containsOnlyKeys("query", "ids");
        Map<String, Object> outQuery = (Map<String, Object>) outProps.get("query");
        assertThat(outQuery).containsEntry("type", "string").doesNotContainKey("description");
        Map<String, Object> outIds = (Map<String, Object>) outProps.get("ids");
        assertThat(outIds).containsEntry("type", "array").doesNotContainKey("description");
        Map<String, Object> outItems = (Map<String, Object>) outIds.get("items");
        assertThat(outItems).containsEntry("type", "string").doesNotContainKey("description");
    }

    @Test
    @SuppressWarnings("unchecked")
    void preservesAParameterLiterallyNamedDescription() {
        // FIX 2 regression: `properties.description` is a PARAMETER NAME, not an annotation → it must SURVIVE,
        // including its own child annotation being stripped from the param's value schema.
        Map<String, Object> descriptionParam = new LinkedHashMap<>();
        descriptionParam.put("type", "string");
        descriptionParam.put("description", "Prose annotation for the description param."); // child annotation → stripped
        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put("description", descriptionParam);
        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", "object");
        schema.put("required", List.of("description"));
        schema.put("properties", properties);

        Map<String, Object> out = (Map<String, Object>) McpServerMain.stripSchemaDescriptions(schema);

        Map<String, Object> outProps = (Map<String, Object>) out.get("properties");
        assertThat(outProps).as("the parameter named 'description' must survive").containsKey("description");
        Map<String, Object> outParam = (Map<String, Object>) outProps.get("description");
        assertThat(outParam).containsEntry("type", "string");
        assertThat(outParam).as("the param's own annotation prose is stripped").doesNotContainKey("description");
        assertThat(out.get("required")).isEqualTo(List.of("description"));
    }

    @Test
    void isDeterministicAndPreservesSiblingInsertionOrder() {
        Map<String, Object> prop = new LinkedHashMap<>();
        prop.put("type", "string");
        prop.put("enum", List.of("a", "b"));
        prop.put("description", "x");
        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put("mode", prop);
        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", "object");
        schema.put("properties", properties);

        Object first = McpServerMain.stripSchemaDescriptions(schema);
        Object second = McpServerMain.stripSchemaDescriptions(schema);

        assertThat(first.toString()).isEqualTo(second.toString());
        // type before enum preserved (insertion order), description gone.
        assertThat(first.toString()).isEqualTo("{type=object, properties={mode={type=string, enum=[a, b]}}}");
    }
}
