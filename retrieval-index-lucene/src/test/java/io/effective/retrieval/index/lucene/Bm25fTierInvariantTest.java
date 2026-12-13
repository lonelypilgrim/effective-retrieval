package io.effective.retrieval.index.lucene;

import static io.effective.retrieval.index.lucene.Bm25fFixtures.docSection;
import static io.effective.retrieval.index.lucene.Bm25fFixtures.indexOf;
import static io.effective.retrieval.index.lucene.Bm25fFixtures.search;
import static io.effective.retrieval.index.lucene.LuceneArtifactSearchFixtures.artifact;
import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.MatchPhase;
import io.effective.retrieval.core.api.model.RankedResult;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Feature 092 — User Story 2 tier invariants (FR-002): BM25F changes scoring ONLY within the BM25 tier.
 * The phaseOrder invariant (EXACT > PROBE > CONTENT > BM25) and the multi-token short-circuit early
 * return are untouched.
 */
class Bm25fTierInvariantTest {

    // T017: a mixed set with a deliberately high-scoring BM25F doc — every EXACT/PROBE row must still
    // precede every BM25 row regardless of BM25F score.
    @Test
    void allExactAndProbeRowsPrecedeEveryBm25RowRegardlessOfBm25fScore() {
        LuceneArtifactSearch search = indexOf(
                // EXACT/PROBE target: an artifact NAMED exactly like the query token.
                artifact("java.class:com.example.Throttle", "java.class", "m", "throttle",
                        "com.example.throttle", "throttle class body", "src/main/T.java"),
                // A doc.section whose HEADING repeats the token many times → very high BM25F score, but
                // still BM25 tier (name differs from the query).
                docSection("doc_hot", "Hot Doc", "throttle throttle throttle throttle throttle",
                        "Top > throttle throttle throttle throttle throttle",
                        List.of("throttle"), "throttle throttle throttle body mention"));

        List<RankedResult> results = search(search, "throttle");

        // The exact/probe name match is rank 1 (higher tier) even though the doc has a far higher raw
        // BM25F score.
        RankedResult top = results.get(0);
        assertThat(top.artifactId()).isEqualTo("java.class:com.example.Throttle");
        assertThat(top.matchPhase()).isIn(MatchPhase.EXACT, MatchPhase.PROBE);
        // Every non-BM25-tier row precedes every BM25 row.
        int lastHigherTier = -1;
        int firstBm25 = Integer.MAX_VALUE;
        for (int i = 0; i < results.size(); i++) {
            if (results.get(i).matchPhase() == MatchPhase.BM25) {
                firstBm25 = Math.min(firstBm25, i);
            } else {
                lastHigherTier = Math.max(lastHigherTier, i);
            }
        }
        assertThat(lastHigherTier).isLessThan(firstBm25);
    }

    // T018: a >=2-token query that the 119/125 multi-token probe satisfies returns at PROBE and never
    // reaches BM25F — identical to the pre-feature path.
    @Test
    void multiTokenShortCircuitReturnsAtProbeAndNeverReachesBm25() {
        LuceneArtifactSearch search = indexOf(
                artifact("java.method:com.example.OrderService#placeOrder", "java.method", "m", "placeOrder",
                        "com.example.OrderService#placeOrder", "place order method", "src/main/O.java"),
                artifact("java.class:com.example.OrderService", "java.class", "m", "OrderService",
                        "com.example.OrderService", "order service class", "src/main/O.java"));

        // A two-token member query that the containing-type join (125) resolves at PROBE.
        List<RankedResult> results = search.searchCandidates("OrderService placeOrder", null, null,
                Bm25fFixtures.CONTROLS);

        assertThat(results).isNotEmpty();
        assertThat(results).noneMatch(r -> r.matchPhase() == MatchPhase.BM25);
        assertThat(results.get(0).artifactId()).isEqualTo("java.method:com.example.OrderService#placeOrder");
    }
}
