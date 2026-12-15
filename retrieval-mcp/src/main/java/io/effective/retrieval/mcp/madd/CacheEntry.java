package io.effective.retrieval.mcp.madd;

import java.util.List;

/**
 * Feature 179 (data-model / FR-012) — one immutable cached unit. Published atomically by a single
 * {@link McpResultCache} {@code put}; a reader sees a complete entry or {@code null}, never a torn
 * entry (FR-014). The {@code compressedBytes} are GZIP of the {@code ResponseJson.toJson} UTF-8
 * bytes (FR-013/FR-016); {@code uncompressedByteSize} == the deferred envelope's
 * {@code meta.size.bytes} (FR-010).
 */
public record CacheEntry(
        String handle,
        String toolName,
        String inputFingerprint,
        String bindingKey,
        String artifactGenerationId,
        String graphGenerationId,
        CacheMode cacheMode,
        boolean sourceCached,
        byte[] compressedBytes,
        int uncompressedByteSize,
        int originMaxResponseSize,
        List<String> sectionKeys,
        ResultStats stats,
        long createdAtMillis,
        long expiryMillis,
        EpochGuard epochGuard
) {
    /** Absent for other tools. A present guard with null value means no published receipt at read time. */
    public record EpochGuard(String value) {}

    public CacheEntry(String handle, String toolName, String inputFingerprint, String bindingKey,
            String artifactGenerationId, String graphGenerationId, CacheMode cacheMode, boolean sourceCached,
            byte[] compressedBytes, int uncompressedByteSize, int originMaxResponseSize, List<String> sectionKeys,
            ResultStats stats, long createdAtMillis, long expiryMillis) {
        this(handle, toolName, inputFingerprint, bindingKey, artifactGenerationId, graphGenerationId, cacheMode,
                sourceCached, compressedBytes, uncompressedByteSize, originMaxResponseSize, sectionKeys, stats,
                createdAtMillis, expiryMillis, null);
    }

    public CacheEntry {
        sectionKeys = List.copyOf(sectionKeys == null ? List.of() : sectionKeys);
    }

    /** {@code index:<artifactGenerationId>:<graphGenerationId>} (FR-030). */
    public String snapshotId() {
        return SnapshotId.of(artifactGenerationId, graphGenerationId);
    }

    /** Returns a copy with a new sliding-TTL expiry, leaving every other field unchanged (FR-015). */
    public CacheEntry withExpiry(long newExpiryMillis) {
        return new CacheEntry(handle, toolName, inputFingerprint, bindingKey, artifactGenerationId,
                graphGenerationId, cacheMode, sourceCached, compressedBytes, uncompressedByteSize,
                originMaxResponseSize, sectionKeys, stats, createdAtMillis, newExpiryMillis, epochGuard);
    }
}
