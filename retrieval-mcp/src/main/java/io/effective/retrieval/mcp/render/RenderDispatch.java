package io.effective.retrieval.mcp.render;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;

/**
 * Feature 053 D7 + FR-006: intercepts the {@code responseFormat} input
 * parameter at the dispatch layer. Strips it from the input Map before
 * delegating to the tool handler (so it never echoes into the JSON
 * payload), and, when set to {@code markdown} or {@code plain}, routes
 * the tool's result through the supplied renderer instead of returning
 * the raw structured payload.
 *
 * <p>Feature 176 (FR-013): only the canonical camelCase {@code responseFormat}
 * is honored; the former snake_case {@code response_format} alias is removed.
 * Unknown values fall back to {@code json} silently per agent-safety convention.
 */
public final class RenderDispatch {

    private RenderDispatch() {}

    /**
     * Builds a wrapped handler that consults {@code responseFormat} on
     * the input, then either delegates to {@code jsonHandler} (JSON
     * default; result returned as-is) or to {@code renderer.apply(format)}
     * to project a {@code {rendered, responseFormat}} Map per FR-007.
     *
     * @param jsonHandler the existing tool handler (raw structured result)
     * @param renderer a function from (TResult, ResponseFormat) →
     *                 rendered string; receives the json handler's result
     *                 plus the chosen format
     */
    @SuppressWarnings("unchecked")
    public static <T> Function<Map<String, Object>, Object> wrap(
            Function<Map<String, Object>, T> jsonHandler,
            java.util.function.BiFunction<T, ResponseFormat, String> renderer
    ) {
        return wrap(jsonHandler, renderer, (result, isJson) -> result);
    }

    /**
     * 3-arg variant for tools whose JSON-mode payload differs from their
     * raw service result (e.g., trace_path wraps with indexStatus; traverse
     * post-processes via traversePayload). The {@code jsonAdapter} runs
     * only when {@code format == JSON} and shapes the final JSON output.
     */
    @SuppressWarnings("unchecked")
    public static <T> Function<Map<String, Object>, Object> wrap(
            Function<Map<String, Object>, T> jsonHandler,
            java.util.function.BiFunction<T, ResponseFormat, String> renderer,
            java.util.function.BiFunction<T, Boolean, Object> jsonAdapter
    ) {
        return wrapEnvelope(jsonHandler, (result, format) -> envelope(renderer.apply(result, format), format),
                jsonAdapter);
    }

    public static Map<String, Object> envelope(String rendered, ResponseFormat format) {
        Map<String, Object> envelope = new LinkedHashMap<>();
        envelope.put("rendered", rendered);
        envelope.put("responseFormat", format.name().toLowerCase(Locale.ROOT));
        return envelope;
    }

    /** A renderer can retain its typed input until the gateway applies the active response budget. */
    public static <T> Function<Map<String, Object>, Object> wrapEnvelope(
            Function<Map<String, Object>, T> jsonHandler,
            java.util.function.BiFunction<T, ResponseFormat, Map<String, Object>> renderer,
            java.util.function.BiFunction<T, Boolean, Object> jsonAdapter
    ) {
        return input -> {
            Map<String, Object> sanitized = stripResponseFormat(input);
            T jsonResult = jsonHandler.apply(sanitized);
            ResponseFormat format = readFormat(input);
            if (format == ResponseFormat.JSON) {
                return jsonAdapter.apply(jsonResult, true);
            }
            return renderer.apply(jsonResult, format);
        };
    }

    private static Map<String, Object> stripResponseFormat(Map<String, Object> input) {
        if (input == null || input.isEmpty()) return Map.of();
        if (!input.containsKey("responseFormat")) {
            return input;
        }
        Map<String, Object> copy = new LinkedHashMap<>(input);
        copy.remove("responseFormat");
        return copy;
    }

    private static ResponseFormat readFormat(Map<String, Object> input) {
        if (input == null) return ResponseFormat.JSON;
        Object raw = input.get("responseFormat");
        if (raw == null) return ResponseFormat.JSON;
        return ResponseFormat.parse(String.valueOf(raw), ResponseFormat.JSON);
    }
}
