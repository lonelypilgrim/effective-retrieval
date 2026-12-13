package io.effective.retrieval.mcp;

import io.effective.retrieval.core.runtime.output.MapOrderCanonicalizer;
import java.util.Map;

public record McpFollowUpHint(
        String type,
        String targetTool,
        Map<String, Object> suggestedParameters,
        String reason,
        String followupHandle
) {
    public McpFollowUpHint {
        type = required(type, "type");
        targetTool = required(targetTool, "targetTool");
        // Feature 188 (D8): this record is serialized natively by Jackson inside the truncated
        // McpBoundedToolResponse, where the pass-0 payload-tree canonicalizer cannot see it — so
        // canonical (sorted) order is fixed at construction instead of Map.copyOf's per-JVM order.
        suggestedParameters = MapOrderCanonicalizer.sortedUnmodifiableCopy(suggestedParameters);
        reason = required(reason, "reason");
        followupHandle = followupHandle == null ? "" : followupHandle.trim();
    }

    private static String required(String value, String label) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(label + " is required");
        }
        return value.trim();
    }
}
