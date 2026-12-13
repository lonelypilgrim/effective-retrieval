package io.effective.retrieval.mcp;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The served {@code tools/list} payload must be self-contained — no {@code $ref}, no root
 * {@code definitions} — because MCP types {@code inputSchema} as {@code {type, properties?,
 * required?}} and a pointer into a root section outside that type dangles for every spec-faithful
 * client.
 *
 * <p>The negative assertions matter as much as the positive ones: {@code type} unions and nested
 * {@code oneOf} are valid JSON Schema inside values the protocol declares opaque, so they must
 * SURVIVE. A previous attempt rewrote them for one client's benefit and broke feature 177's
 * contract; {@link #preservesTypeUnionsAndOneOfBecauseTheyAreSpecLegal()} exists so that cannot
 * regress silently.
 */
class ToolsListRefInlinerTest {

    @Test
    @SuppressWarnings("unchecked")
    void inlinesLocalRefAndDropsDefinitions() {
        Map<String, Object> out = (Map<String, Object>) ToolsListRefInliner.inline(recursiveSchema());

        assertThat(out).doesNotContainKey("definitions").doesNotContainKey("$defs");
        assertThat(ToolsListRefInliner.containsRef(out)).isFalse();
        Map<String, Object> match = (Map<String, Object>) props(out).get("match");
        assertThat(match).containsKey("oneOf");
    }

    @Test
    @SuppressWarnings("unchecked")
    void preservesTypeUnionsAndOneOfBecauseTheyAreSpecLegal() {
        Map<String, Object> schema = object(
                "type", "object",
                "properties", object(
                        "kindFilter", object("type", List.of("string", "array"),
                                "items", object("type", "string")),
                        "tokenBudget", object("type", List.of("integer", "null"))),
                "definitions", object("unused", object("type", "string")));

        Map<String, Object> out = (Map<String, Object>) ToolsListRefInliner.inline(schema);

        assertThat((Map<String, Object>) props(out).get("kindFilter"))
                .containsEntry("type", List.of("string", "array"));
        assertThat((Map<String, Object>) props(out).get("tokenBudget"))
                .containsEntry("type", List.of("integer", "null"));
    }

    @Test
    void boundsRecursionWithAnOpenTailSoDeepPredicatesStillValidate() {
        Object out = ToolsListRefInliner.inline(recursiveSchema());

        assertThat(ToolsListRefInliner.containsRef(out)).isFalse();
        // The tail must ACCEPT deeper nesting, never forbid it: a bare object schema, no
        // `additionalProperties:false`, no `not`. Anything stricter would reject a legal
        // depth-8 predicate that StructuralSearchTool would have happily executed.
        assertThat(deepestTail(out)).containsEntry("type", "object");
        assertThat(deepestTail(out)).doesNotContainKey("additionalProperties");
    }

    @Test
    @SuppressWarnings("unchecked")
    void keepsSiblingKeywordsThatSatBesideTheRef() {
        Map<String, Object> schema = object(
                "type", "object",
                "properties", object("match", object(
                        "$ref", "#/definitions/leaf", "default", "x")),
                "definitions", object("leaf", object("type", "string")));

        Map<String, Object> out = (Map<String, Object>) ToolsListRefInliner.inline(schema);
        Map<String, Object> match = (Map<String, Object>) props(out).get("match");

        assertThat(match).containsEntry("type", "string").containsEntry("default", "x");
    }

    @Test
    void aDanglingRefBecomesAnOpenObjectRatherThanDisappearing() {
        Map<String, Object> schema = object(
                "type", "object",
                "properties", object("match", object("$ref", "#/definitions/absent")),
                "definitions", object("other", object("type", "string")));

        Object out = ToolsListRefInliner.inline(schema);

        assertThat(ToolsListRefInliner.containsRef(out)).isFalse();
        assertThat(props(out)).containsKey("match");
    }

    @Test
    void schemaWithoutDefinitionsIsReturnedUnchanged() {
        Map<String, Object> schema = object("type", "object",
                "properties", object("q", object("type", "string")));

        assertThat(ToolsListRefInliner.inline(schema).toString()).isEqualTo(schema.toString());
    }

    @Test
    void isDeterministic() {
        assertThat(ToolsListRefInliner.inline(recursiveSchema()).toString())
                .isEqualTo(ToolsListRefInliner.inline(recursiveSchema()).toString());
    }

    /** Mirrors structural_search: a recursive `predicate` reached through a root `definitions`. */
    private static Map<String, Object> recursiveSchema() {
        Map<String, Object> predicate = object(
                "oneOf", List.of(
                        object("type", "object", "required", List.of("AND"),
                                "properties", object("AND", object(
                                        "type", "array",
                                        "items", object("$ref", "#/definitions/predicate")))),
                        object("type", "object", "minProperties", 1, "maxProperties", 1,
                                "additionalProperties", object("type", "string"))));
        return object(
                "type", "object",
                "required", List.of("match"),
                "properties", object("match", object("$ref", "#/definitions/predicate")),
                "definitions", object("predicate", predicate));
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> props(Object schema) {
        return (Map<String, Object>) ((Map<String, Object>) schema).get("properties");
    }

    /** Walks to the deepest inlined node — the open tail the depth cap produced. */
    @SuppressWarnings("unchecked")
    private static Map<String, Object> deepestTail(Object node) {
        Map<String, Object> deepest = null;
        java.util.Deque<Object> queue = new java.util.ArrayDeque<>();
        queue.add(node);
        while (!queue.isEmpty()) {
            Object current = queue.poll();
            if (current instanceof Map<?, ?> map) {
                Map<String, Object> typed = (Map<String, Object>) map;
                if ("object".equals(typed.get("type")) && typed.size() == 1) {
                    deepest = typed;
                }
                queue.addAll(typed.values());
            } else if (current instanceof List<?> list) {
                queue.addAll(list);
            }
        }
        assertThat(deepest).as("an open tail must exist for a recursive schema").isNotNull();
        return deepest;
    }

    private static Map<String, Object> object(Object... kv) {
        Map<String, Object> map = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            map.put(String.valueOf(kv[i]), kv[i + 1]);
        }
        return map;
    }
}
