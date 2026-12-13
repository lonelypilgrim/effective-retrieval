package io.effective.retrieval.index.lucene;

import static io.effective.retrieval.index.lucene.LuceneArtifactSearchFixtures.DEFAULT_CONTROLS;
import static io.effective.retrieval.index.lucene.LuceneArtifactSearchFixtures.artifact;
import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.MatchPhase;
import io.effective.retrieval.core.api.model.RankedResult;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Feature 054 task T014 (SC-009).
 *
 * <p>Coverage gate for FR-008: pins one concrete query case where today's
 * removed {@code RetrievalService.java:602-603} "Query-local BM25 text
 * match" branch would have produced a result AND Lucene's BM25 phase
 * (at {@code LuceneArtifactSearch.java:447}) produces the same result on
 * the same corpus. Without this coverage proof, FR-008's deletion is an
 * observable contract change beyond what the spec acknowledges.
 *
 * <p>The case (from research.md §5): an artifact whose {@code searchableText}
 * is {@code "transferAmount handleRequest"}. Query {@code "transferamount"}
 * (lowercase). Legacy {@code .toLowerCase().contains(query)} matched.
 * Lucene's {@code StandardAnalyzer} tokenizes both the searchableText and
 * the query to lowercase tokens, and BM25 matches the shared
 * {@code "transferamount"} token. Both paths produce a match.
 */
class LuceneArtifactSearchSc009CoverageTest {

    @Test
    void luceneBm25PhaseMatchesTokenAlignedSearchableTextQuery() {
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        // Fixture: artifact whose `name` and `qualifiedName` are unrelated to
        // the query token (so the deterministic probe phase doesn't match
        // first), but whose `searchableText` contains the query token.
        // This isolates the BM25 phase as the only path to a match —
        // mirroring the conditions under which the legacy
        // RetrievalService.java:602-603 branch was the only matcher.
        search.index(List.of(
                artifact("java.method:com.example.PaymentService.process",
                        "java.method", "payments", "process",
                        "com.example.PaymentService.process",
                        "transferAmount handleRequest dispatchOrder",
                        "src/main/java/PaymentService.java:L42-L60")));

        // Query "transferamount" — lowercase substring of searchableText's
        // "transferAmount" token. The legacy RetrievalService.java:602-603
        // branch would have matched via .toLowerCase().contains(). Lucene's
        // BM25 phase matches via StandardAnalyzer token matching on the
        // indexed searchableText field.
        List<RankedResult> results = search.search("transferamount", null, null, DEFAULT_CONTROLS);

        // T014 / SC-009 coverage proven: Lucene BM25 phase returns the
        // artifact for a query that previously matched only via the deleted
        // RetrievalService branch.
        assertThat(results).hasSize(1);
        RankedResult result = results.get(0);
        assertThat(result.artifactId())
                .isEqualTo("java.method:com.example.PaymentService.process");
        assertThat(result.matchPhase()).isEqualTo(MatchPhase.BM25);
        assertThat(result.matchedFields()).containsExactly("searchableText");
    }
}
