package io.effective.retrieval.index.lucene;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.MatchPhase;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.RetrievalControls;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

import static io.effective.retrieval.index.lucene.LuceneArtifactSearchFixtures.DEFAULT_CONTROLS;
import static io.effective.retrieval.index.lucene.LuceneArtifactSearchFixtures.artifact;
import static org.assertj.core.api.Assertions.assertThat;

class LuceneArtifactSearchPhaseControlEdgeTest {
    @Test
    void exactArtifactIdStillRespectsKindAndModuleFilters() {
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.index(List.of(artifact("java.class:com.example.OrderService", "java.class", "orders",
                "OrderService", "com.example.OrderService",
                "order service text", "src/main/java/OrderService.java:L1-L9")));

        assertThat(search.search("java.class:com.example.orderservice", "java.class", "orders", DEFAULT_CONTROLS))
                .extracting(RankedResult::artifactId)
                .containsExactly("java.class:com.example.OrderService");
        assertThat(search.search("java.class:com.example.orderservice", "spring.bean", "orders", DEFAULT_CONTROLS))
                .isEmpty();
        assertThat(search.search("java.class:com.example.orderservice", "java.class", "billing", DEFAULT_CONTROLS))
                .isEmpty();
    }

    @Test
    void exactProbeNameAndQualifiedNameExposeOnlyTheMatchedIdentifierFields() {
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.index(List.of(
                artifact("java.class:com.example.OrderService", "java.class", "orders",
                        "OrderService", "com.example.OrderService",
                        "service text", "src/main/java/OrderService.java:L1-L9"),
                artifact("java.class:com.example.InvoiceService", "java.class", "billing",
                        "InvoiceService", "com.example.billing.SpecialLookup",
                        "invoice text", "src/main/java/InvoiceService.java:L1-L9")));

        List<RankedResult> nameMatch = search.search("orderservice", null, null, DEFAULT_CONTROLS);
        List<RankedResult> qualifiedMatch = search.search("com.example.billing.speciallookup", null, null,
                DEFAULT_CONTROLS);

        assertThat(nameMatch).extracting(RankedResult::artifactId)
                .containsExactly("java.class:com.example.OrderService");
        assertThat(nameMatch.getFirst().matchPhase()).isEqualTo(MatchPhase.PROBE);
        assertThat(nameMatch.getFirst().matchedFields()).containsExactly("name");
        assertThat(nameMatch.getFirst().score()).isEqualTo(1.0);
        assertThat(qualifiedMatch).extracting(RankedResult::artifactId)
                .containsExactly("java.class:com.example.InvoiceService");
        assertThat(qualifiedMatch.getFirst().matchPhase()).isEqualTo(MatchPhase.PROBE);
        assertThat(qualifiedMatch.getFirst().matchedFields()).containsExactly("qualifiedName");
        assertThat(qualifiedMatch.getFirst().score()).isEqualTo(1.0);
    }

    @Test
    void partialProbeCanReportNameAndQualifiedNameWhenBothStoredDisplaysContainQuery() {
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.index(List.of(artifact("java.class:com.example.LegacyOrderAdapter", "java.class", "orders",
                "LegacyOrderAdapter", "com.example.LegacyOrderAdapter",
                "legacy text", "src/main/java/LegacyOrderAdapter.java:L1-L9")));

        List<RankedResult> results = search.search("order", null, null, DEFAULT_CONTROLS);

        assertThat(results).hasSize(1);
        assertThat(results.getFirst().matchPhase()).isEqualTo(MatchPhase.PROBE);
        assertThat(results.getFirst().matchedFields()).containsExactly("name", "qualifiedName");
        assertThat(results.getFirst().score()).isEqualTo(0.85);
    }

    @Test
    void analyzerEmptyKeywordQueryDoesNotBrowseTheIndex() {
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.index(List.of(artifact("java.class:com.example.OrderService", "java.class", "orders",
                "OrderService", "com.example.OrderService",
                "the and or but", "src/main/java/OrderService.java:L1-L9")));

        assertThat(search.search("!!!", null, null, DEFAULT_CONTROLS)).isEmpty();
    }

    @Test
    void luceneSyntaxCharactersAreAnalyzedAsSimpleKeywordsForAgentSafety() {
        // Agent safety: Lucene metacharacters in the query MUST NOT raise parse
        // errors and the analyzer/expander pipeline still produces a usable BM25
        // query. After 052 the camelCase expansion of "findById" surfaces both
        // findById (full-match on "findbyid") and deleteById (matches the shared
        // splits "by"/"id") — findById still ranks first because its searchable
        // text contains the full "findbyid" token in addition to the splits.
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.index(List.of(
                artifact("java.method:com.example.OrderService#findById(String)", "java.method", "orders",
                        "findById", "com.example.OrderService#findById(String)",
                        "findbyid find by id order service", "src/main/java/OrderService.java:L40-L45"),
                artifact("java.method:com.example.OrderService#deleteById(String)", "java.method", "orders",
                        "deleteById", "com.example.OrderService#deleteById(String)",
                        "delete by id order service", "src/main/java/OrderService.java:L46-L52")));

        List<RankedResult> results = search.search("+findById()", "java.method", "orders", DEFAULT_CONTROLS);

        assertThat(results).extracting(RankedResult::artifactId).contains(
                "java.method:com.example.OrderService#findById(String)");
        assertThat(results.getFirst().artifactId()).isEqualTo(
                "java.method:com.example.OrderService#findById(String)");
        assertThat(results.getFirst().matchPhase()).isEqualTo(MatchPhase.BM25);
        assertThat(results.getFirst().matchedFields()).containsExactly("searchableText");
        assertThat(results.getFirst().score()).isEqualTo(1.0);
    }

    @Test
    void unmatchedKindWithNullControlsStillReturnsExactEmptyList() {
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.index(List.of(artifact("java.class:com.example.OrderService", "java.class", "orders",
                "OrderService", "com.example.OrderService",
                "order service", "src/main/java/OrderService.java:L1-L9")));

        assertThat(search.search("order service", "sql.table", "orders", null)).isEmpty();
    }

    @Test
    void concurrentSearchesRemainDeterministicDuringMvpSynchronizedLifecycle() throws Exception {
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.index(List.of(
                artifact("java.class:com.example.OrderService", "java.class", "orders",
                        "OrderService", "com.example.OrderService",
                        "order service", "src/main/java/OrderService.java:L1-L9"),
                artifact("java.class:com.example.InvoiceService", "java.class", "billing",
                        "InvoiceService", "com.example.InvoiceService",
                        "invoice service", "src/main/java/InvoiceService.java:L1-L9")));
        int workers = 12;
        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(workers);
        List<List<String>> observed = Collections.synchronizedList(new ArrayList<>());

        try (var executor = Executors.newFixedThreadPool(workers)) {
            for (int worker = 0; worker < workers; worker++) {
                executor.submit(() -> {
                    try {
                        start.await(2, TimeUnit.SECONDS);
                        observed.add(search.search("service", null, null, DEFAULT_CONTROLS).stream()
                                .map(result -> result.artifactId() + "#" + result.rank() + "#" + result.score())
                                .toList());
                    } catch (InterruptedException ex) {
                        Thread.currentThread().interrupt();
                    } finally {
                        done.countDown();
                    }
                });
            }
            start.countDown();
            assertThat(done.await(5, TimeUnit.SECONDS)).isTrue();
            executor.shutdown();
            assertThat(executor.awaitTermination(5, TimeUnit.SECONDS)).isTrue();
        }

        assertThat(observed).hasSize(workers);
        assertThat(observed).allSatisfy(result -> assertThat(result).containsExactly(
                "java.class:com.example.InvoiceService#1#0.85",
                "java.class:com.example.OrderService#2#0.85"));
    }

    @Test
    void nullControlsUseDocumentedDefaultsWithoutChangingResultShape() {
        // 119 re-baseline: the leading token "invoice" is a PREFIX of the simple type
        // "invoiceretryservice" → type PREFIX band (0.85); member token "payment" not in the name →
        // member NONE. (Was a flat 0.9 pre-119.) Null-controls result shape intent is preserved.
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.index(List.of(artifact("java.class:com.example.InvoiceRetryService", "java.class", "billing",
                "InvoiceRetryService", "com.example.InvoiceRetryService",
                "invoice retry payment", "src/main/java/InvoiceRetryService.java:L1-L9")));

        List<RankedResult> results = search.search("invoice retry payment", null, null, null);

        assertThat(results).hasSize(1);
        assertThat(results.getFirst().artifactId()).isEqualTo("java.class:com.example.InvoiceRetryService");
        assertThat(results.getFirst().matchPhase()).isEqualTo(MatchPhase.PROBE);
        assertThat(results.getFirst().rank()).isEqualTo(1);
        assertThat(results.getFirst().score()).isEqualTo(0.85);
    }

    @Test
    void bm25NormalizationUsesFilteredCandidateSetInsteadOfGlobalCorpus() {
        // Post-040: renamed display names so nameNormalized does not contain
        // "invoice" or "retry" — the multi-token probe excludes both artifacts
        // and the BM25 normalization-under-filter behaviour is preserved as
        // this test's intent.
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.index(List.of(
                artifact("java.class:com.example.billing.InvoiceRetryService", "java.class", "billing",
                        "BillingHandlerA", "com.example.billing.BillingHandlerA",
                        "invoice retry", "src/main/java/billing/InvoiceRetryService.java:L1-L9"),
                artifact("java.class:com.example.orders.InvoiceRetryService", "java.class", "orders",
                        "OrderHandlerB", "com.example.orders.OrderHandlerB",
                        "invoice retry retry retry retry", "src/main/java/orders/InvoiceRetryService.java:L1-L9")));

        List<RankedResult> billingOnly = search.search("invoice retry", "java.class", "billing", DEFAULT_CONTROLS);

        assertThat(billingOnly).extracting(RankedResult::artifactId)
                .containsExactly("java.class:com.example.billing.InvoiceRetryService");
        assertThat(billingOnly.getFirst().matchPhase()).isEqualTo(MatchPhase.BM25);
        assertThat(billingOnly.getFirst().score()).isEqualTo(1.0);
    }

    @Test
    void whitespaceSourceLocationAndMissingQualifiedNameAreReportedAsUnavailableEvidence() {
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        Evidence evidence = new Evidence("test-fixture", "generated", 1, 1, "AnonymousBean", "fixture",
                Confidence.EXACT);
        Artifact artifact = new Artifact("spring.bean:anonymousBean", "spring.bean", "orders",
                "anonymousBean", null, "summary", "anonymous bean", "   ", Map.of(),
                "test-fixture", "generation-006", List.of(evidence));
        search.index(List.of(artifact));

        RankedResult result = search.search("spring.bean:anonymousbean", null, null, DEFAULT_CONTROLS).getFirst();

        assertThat(result.qualifiedName()).isEqualTo("");
        assertThat(result.sourceLocation()).isEqualTo("");
        assertThat(result.evidenceAvailable()).isFalse();
    }

    @Test
    void caseVariantArtifactIdsCoexistUnderCaseExactUpdateTerm() {
        // Feature 157 (D6/RISK-2): the index/update term keys on the case-EXACT ID, NOT ID_NORMALIZED
        // (which is non-injective). Two ids differing ONLY in case are DISTINCT artifacts and MUST both
        // survive — they no longer clobber each other (the latent collision this feature fixes). Both
        // documents remain searchable by their distinct body text.
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.index(List.of(artifact("java.class:com.example.OrderService", "java.class", "orders",
                "OrderService", "com.example.OrderService",
                "firstvariant", "src/main/java/OrderService.java:L1-L9")));
        search.index(List.of(artifact("java.class:COM.EXAMPLE.ORDERSERVICE", "java.class", "orders",
                "OrderServiceV2", "com.example.OrderServiceV2",
                "secondvariant", "src/main/java/OrderServiceV2.java:L1-L9")));

        assertThat(search.search("firstvariant", null, null, controls(0.0, 10, 10)))
                .extracting(RankedResult::name)
                .containsExactly("OrderService");
        assertThat(search.search("secondvariant", null, null, controls(0.0, 10, 10)))
                .extracting(RankedResult::name)
                .containsExactly("OrderServiceV2");
    }

    @Test
    void maxResultsIsAppliedAfterMinScoreSoFilteredOutLeadersDoNotConsumeSlots() {
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.index(List.of(
                artifact("java.class:com.example.ExactService", "java.class", "orders",
                        "ExactService", "com.example.ExactService",
                        "service text", "src/main/java/ExactService.java:L1-L9"),
                artifact("java.class:com.example.PartialServiceOne", "java.class", "orders",
                        "PartialServiceOne", "com.example.PartialServiceOne",
                        "service text", "src/main/java/PartialServiceOne.java:L1-L9"),
                artifact("java.class:com.example.PartialServiceTwo", "java.class", "orders",
                        "PartialServiceTwo", "com.example.PartialServiceTwo",
                        "service text", "src/main/java/PartialServiceTwo.java:L1-L9")));

        List<RankedResult> exactOnly = search.search("exactservice", null, null, controls(1.0, 1, 100));
        List<RankedResult> partialWindow = search.search("service", null, null, controls(0.85, 2, 100));

        assertThat(exactOnly).extracting(RankedResult::artifactId)
                .containsExactly("java.class:com.example.ExactService");
        assertThat(partialWindow).extracting(RankedResult::artifactId).containsExactly(
                "java.class:com.example.ExactService",
                "java.class:com.example.PartialServiceOne");
        assertThat(partialWindow).extracting(RankedResult::rank).containsExactly(1, 2);
    }

    private RetrievalControls controls(double minScore, int maxResults, int bm25MaxCandidates) {
        return new RetrievalControls(minScore, maxResults, 32768, 8, 8, bm25MaxCandidates, true, Set.of(), Set.of());
    }
}
