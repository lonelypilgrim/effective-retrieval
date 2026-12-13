package io.effective.retrieval.mcp;

public record McpTruncationMetadata(
        int maxResponseSize,
        int measuredOriginalSize,
        int returnedSize,
        String sizeUnit,
        String reason,
        int droppedResults
) {
    public McpTruncationMetadata {
        if (maxResponseSize <= 0) {
            throw new IllegalArgumentException("maxResponseSize must be positive");
        }
        if (measuredOriginalSize < 0 || returnedSize < 0 || droppedResults < 0) {
            throw new IllegalArgumentException("sizes and droppedResults must be non-negative");
        }
        if (sizeUnit == null || sizeUnit.isBlank()) {
            throw new IllegalArgumentException("sizeUnit is required");
        }
        if (reason == null || reason.isBlank()) {
            throw new IllegalArgumentException("reason is required");
        }
    }
}
