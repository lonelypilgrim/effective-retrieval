package io.effective.retrieval.mcp.madd;

/**
 * Feature 179 (R5 / FR-006/013/015/039) — the single config seam for MADD: the per-tool
 * direct-delivery threshold, cache bounds (entry count + aggregate compressed bytes), the
 * sliding/absolute TTL, and the {@code autoDefaultEnabled} gate.
 *
 * <p>Feature 187 (179-FU, FR-012): the shipped {@link #defaults()} now set
 * {@code autoDefaultEnabled = true}. The 179 FR-040 narrow-vs-expand scorecard
 * ({@code NarrowVsExpandScorecardHarnessTest}, retrieval-tests) PASSED, AUTHORIZING the flip, and 187
 * removed the contract blocker by giving every MADD deferring tool an
 * {@code outputSchema = oneOf(direct, deferred-envelope)} so an auto-deferred response no longer
 * violates its own published contract. An absent {@code deliveryPolicy} therefore resolves to
 * {@code auto} and over-threshold results defer behind a {@code resultHandle} instead of
 * hard-truncating (a lossless handle beats a hard truncation). The per-tool direct-delivery threshold
 * is {@code min(toolMaxResponseSize/2, globalThresholdCapBytes=32768)} where {@code toolMaxResponseSize}
 * is the tool's STATIC descriptor value ({@code PluginToolDescriptor.maxResponseSize()}, read in
 * {@code MaddDeliveryDecision.deliver}) — NOT the per-call request {@code maxResponseSize}, which bounds
 * only the tool's own internal truncation and never feeds the MADD decision. Since every deferring
 * tool's static descriptor size is &ge; 65536, the cap dominates and the effective threshold is 32768
 * for all of them. (187 FR-017: the OpenMRS drift gate confirmed ZERO served drift on the suite — no
 * op's payload reaches 32768, including ops 095/096 which pass a small per-call {@code maxResponseSize}
 * that does NOT lower the MADD threshold. The plan-critique hypothesis that op 095 would defer was
 * empirically refuted by that gate.)
 *
 * <p>All fields are configurable via MCP server options; the defaults here match analysis §5.
 */
public record MaddConfig(
        int globalThresholdCapBytes,
        int maxEntries,
        long maxCompressedBytes,
        long baseTtlMillis,
        long absoluteCapMillis,
        boolean autoDefaultEnabled
) {
    /** Global hard cap on the direct-delivery threshold (FR-006). */
    public static final int DEFAULT_GLOBAL_THRESHOLD_CAP = 32_768;
    public static final int DEFAULT_MAX_ENTRIES = 64;
    public static final long DEFAULT_MAX_COMPRESSED_BYTES = 32L * 1024 * 1024;
    public static final long DEFAULT_BASE_TTL_MILLIS = 5L * 60 * 1000;
    public static final long DEFAULT_ABSOLUTE_CAP_MILLIS = 15L * 60 * 1000;

    public MaddConfig {
        if (globalThresholdCapBytes <= 0) {
            throw new IllegalArgumentException("globalThresholdCapBytes must be positive");
        }
        if (maxEntries <= 0) {
            throw new IllegalArgumentException("maxEntries must be positive");
        }
        if (maxCompressedBytes <= 0) {
            throw new IllegalArgumentException("maxCompressedBytes must be positive");
        }
        if (baseTtlMillis <= 0) {
            throw new IllegalArgumentException("baseTtlMillis must be positive");
        }
        if (absoluteCapMillis < baseTtlMillis) {
            throw new IllegalArgumentException("absoluteCapMillis must be >= baseTtlMillis");
        }
    }

    /**
     * The default config. {@code autoDefaultEnabled = true} (187 FR-012): auto-deferral is the
     * sanctioned default now that the FR-040 scorecard passed and every deferring tool publishes the
     * {@code oneOf(direct, deferred)} output contract. The MADD threshold uses the tool's STATIC
     * descriptor {@code maxResponseSize} (capped at 32768), NOT the per-call request value, so the
     * flip produced ZERO served drift on the OpenMRS suite (no op reaches the 32768 threshold).
     */
    public static MaddConfig defaults() {
        return new MaddConfig(
                DEFAULT_GLOBAL_THRESHOLD_CAP,
                DEFAULT_MAX_ENTRIES,
                DEFAULT_MAX_COMPRESSED_BYTES,
                DEFAULT_BASE_TTL_MILLIS,
                DEFAULT_ABSOLUTE_CAP_MILLIS,
                true);
    }

    /**
     * The per-tool direct-delivery threshold (FR-006): {@code min(maxResponseSize / 2, cap)}.
     * Separate from the hard {@code maxResponseSize}.
     */
    public int directThresholdBytes(int toolMaxResponseSize) {
        if (toolMaxResponseSize <= 0) {
            throw new IllegalArgumentException("toolMaxResponseSize must be positive");
        }
        return Math.min(toolMaxResponseSize / 2, globalThresholdCapBytes);
    }
}
