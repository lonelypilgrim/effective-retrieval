package io.effective.retrieval.mcp.madd;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Feature 179 (FR-017–FR-020) — the small uniform MADD envelope returned for deferral and for
 * handle reads. Built as a {@link Map} so it flows through the shared {@code ResponseJson} compact
 * choke point and validates against {@code deferred_delivery_envelope.schema.json}. NEVER carries
 * the result {@code data} payload when {@code status=deferred} (FR-020); carries {@code snapshotId}
 * on EVERY envelope (FR-030); targets under 8 KiB (FR-019).
 */
public final class DeferredDeliveryEnvelope {

    private DeferredDeliveryEnvelope() {
    }

    /**
     * Size stats computed at the seam (FR-021): exact bytes, threshold, hard limit, token estimate,
     * and the derived boolean flags.
     */
    public record SizeStats(
            int bytes,
            int directDeliveryThreshold,
            int limit,
            int tokenEstimate,
            boolean wouldExceedDirectThreshold,
            boolean wouldExceedHardLimit,
            boolean canDeliverFullWithoutTruncation
    ) {
        public Map<String, Object> toMap() {
            Map<String, Object> size = new LinkedHashMap<>();
            size.put("bytes", bytes);
            size.put("directDeliveryThreshold", directDeliveryThreshold);
            size.put("limit", limit);
            size.put("tokenEstimate", tokenEstimate);
            size.put("wouldExceedDirectThreshold", wouldExceedDirectThreshold);
            size.put("wouldExceedHardLimit", wouldExceedHardLimit);
            size.put("canDeliverFullWithoutTruncation", canDeliverFullWithoutTruncation);
            return size;
        }
    }

    /** Builds a {@code deferred} envelope (FR-017/FR-018/FR-020): NO result data. */
    public static Map<String, Object> deferred(
            String handle,
            String snapshotId,
            String toolName,
            String deliveryPolicy,
            CacheMode cacheMode,
            boolean sourceCached,
            SizeStats size,
            ResultStats stats
    ) {
        Map<String, Object> envelope = base("deferred", snapshotId);
        envelope.put("resultHandle", handle);
        envelope.put("meta", meta(toolName, deliveryPolicy, cacheMode, sourceCached, size, stats, null, null));
        return envelope;
    }

    /** Builds an error/limitation envelope ({@code not_found}/{@code expired}/{@code stale}/...). */
    public static Map<String, Object> errorStatus(
            String status,
            String handle,
            String snapshotId,
            String toolName,
            String deliveryPolicy,
            SizeStats size,
            Map<String, Object> suggestedFreshCall,
            String message
    ) {
        Map<String, Object> envelope = base(status, snapshotId);
        if (handle != null) {
            envelope.put("resultHandle", handle);
        }
        Map<String, Object> meta = baseMeta(toolName, deliveryPolicy, size);
        if (suggestedFreshCall != null) {
            meta.put("suggestedFreshCall", suggestedFreshCall);
        }
        if (message != null) {
            List<Map<String, Object>> diags = new ArrayList<>();
            Map<String, Object> diag = new LinkedHashMap<>();
            diag.put("code", "madd." + status);
            diag.put("severity", "WARN");
            diag.put("message", message);
            diags.add(diag);
            meta.put("diagnostics", diags);
        }
        envelope.put("meta", meta);
        return envelope;
    }

    private static Map<String, Object> base(String status, String snapshotId) {
        Map<String, Object> envelope = new LinkedHashMap<>();
        envelope.put("status", status);
        envelope.put("snapshotId", snapshotId);
        return envelope;
    }

    private static Map<String, Object> baseMeta(String toolName, String deliveryPolicy, SizeStats size) {
        Map<String, Object> meta = new LinkedHashMap<>();
        meta.put("tool", toolName);
        meta.put("deliveryPolicy", deliveryPolicy);
        if (size != null) {
            meta.put("size", size.toMap());
        }
        return meta;
    }

    private static Map<String, Object> meta(
            String toolName,
            String deliveryPolicy,
            CacheMode cacheMode,
            boolean sourceCached,
            SizeStats size,
            ResultStats stats,
            Map<String, Object> truncation,
            Map<String, Object> suggestedFreshCall
    ) {
        Map<String, Object> meta = new LinkedHashMap<>();
        meta.put("tool", toolName);
        meta.put("deliveryPolicy", deliveryPolicy);
        if (cacheMode != null) {
            meta.put("cacheMode", cacheMode.wire());
        }
        meta.put("sourceCached", sourceCached);
        if (size != null) {
            meta.put("size", size.toMap());
        }
        if (stats != null) {
            if (stats.resultCounts() != null) {
                meta.put("result", stats.resultCounts());
            }
            Map<String, Object> quality = quality(stats);
            if (!quality.isEmpty()) {
                meta.put("quality", quality);
            }
            if (stats.diagnostics() != null) {
                meta.put("diagnostics", stats.diagnostics());
            }
            if (stats.hints() != null) {
                meta.put("hints", stats.hints());
            }
        }
        if (truncation != null) {
            meta.put("truncation", truncation);
        }
        if (suggestedFreshCall != null) {
            meta.put("suggestedFreshCall", suggestedFreshCall);
        }
        return meta;
    }

    private static Map<String, Object> quality(ResultStats stats) {
        Map<String, Object> quality = new LinkedHashMap<>();
        if (stats.confidenceBands() != null) {
            quality.put("confidenceBands", stats.confidenceBands());
        }
        if (stats.evidenceCoverage() != null) {
            quality.put("evidenceCoverage", stats.evidenceCoverage());
        }
        if (stats.candidateStats() != null) {
            quality.put("candidateStats", stats.candidateStats());
        }
        if (stats.diagnosticRisk() != null) {
            quality.put("diagnosticRisk", stats.diagnosticRisk());
        }
        return quality;
    }
}
