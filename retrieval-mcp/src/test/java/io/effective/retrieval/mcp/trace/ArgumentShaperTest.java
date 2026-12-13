package io.effective.retrieval.mcp.trace;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 370 (FR-002a, FR-002d): the shape records DECLARED top-level parameter names and value
 * kinds, and nothing else.
 *
 * <p>The two cases that matter for SC-007 are the ones an obvious implementation gets wrong: a
 * nested object key and an undeclared top-level key are both caller-controlled text, and both can
 * carry a file path or an identifier. Neither may appear by name.
 */
class ArgumentShaperTest {

    private static final String TOOL = "search_source";

    private final ArgumentShaper shaper =
            new ArgumentShaper(DeclaredParameters.forTools(List.of(TOOL)));

    @Test
    void recordsDeclaredTopLevelNamesWithTheirValueKinds() {
        Map<String, Object> arguments = new LinkedHashMap<>();
        arguments.put("query", "savePatient");
        arguments.put("maxResults", 25);
        arguments.put("include", List.of("a", "b"));

        ArgumentShape shape = shaper.shape(TOOL, arguments);

        assertThat(shape.params()).containsExactlyInAnyOrderEntriesOf(Map.of(
                "query", "string",
                "maxResults", "number",
                "include", "array"));
        assertThat(shape.unknownTopLevelKeys()).isZero();
        assertThat(shape.nestedKeysElided()).isZero();
        assertThat(shape.truncated()).isFalse();
    }

    @Test
    void undeclaredTopLevelKeyIsCountedAndNeverNamed() {
        Map<String, Object> arguments = new LinkedHashMap<>();
        arguments.put("query", "x");
        arguments.put("src/main/java/com/acme/Secret.java", "value");

        ArgumentShape shape = shaper.shape(TOOL, arguments);

        assertThat(shape.params()).containsOnlyKeys("query");
        assertThat(shape.unknownTopLevelKeys()).isEqualTo(1);
        assertThat(shape.params().keySet())
                .noneMatch(key -> key.contains("Secret") || key.contains("/"));
    }

    @Test
    void nestedObjectKeysAreCountedAndNeverRecorded() {
        Map<String, Object> nested = new LinkedHashMap<>();
        nested.put("com.acme.PatientService", 1);
        nested.put("src/main/java/Secret.java", 2);
        Map<String, Object> arguments = new LinkedHashMap<>();
        arguments.put("query", "x");
        arguments.put("include", nested);

        ArgumentShape shape = shaper.shape(TOOL, arguments);

        assertThat(shape.nestedKeysElided()).isEqualTo(2);
        assertThat(shape.params()).containsEntry("include", "object");
        assertThat(shape.params()).containsOnlyKeys("query", "include");
    }

    @Test
    void depthBoundSetsTruncatedAndTerminates() {
        Map<String, Object> deepest = new LinkedHashMap<>();
        deepest.put("leaf", "v");
        Map<String, Object> current = deepest;
        for (int i = 0; i < ArgumentShaper.MAX_DEPTH + 5; i++) {
            Map<String, Object> wrapper = new LinkedHashMap<>();
            wrapper.put("level" + i, current);
            current = wrapper;
        }
        Map<String, Object> arguments = new LinkedHashMap<>();
        arguments.put("include", current);

        ArgumentShape shape = shaper.shape(TOOL, arguments);

        assertThat(shape.truncated()).isTrue();
        assertThat(shape.params()).containsEntry("include", "object");
    }

    @Test
    void breadthBoundSetsTruncated() {
        Map<String, Object> wide = new LinkedHashMap<>();
        for (int i = 0; i < ArgumentShaper.MAX_BREADTH + 10; i++) {
            wide.put("k" + i, i);
        }
        Map<String, Object> arguments = new LinkedHashMap<>();
        arguments.put("include", wide);

        ArgumentShape shape = shaper.shape(TOOL, arguments);

        assertThat(shape.truncated()).isTrue();
        assertThat(shape.nestedKeysElided()).isEqualTo(ArgumentShaper.MAX_BREADTH);
    }

    @Test
    void nodeBoundStopsAWideArrayWithoutThrowing() {
        List<Object> items = new ArrayList<>();
        for (int i = 0; i < ArgumentShaper.MAX_BREADTH + 50; i++) {
            items.add("item" + i);
        }
        Map<String, Object> arguments = new LinkedHashMap<>();
        arguments.put("include", items);

        ArgumentShape shape = shaper.shape(TOOL, arguments);

        assertThat(shape.truncated()).isTrue();
        assertThat(shape.params()).containsEntry("include", "array");
    }

    @Test
    void anOversizeStringValueSetsTheTruncationFlag() {
        // The entry must always SAY when a bound fired. Without this the digest could be bounded
        // while the record looked complete (FR-002a, FR-002d).
        Map<String, Object> arguments = new LinkedHashMap<>();
        arguments.put("query", "a".repeat(ArgumentShaper.MAX_VALUE_CHARS + 1));

        ArgumentShape shape = shaper.shape(TOOL, arguments);

        assertThat(shape.truncated()).isTrue();
        assertThat(shape.params()).containsEntry("query", "string");
    }

    @Test
    void aValueAtExactlyTheCapDoesNotSetTheFlag() {
        Map<String, Object> arguments = new LinkedHashMap<>();
        arguments.put("query", "a".repeat(ArgumentShaper.MAX_VALUE_CHARS));

        assertThat(shaper.shape(TOOL, arguments).truncated()).isFalse();
    }

    @Test
    void emptyArgumentsProduceTheEmptyShape() {
        assertThat(shaper.shape(TOOL, Map.of())).isEqualTo(ArgumentShape.empty());
        assertThat(shaper.shape(TOOL, null)).isEqualTo(ArgumentShape.empty());
    }

    @Test
    void anUnknownToolDeclaresNothingSoEveryKeyIsCountedNotNamed() {
        Map<String, Object> arguments = new LinkedHashMap<>();
        arguments.put("query", "com.acme.Secret");

        ArgumentShape shape = shaper.shape("no_such_tool", arguments);

        assertThat(shape.params()).isEmpty();
        assertThat(shape.unknownTopLevelKeys()).isEqualTo(1);
    }

    @Test
    void nullValuedDeclaredParameterRecordsTheNullKind() {
        Map<String, Object> arguments = new LinkedHashMap<>();
        arguments.put("query", null);

        assertThat(shaper.shape(TOOL, arguments).params()).containsEntry("query", "null");
    }
}
