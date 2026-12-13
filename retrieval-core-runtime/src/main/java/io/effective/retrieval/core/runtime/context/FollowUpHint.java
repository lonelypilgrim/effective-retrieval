package io.effective.retrieval.core.runtime.context;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Feature 180 (FR-035…FR-037) — a deterministic, ready-to-call next-tool handle. {@code tool} is a real
 * 20-tool-surface name; {@code arguments} is a ready-to-call argument object that passes the target tool's
 * REAL input schema (SC-012). Insertion-ordered {@code arguments} (FR-041).
 */
@com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_EMPTY)
public record FollowUpHint(
        int rank,
        String tool,
        @com.fasterxml.jackson.databind.annotation.JsonSerialize(using = CompactValueSerializer.class)
        Map<String, Object> arguments,
        String reason,
        String expectedValue
) {
    public FollowUpHint {
        Map<String, Object> args = new LinkedHashMap<>();
        if (arguments != null) {
            args.putAll(arguments);
        }
        arguments = java.util.Collections.unmodifiableMap(args);
    }
}
