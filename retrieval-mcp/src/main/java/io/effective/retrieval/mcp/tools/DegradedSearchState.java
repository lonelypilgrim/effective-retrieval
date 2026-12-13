package io.effective.retrieval.mcp.tools;

import io.effective.retrieval.core.api.model.RetrievalStatus;
import io.effective.retrieval.core.runtime.index.DegradationCauses;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Feature 533 (US2, FR-007 to FR-010): the degraded state on a search payload.
 *
 * <p>{@code search_artifacts} and {@code structural_search} carried only {@code generationId}, so an agent searching
 * a {@code PARTIAL} or {@code INVALID} index was not told. When the status the call read is degraded, this inserts
 * {@code freshness} and {@code degradedCauses} directly after {@code generationId}. Otherwise it returns the payload
 * it was given, so a clean or {@code STALE} reply is byte-identical to before (feature 498's response economy).
 */
public final class DegradedSearchState {

    private DegradedSearchState() {
    }

    public static Map<String, Object> decorate(Map<String, Object> payload, RetrievalStatus status) {
        List<String> causes = DegradationCauses.of(status);
        if (causes.isEmpty() || payload == null || !payload.containsKey("generationId")) {
            return payload;
        }
        Map<String, Object> decorated = new LinkedHashMap<>();
        for (Map.Entry<String, Object> entry : payload.entrySet()) {
            decorated.put(entry.getKey(), entry.getValue());
            if ("generationId".equals(entry.getKey())) {
                decorated.put("freshness", status.freshness());
                decorated.put("degradedCauses", causes);
            }
        }
        return decorated;
    }
}
