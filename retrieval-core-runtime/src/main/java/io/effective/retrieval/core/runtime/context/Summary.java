package io.effective.retrieval.core.runtime.context;

import java.util.List;

/**
 * Feature 180 (FR-034) — the deterministic, packet-derived summary. {@code llm} is always {@code null} and
 * {@code llmDiagnostics} always empty in v1 (the field exists for 183 forward-compat).
 */
@com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_EMPTY)
public record Summary(
        String deterministic,
        @com.fasterxml.jackson.databind.annotation.JsonSerialize(using = CompactValueSerializer.class)
        Object llm,
        List<String> llmDiagnostics
) {
    public Summary {
        llmDiagnostics = List.copyOf(llmDiagnostics == null ? List.of() : llmDiagnostics);
    }

    public static Summary ofDeterministic(String deterministic) {
        return new Summary(deterministic, null, List.of());
    }
}
