package io.effective.retrieval.core.runtime.service.resolve;

import java.util.List;

/** Feature 292 (FR-017) — closed, stable, namespaced resolve_symbol diagnostic codes. */
public final class ResolveDiagnosticCodes {

    public static final String NO_MATCH = "resolve.no_match";
    public static final String BLANK_NAME = "resolve.blank_name";
    public static final String INVALID_KIND = "resolve.invalid_kind";
    public static final String INDEX_UNAVAILABLE = "resolve.index_unavailable";
    public static final String LIMIT_CLAMPED = "resolve.limit_clamped";
    public static final String CANDIDATE_SCAN_TRUNCATED = "resolve.candidate_scan_truncated";
    /** Feature 515 (FR-005): a declared bound cut the token near-miss read. */
    public static final String TOKEN_NEAR_MISS_SCAN_TRUNCATED = "resolve.token_near_miss_scan_truncated";

    private static final List<String> ALL = List.of(
            NO_MATCH, BLANK_NAME, INVALID_KIND, INDEX_UNAVAILABLE, LIMIT_CLAMPED, CANDIDATE_SCAN_TRUNCATED,
            TOKEN_NEAR_MISS_SCAN_TRUNCATED);

    private ResolveDiagnosticCodes() {
    }

    /** The complete closed set (catalog/contract drift guards). */
    public static List<String> all() {
        return ALL;
    }
}
