package io.effective.retrieval.mcp;

import io.effective.retrieval.core.runtime.output.MapOrderCanonicalizer;
import java.util.Map;

public record McpGatewayDiagnostic(
        String code,
        String severity,
        String message,
        String producer,
        String recommendedAction,
        Map<String, Object> details
) {
    public McpGatewayDiagnostic {
        code = required(code, "code");
        severity = required(severity, "severity");
        message = required(message, "message");
        producer = required(producer, "producer");
        recommendedAction = required(recommendedAction, "recommendedAction");
        // Feature 188 (D8): serialized natively by Jackson inside the truncated
        // McpBoundedToolResponse — canonical (sorted) order at construction, not Map.copyOf.
        details = MapOrderCanonicalizer.sortedUnmodifiableCopy(details);
    }

    private static String required(String value, String label) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(label + " is required");
        }
        return value.trim();
    }
}
