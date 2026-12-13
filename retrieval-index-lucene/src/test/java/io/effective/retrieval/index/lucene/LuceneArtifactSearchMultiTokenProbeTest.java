package io.effective.retrieval.index.lucene;

import static io.effective.retrieval.index.lucene.LuceneArtifactSearchFixtures.DEFAULT_CONTROLS;
import static io.effective.retrieval.index.lucene.LuceneArtifactSearchFixtures.artifact;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import io.effective.retrieval.core.api.model.MatchPhase;
import io.effective.retrieval.core.api.model.RankedResult;
import java.util.List;
import org.junit.jupiter.api.Test;

class LuceneArtifactSearchMultiTokenProbeTest {

    @Test
    void exactNameAndAllNonLeadingTokensInBodyRanksFirstAtScoreOneAndShortCircuitsBm25() {
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.index(List.of(
                artifact("java.class:com.example.OrderService", "java.class", "orders", "OrderService",
                        "com.example.OrderService", "OrderService listAll customers",
                        "src/main/java/com/example/OrderService.java"),
                artifact("java.class:com.example.LoggerImpl", "java.class", "logging", "LoggerImpl",
                        "com.example.LoggerImpl", "LoggerImpl OrderService listAll trace event",
                        "src/main/java/com/example/LoggerImpl.java")), "generation-040");

        List<RankedResult> results = search.search("OrderService listAll", null, null, DEFAULT_CONTROLS);

        // Per FR-005, BM25 fallback MUST NOT run when the multi-token probe
        // returns ≥1 result. So LoggerImpl (which only matches BM25) is not
        // returned at all — the rank-1 OrderService is the entire result set.
        assertThat(results).hasSize(1);
        assertThat(results.get(0).artifactId()).isEqualTo("java.class:com.example.OrderService");
        assertThat(results.get(0).matchPhase()).isEqualTo(MatchPhase.PROBE);
        assertThat(results.get(0).score()).isCloseTo(1.0, within(0.001));
        assertThat(results.get(0).explanation()).contains("Multi-token structural probe");
    }

    @Test
    void containsTierScoreIsBandedWhenLeadingTokenIsInteriorSubstringOfSimpleName() {
        // 119 re-baseline (was a flat 0.9, FR-003/D5): the leading token "orderservice" is an
        // interior substring of the simple type "userorderservice" → type CONTAINS band (0.75); the
        // member token "listall" is not in the type name → member NONE. The candidate still ranks.
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.index(List.of(
                artifact("java.class:com.example.UserOrderService", "java.class", "orders", "UserOrderService",
                        "com.example.UserOrderService", "UserOrderService listAll customers",
                        "src/main/java/com/example/UserOrderService.java")), "generation-040");

        List<RankedResult> results = search.search("orderservice listall", null, null, DEFAULT_CONTROLS);

        RankedResult first = results.get(0);
        assertThat(first.artifactId()).isEqualTo("java.class:com.example.UserOrderService");
        assertThat(first.matchPhase()).isEqualTo(MatchPhase.PROBE);
        assertThat(first.score()).isCloseTo(0.75, within(0.001));
        assertThat(first.explanation()).contains("type CONTAINS");
    }

    @Test
    void containsTierRanksAboveBm25CandidateThatOnlyMatchesViaSearchableText() {
        // US1 scenario 2: artifact A with nameNormalized containing the
        // leading token AND searchableText containing the remaining tokens
        // wins via the type CONTAINS band (0.75; 119 re-baseline of the prior 0.9).
        // Artifact B that lacks the name match would BM25-rank — but the probe
        // short-circuits BM25 entirely when it returns ≥1 result. The
        // structural-correct candidate A is the sole returned result.
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.index(List.of(
                artifact("java.class:com.example.UserOrderService", "java.class", "orders", "UserOrderService",
                        "com.example.UserOrderService", "UserOrderService listAll customers",
                        "src/main/java/com/example/UserOrderService.java"),
                artifact("java.class:com.example.LoggerImpl", "java.class", "logging", "LoggerImpl",
                        "com.example.LoggerImpl", "LoggerImpl orderservice listall trace event",
                        "src/main/java/com/example/LoggerImpl.java")), "generation-040");

        List<RankedResult> results = search.search("orderservice listall", null, null, DEFAULT_CONTROLS);

        assertThat(results).hasSize(1);
        assertThat(results.get(0).artifactId()).isEqualTo("java.class:com.example.UserOrderService");
        assertThat(results.get(0).matchPhase()).isEqualTo(MatchPhase.PROBE);
        assertThat(results.get(0).score()).isCloseTo(0.75, within(0.001));
    }

    @Test
    void multiTokenProbeReturningZeroFallsBackToBm25() {
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.index(List.of(
                artifact("java.class:com.example.LoggerImpl", "java.class", "logging", "LoggerImpl",
                        "com.example.LoggerImpl", "LoggerImpl orderservice listall trace event",
                        "src/main/java/com/example/LoggerImpl.java")), "generation-040");

        List<RankedResult> results = search.search("orderservice listall", null, null, DEFAULT_CONTROLS);

        assertThat(results).hasSize(1);
        assertThat(results.get(0).artifactId()).isEqualTo("java.class:com.example.LoggerImpl");
        assertThat(results.get(0).matchPhase()).isEqualTo(MatchPhase.BM25);
    }

    @Test
    void nameMatchButMissingNonLeadingTokenExcludesCandidateFromProbe() {
        // RefundProcessor's name shares no constituent splits with "OrderService"
        // (order/service), so the 052 FR-002 split-wildcard branch cannot promote
        // it. Combined with the missing non-leading token "unrelated" in
        // OrderService's searchableText, both artifacts are excluded from the
        // multi-token probe and fall through to BM25.
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.index(List.of(
                artifact("java.class:com.example.OrderService", "java.class", "orders", "OrderService",
                        "com.example.OrderService", "OrderService listAll customers",
                        "src/main/java/com/example/OrderService.java"),
                artifact("java.class:com.example.RefundProcessor", "java.class", "payments", "RefundProcessor",
                        "com.example.RefundProcessor", "RefundProcessor OrderService unrelated",
                        "src/main/java/com/example/RefundProcessor.java")), "generation-040");

        List<RankedResult> results = search.search("OrderService unrelated", null, null, DEFAULT_CONTROLS);

        assertThat(results).hasSize(2);
        assertThat(results).allMatch(r -> r.matchPhase() == MatchPhase.BM25);
    }

    @Test
    void singleTokenQueryIsUnchangedByMultiTokenProbe() {
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.index(List.of(
                artifact("java.class:com.example.OrderService", "java.class", "orders", "OrderService",
                        "com.example.OrderService", "OrderService listAll customers",
                        "src/main/java/com/example/OrderService.java")), "generation-040");

        List<RankedResult> results = search.search("OrderService", null, null, DEFAULT_CONTROLS);

        assertThat(results).hasSize(1);
        assertThat(results.get(0).matchPhase()).isEqualTo(MatchPhase.PROBE);
        assertThat(results.get(0).score()).isCloseTo(1.0, within(0.001));
        assertThat(results.get(0).explanation()).isEqualTo("Deterministic identifier probe matched");
    }

    @Test
    void duplicateTokensInQueryAreDeduplicatedBeforeAllPresentFilter() {
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.index(List.of(
                artifact("java.class:com.example.OrderService", "java.class", "orders", "OrderService",
                        "com.example.OrderService", "OrderService receives one order entry",
                        "src/main/java/com/example/OrderService.java")), "generation-040");

        // searchableText contains "order" exactly once (as part of "orders"
        // tokenized by Lucene's StandardAnalyzer the form will be "order").
        // The query repeats "order" twice — dedup makes single-occurrence
        // satisfy the filter.
        List<RankedResult> results = search.search("OrderService order order", null, null, DEFAULT_CONTROLS);

        assertThat(results).hasSize(1);
        assertThat(results.get(0).artifactId()).isEqualTo("java.class:com.example.OrderService");
        assertThat(results.get(0).matchPhase()).isEqualTo(MatchPhase.PROBE);
        assertThat(results.get(0).score()).isCloseTo(1.0, within(0.001));
    }
}
