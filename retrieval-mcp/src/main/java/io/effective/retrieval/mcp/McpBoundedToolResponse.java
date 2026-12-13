package io.effective.retrieval.mcp;

import java.util.List;

public record McpBoundedToolResponse(
        boolean truncated,
        Object result,
        String summary,
        McpTruncationMetadata truncation,
        List<McpGatewayDiagnostic> diagnostics,
        List<McpFollowUpHint> followUpHints
) {
    public McpBoundedToolResponse {
        if (!truncated) {
            throw new IllegalArgumentException("bounded tool response is only used for truncated responses");
        }
        if (summary == null || summary.isBlank()) {
            throw new IllegalArgumentException("summary is required");
        }
        if (truncation == null) {
            throw new IllegalArgumentException("truncation is required");
        }
        diagnostics = List.copyOf(diagnostics == null ? List.of() : diagnostics);
        followUpHints = List.copyOf(followUpHints == null ? List.of() : followUpHints);
    }

    public static McpBoundedToolResponse truncated(
            Object result,
            String summary,
            McpTruncationMetadata truncation,
            List<McpGatewayDiagnostic> diagnostics,
            List<McpFollowUpHint> followUpHints
    ) {
        return new McpBoundedToolResponse(true, result, summary, truncation, diagnostics, followUpHints);
    }
}
