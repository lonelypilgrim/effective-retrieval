package io.effective.retrieval.core.runtime.index.receipts;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.effective.retrieval.core.api.plugin.skip.SkipCategory;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeMap;

/**
 * Feature 533 (T018, D8, FR-012a): the census's summary of the generation's skip receipts, bound to the sidecar by
 * its sha256. Either {@code unavailableReason} is set and every other field but the schema version is null, or the
 * set is available and every field is set.
 *
 * @param schemaVersion the sidecar schema, {@code 1}
 * @param unavailableReason null when the set is available; otherwise why it is not (D10)
 * @param sidecarSha256 sha256 of the sidecar file's bytes
 * @param rowCount receipts
 * @param distinctFileCount distinct receipt paths
 * @param rowsByCategory every category's wire key, {@code 0} allowed
 * @param rowsByPlugin receipts per plugin id, sorted by id
 * @param unattributedByCategory every category's wire key: skips with no path under the root
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record ReceiptSummary(
        int schemaVersion,
        String unavailableReason,
        String sidecarSha256,
        Integer rowCount,
        Integer distinctFileCount,
        Map<String, Integer> rowsByCategory,
        Map<String, Integer> rowsByPlugin,
        Map<String, Integer> unattributedByCategory) {

    public static final int SCHEMA_VERSION = 1;
    public static final String SIDECAR_WRITE_FAILED = "sidecar_write_failed";

    /** D10: an incremental run could not carry the prior set forward, so it publishes none. */
    public static final String CARRY_FORWARD_UNAVAILABLE = "carry_forward_unavailable";

    public ReceiptSummary {
        if (unavailableReason == null && (sidecarSha256 == null || rowCount == null || distinctFileCount == null
                || rowsByCategory == null || rowsByPlugin == null || unattributedByCategory == null)) {
            throw new IllegalArgumentException("an available receipt summary carries every field");
        }
        if (unavailableReason != null && (sidecarSha256 != null || rowCount != null || distinctFileCount != null
                || rowsByCategory != null || rowsByPlugin != null || unattributedByCategory != null)) {
            throw new IllegalArgumentException("an unavailable receipt summary carries only its reason");
        }
        rowsByCategory = rowsByCategory == null ? null : inCategoryOrder(rowsByCategory);
        rowsByPlugin = rowsByPlugin == null ? null : java.util.Collections.unmodifiableMap(new TreeMap<>(rowsByPlugin));
        unattributedByCategory = unattributedByCategory == null ? null : inCategoryOrder(unattributedByCategory);
    }

    public static ReceiptSummary unavailable(String reason) {
        return new ReceiptSummary(SCHEMA_VERSION, reason, null, null, null, null, null, null);
    }

    /** The summary of {@code set}, whose sidecar bytes hash to {@code sha256}. */
    public static ReceiptSummary of(ReceiptSet set, String sha256) {
        Map<String, Integer> byCategory = zeroed();
        Map<String, Integer> byPlugin = new TreeMap<>();
        java.util.Set<String> paths = new java.util.HashSet<>();
        for (SkipReceipt receipt : set.receipts()) {
            byCategory.merge(receipt.category().wire(), 1, Integer::sum);
            byPlugin.merge(receipt.pluginId(), 1, Integer::sum);
            paths.add(receipt.path());
        }
        Map<String, Integer> unattributed = zeroed();
        set.unattributedTotals().forEach((category, count) -> unattributed.put(category.wire(), Math.toIntExact(count)));
        return new ReceiptSummary(SCHEMA_VERSION, null, sha256, set.receipts().size(), paths.size(), byCategory,
                byPlugin, unattributed);
    }

    public boolean available() {
        return unavailableReason == null;
    }

    /**
     * The category order, then any other key sorted: never {@code Map.copyOf}, whose iteration order changes from
     * one JVM to the next and would reach the manifest's bytes.
     */
    private static Map<String, Integer> inCategoryOrder(Map<String, Integer> counts) {
        Map<String, Integer> ordered = new LinkedHashMap<>();
        for (SkipCategory category : SkipCategory.values()) {
            if (counts.containsKey(category.wire())) {
                ordered.put(category.wire(), counts.get(category.wire()));
            }
        }
        new TreeMap<>(counts).forEach(ordered::putIfAbsent);
        return java.util.Collections.unmodifiableMap(ordered);
    }

    private static Map<String, Integer> zeroed() {
        Map<String, Integer> map = new LinkedHashMap<>();
        for (SkipCategory category : SkipCategory.values()) {
            map.put(category.wire(), 0);
        }
        return map;
    }
}
