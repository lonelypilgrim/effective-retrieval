package io.effective.retrieval.core.api.model;

import java.util.List;

/**
 * Closed diagnostic codes for core-owned flow explanation behavior.
 */
public final class FlowDiagnosticCodes {
    public static final String INVALID_ENTRY_ID = "flow.invalid_entry_id";
    public static final String NOT_INDEXED = "flow.not_indexed";
    public static final String GRAPH_UNAVAILABLE = "flow.graph_unavailable";
    public static final String ENTRY_NOT_FOUND = "flow.entry_not_found";
    public static final String NO_DOWNSTREAM_FLOW = "flow.no_downstream_flow";
    public static final String CYCLE_DETECTED = "flow.cycle_detected";
    public static final String DUPLICATE_PATH_SKIPPED = "flow.duplicate_path_skipped";
    public static final String CONFIDENCE_FILTERED = "flow.confidence_filtered";
    public static final String RESPONSE_TRUNCATED = "flow.response_truncated";
    public static final String RESPONSE_ITEM_EXCEEDS_BOUND = "flow.response_item_exceeds_bound";
    public static final String INVALID_CURSOR = "flow.invalid_cursor";
    public static final String MISSING_ARTIFACT_DETAIL = "flow.missing_artifact_detail";
    public static final String MISSING_EVIDENCE = "flow.missing_evidence";
    /** Feature 072 — the dataStoresReached list was capped at maxResults. */
    public static final String DATA_STORES_TRUNCATED = "flow.data_stores_truncated";

    private static final List<String> ALL = List.of(
            INVALID_ENTRY_ID,
            NOT_INDEXED,
            GRAPH_UNAVAILABLE,
            ENTRY_NOT_FOUND,
            NO_DOWNSTREAM_FLOW,
            CYCLE_DETECTED,
            DUPLICATE_PATH_SKIPPED,
            CONFIDENCE_FILTERED,
            RESPONSE_TRUNCATED,
            RESPONSE_ITEM_EXCEEDS_BOUND,
            INVALID_CURSOR,
            MISSING_ARTIFACT_DETAIL,
            MISSING_EVIDENCE,
            DATA_STORES_TRUNCATED
    );

    private FlowDiagnosticCodes() {
    }

    public static List<String> all() {
        return ALL;
    }
}
