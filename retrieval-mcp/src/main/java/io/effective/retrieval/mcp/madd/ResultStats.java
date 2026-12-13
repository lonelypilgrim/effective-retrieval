package io.effective.retrieval.mcp.madd;

import java.util.List;
import java.util.Map;

/**
 * Feature 179 (R3 / FR-021/FR-022) — typed stats extracted from the parsed compact payload tree
 * (NOT reflection), plus the size stats computed at the seam. NEVER carries an {@code accuracy}
 * field (FR-022). Maps/lists are nullable-when-absent; a {@code null} field is omitted from the
 * envelope (compaction drops empties).
 *
 * @param resultCounts {@code total/returned/hasMore/omittedCount/cursor} (when present)
 * @param confidenceBands band → count (when present)
 * @param evidenceCoverage e.g. withEvidence/withoutEvidence (when present)
 * @param candidateStats free-form candidate stats (when present)
 * @param diagnosticRisk free-form risk summary (when present)
 * @param diagnostics list of {@code {code,severity,message}} (when present)
 * @param hints list of {@code {suggestedPatch,expectedEffect}} (when present)
 */
public record ResultStats(
        Map<String, Object> resultCounts,
        Map<String, Object> confidenceBands,
        Map<String, Object> evidenceCoverage,
        Map<String, Object> candidateStats,
        Map<String, Object> diagnosticRisk,
        List<Map<String, Object>> diagnostics,
        List<Map<String, Object>> hints
) {
    public static ResultStats empty() {
        return new ResultStats(null, null, null, null, null, null, null);
    }
}
