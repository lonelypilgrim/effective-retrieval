package io.effective.retrieval.index.lucene;

import java.util.List;

/**
 * Feature 292 — Lucene-layer resolve hit set. {@code luceneCollectorTruncated} is {@code true} when the
 * internal collector cap was reached before all index matches were materialized (honesty signal for bare-name
 * queries); production default cap is unbounded so post-filters always see the full hit set per plan §3.
 */
public record ResolveSymbolCandidateHits(List<ResolveCandidate> candidates, boolean luceneCollectorTruncated) {

    public static ResolveSymbolCandidateHits empty() {
        return new ResolveSymbolCandidateHits(List.of(), false);
    }
}
