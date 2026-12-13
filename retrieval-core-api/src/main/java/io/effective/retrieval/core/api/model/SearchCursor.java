package io.effective.retrieval.core.api.model;

public record SearchCursor(
        int version,
        String generationId,
        String parameterFingerprint,
        int offset
) {
    public static final int CURRENT_VERSION = 1;

    public SearchCursor {
        if (version != CURRENT_VERSION) {
            throw new IllegalArgumentException("unsupported search cursor version");
        }
        if (generationId == null || generationId.isBlank()) {
            throw new IllegalArgumentException("generationId is required");
        }
        generationId = generationId.trim();
        if (parameterFingerprint == null || parameterFingerprint.isBlank()) {
            throw new IllegalArgumentException("parameterFingerprint is required");
        }
        parameterFingerprint = parameterFingerprint.trim();
        if (offset < 0) {
            throw new IllegalArgumentException("offset must be non-negative");
        }
    }
}
