package io.effective.retrieval.core.runtime.fixcontext;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeMap;

/**
 * Feature 168 (FR-007, data-model §OmittedSection) — one honest cross-section omission record. Present in the
 * packet's {@code omitted} list for EXACTLY each section that was dropped WHOLE to fit the token budget (zero
 * false positives, zero misses — SC-002). Never silent.
 *
 * <p><b>All-or-nothing (I2):</b> sections are included whole or omitted whole — the budget packer never trims
 * individual elements within a kept section, so {@code omittedCount} is ALWAYS the FULL section element count
 * (there is NO partial M−N remainder).
 *
 * @param section          the dropped section name (the sort key for the {@code omitted} list)
 * @param omittedCount     the FULL section element count (whole section dropped; no partial remainder)
 * @param followupTool     a SHIPPED ER tool/command to re-fetch the whole section
 * @param followupArgs     concrete args resolvable from packet content; emitted in SORTED-key order (D7)
 * @param underlyingStatus echoed when the omission is due to an underlying non-ok (e.g. recommend_tests
 *                         {@code not_indexed}); {@code null} otherwise
 */
public record OmittedSection(
        String section,
        int omittedCount,
        String followupTool,
        Map<String, Object> followupArgs,
        String underlyingStatus
) {
    public OmittedSection {
        // Sorted-key emission for byte-identity (D7/I3): copy into a TreeMap-ordered LinkedHashMap.
        followupArgs = sortedCopy(followupArgs);
    }

    /** Convenience for the common case (no underlying non-ok status). */
    public OmittedSection(String section, int omittedCount, String followupTool, Map<String, Object> followupArgs) {
        this(section, omittedCount, followupTool, followupArgs, null);
    }

    static Map<String, Object> sortedCopy(Map<String, Object> map) {
        if (map == null || map.isEmpty()) {
            return Map.of();
        }
        return new LinkedHashMap<>(new TreeMap<>(map));
    }
}
