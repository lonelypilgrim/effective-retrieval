package io.effective.retrieval.core.api.workflow;

import java.util.Map;
import java.util.Objects;

public record RecoveryHint(
        Type type,
        String targetTool,
        String targetSurface,
        Map<String, Object> suggestedParameters,
        String reason,
        double confidence,
        String followupHandle
) {
    public enum Type {
        NARROW_QUERY,
        TRY_SURFACE,
        CONTINUE,
        INSPECT_ARTIFACT,
        INSPECT_DOCS,
        REFRESH_INDEX,
        ADJUST_BOUNDS
    }

    public RecoveryHint {
        type = Objects.requireNonNull(type, "type");
        targetTool = required(targetTool, "targetTool");
        suggestedParameters = Map.copyOf(suggestedParameters == null ? Map.of() : suggestedParameters);
        reason = required(reason, "reason");
        if (confidence < 0.0 || confidence > 1.0) {
            throw new IllegalArgumentException("confidence must be between 0 and 1");
        }
        followupHandle = followupHandle == null ? "" : followupHandle.trim();
    }

    private static String required(String value, String label) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(label + " is required");
        }
        return value.trim();
    }
}

