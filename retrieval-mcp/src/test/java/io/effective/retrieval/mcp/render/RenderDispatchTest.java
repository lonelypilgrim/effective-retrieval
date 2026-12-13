package io.effective.retrieval.mcp.render;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiFunction;
import java.util.function.Function;
import org.junit.jupiter.api.Test;

class RenderDispatchTest {

    @Test
    void jsonDefaultReturnsRawHandlerResultUnchanged() {
        Function<Map<String, Object>, List<String>> handler = input -> List.of("a", "b");
        BiFunction<List<String>, ResponseFormat, String> renderer = (r, f) -> "RENDERED:" + r;

        Object result = RenderDispatch.wrap(handler, renderer).apply(Map.of("query", "x"));

        assertThat(result).isEqualTo(List.of("a", "b"));
    }

    @Test
    void responseFormatMarkdownWrapsHandlerResultInRenderedEnvelope() {
        Function<Map<String, Object>, List<String>> handler = input -> List.of("a", "b");
        BiFunction<List<String>, ResponseFormat, String> renderer = (r, f) -> "## " + f + " " + r;

        @SuppressWarnings("unchecked")
        Map<String, Object> result = (Map<String, Object>) RenderDispatch.wrap(handler, renderer)
                .apply(Map.of("query", "x", "responseFormat", "markdown"));

        assertThat(result).containsExactlyInAnyOrderEntriesOf(Map.of(
                "rendered", "## MARKDOWN [a, b]",
                "responseFormat", "markdown"));
    }

    @Test
    void responseFormatSnakeCaseAliasIsNoLongerHonored() {
        // Feature 176 (FR-013): only camelCase responseFormat is honored. The removed snake
        // response_format alias no longer triggers markdown/plain dispatch → JSON default (raw result).
        Function<Map<String, Object>, String> handler = input -> "core";
        BiFunction<String, ResponseFormat, String> renderer = (r, f) -> "[" + f + "] " + r;

        @SuppressWarnings("unchecked")
        Map<String, Object> camel = (Map<String, Object>) RenderDispatch.wrap(handler, renderer)
                .apply(Map.of("responseFormat", "plain"));
        Object snake = RenderDispatch.wrap(handler, renderer)
                .apply(Map.of("response_format", "plain"));

        assertThat(camel).containsEntry("responseFormat", "plain");
        // snake alias ignored ⇒ JSON-mode raw result (the unrendered handler output).
        assertThat(snake).isEqualTo("core");
    }

    @Test
    void unknownResponseFormatSilentlyFallsBackToJson() {
        Function<Map<String, Object>, String> handler = input -> "value";
        BiFunction<String, ResponseFormat, String> renderer = (r, f) -> "should not be called";

        Object result = RenderDispatch.wrap(handler, renderer)
                .apply(Map.of("responseFormat", "yaml"));

        assertThat(result).isEqualTo("value");
    }

    @Test
    void responseFormatIsStrippedBeforeReachingHandler() {
        // FR-006: ensure handler never sees the canonical responseFormat key. Feature 176: the snake
        // response_format alias is no longer special-cased by RenderDispatch (it is NOT stripped); it is
        // an ordinary unknown key that consolidated tools reject via known-keys validation.
        Function<Map<String, Object>, Map<String, Object>> handler = input -> {
            assertThat(input).doesNotContainKey("responseFormat");
            return new LinkedHashMap<>(input);
        };
        BiFunction<Map<String, Object>, ResponseFormat, String> renderer = (r, f) -> "ok";

        RenderDispatch.wrap(handler, renderer).apply(Map.of("query", "x", "responseFormat", "markdown"));
    }

    @Test
    void jsonAdapterIsAppliedOnlyInJsonMode() {
        Function<Map<String, Object>, String> handler = input -> "raw-result";
        BiFunction<String, ResponseFormat, String> renderer = (r, f) -> "rendered";
        java.util.function.BiFunction<String, Boolean, Object> jsonAdapter =
                (result, isJson) -> Map.of("wrapped", result);

        Object jsonOutput = RenderDispatch.wrap(handler, renderer, jsonAdapter).apply(Map.of());
        @SuppressWarnings("unchecked")
        Map<String, Object> mdOutput = (Map<String, Object>) RenderDispatch.wrap(handler, renderer, jsonAdapter)
                .apply(Map.of("responseFormat", "markdown"));

        assertThat(jsonOutput).isEqualTo(Map.of("wrapped", "raw-result"));
        assertThat(mdOutput).containsEntry("rendered", "rendered");
        assertThat(mdOutput).doesNotContainKey("wrapped");
    }
}
