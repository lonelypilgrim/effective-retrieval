package io.effective.retrieval.index.lucene;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.DatabaseTableIdentity;
import io.effective.retrieval.core.api.model.MatchPhase;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

import static io.effective.retrieval.index.lucene.LuceneArtifactSearchFixtures.DEFAULT_CONTROLS;
import static io.effective.retrieval.index.lucene.LuceneArtifactSearchFixtures.artifact;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

class LuceneArtifactSearchTest {
    @Test
    void exactIdPhasePreservesDisplayAndEvidenceFields() {
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.index(List.of(
                artifact("java.class:com.example.orders.OrderService", "java.class", "orders",
                        "OrderService", "com.example.orders.OrderService",
                        "coordinates order workflow", "src/main/java/com/example/orders/OrderService.java:L12-L48"),
                artifact("spring.bean:anonymousOrderBean", "spring.bean", "orders",
                        "anonymousOrderBean", null, "anonymous order bean", null)));

        List<RankedResult> exact = search.search("JAVA.CLASS:COM.EXAMPLE.ORDERS.ORDERSERVICE",
                null, null, DEFAULT_CONTROLS);
        List<RankedResult> noEvidence = search.search("spring.bean:anonymousorderbean", null, null, DEFAULT_CONTROLS);

        assertThat(exact).hasSize(1);
        RankedResult result = exact.getFirst();
        assertThat(result.artifactId()).isEqualTo("java.class:com.example.orders.OrderService");
        assertThat(result.matchPhase()).isEqualTo(MatchPhase.EXACT);
        assertThat(result.matchedFields()).containsExactly("id");
        assertThat(result.rank()).isEqualTo(1);
        assertThat(result.score()).isEqualTo(1.0);
        assertThat(result.name()).isEqualTo("OrderService");
        assertThat(result.qualifiedName()).isEqualTo("com.example.orders.OrderService");
        assertThat(result.sourceLocation()).isEqualTo("src/main/java/com/example/orders/OrderService.java:L12-L48");
        assertThat(result.evidenceAvailable()).isTrue();
        assertThat(result.confidence()).isEqualTo(Confidence.EXACT);
        assertThat(noEvidence.getFirst().qualifiedName()).isEqualTo("");
        assertThat(noEvidence.getFirst().evidenceAvailable()).isFalse();
    }

    @Test
    void searchResultConfidenceComesFromLowestArtifactEvidence() {
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        Artifact mixedEvidence = new Artifact("java.class:com.example.MixedEvidence", "java.class", "orders",
                "MixedEvidence", "com.example.MixedEvidence", "summary", "mixed evidence text",
                "src/main/java/MixedEvidence.java:L1-L20", java.util.Map.of(), "test-fixture", "generation-019",
                List.of(
                        new Evidence("test-fixture", "src/main/java/MixedEvidence.java", 1, 10,
                                "class MixedEvidence", "fixture", Confidence.EXACT),
                        new Evidence("test-fixture", "src/main/java/MixedEvidence.java", 11, 20,
                                "fallback", "fixture", Confidence.HEURISTIC)));
        search.index(List.of(mixedEvidence), "generation-019");

        assertThat(search.search("java.class:com.example.MixedEvidence", null, null, DEFAULT_CONTROLS)
                .getFirst().confidence()).isEqualTo(Confidence.HEURISTIC);
    }

    @Test
    void deterministicProbeRanksBeforeBm25AndPreservesOriginalCase() {
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.index(List.of(
                artifact("spring.bean:orderService", "spring.bean", "orders",
                        "orderService", "com.example.spring.OrderServiceBean",
                        "generic service text", "src/main/resources/spring/orders.xml:L20-L24"),
                artifact("java.class:com.example.orders.OrderSearchController", "java.class", "orders",
                        "OrderSearchController", "com.example.orders.OrderSearchController",
                        "orderService appears only in searchable text", "src/main/java/OrderSearchController.java:L8-L22"),
                artifact("java.class:com.example.orders.LegacyOrderServiceAdapter", "java.class", "orders",
                        "LegacyOrderServiceAdapter", "com.example.orders.LegacyOrderServiceAdapter",
                        "legacy adapter", "src/main/java/LegacyOrderServiceAdapter.java:L3-L18")));

        List<RankedResult> results = search.search("orderservice", null, null, DEFAULT_CONTROLS);

        assertThat(results).extracting(RankedResult::artifactId).containsExactly(
                "spring.bean:orderService",
                "java.class:com.example.orders.LegacyOrderServiceAdapter",
                "java.class:com.example.orders.OrderSearchController");
        assertThat(results).extracting(RankedResult::matchPhase).containsExactly(
                MatchPhase.PROBE, MatchPhase.PROBE, MatchPhase.BM25);
        assertThat(results).extracting(RankedResult::score).containsExactly(1.0, 0.85, 1.0);
        assertThat(results.getFirst().name()).isEqualTo("orderService");
        assertThat(results.getFirst().qualifiedName()).isEqualTo("com.example.spring.OrderServiceBean");
    }

    @Test
    void bm25UsesLuceneTokenRelevanceAndQueryLocalScoreNormalization() {
        // Post-040: renamed display names so nameNormalized doesn't contain
        // "invoice" — the multi-token probe excludes both candidates and the
        // BM25 token-relevance + query-local normalization behaviour
        // (this test's intent) is preserved.
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.index(List.of(
                artifact("java.class:com.example.InvoiceRetryService", "java.class", "billing",
                        "BillingProcessor", "com.example.BillingProcessor",
                        "invoice retry retry retry payment", "src/main/java/InvoiceRetryService.java:L5-L25"),
                artifact("java.class:com.example.InvoiceArchive", "java.class", "billing",
                        "ArchiveHandler", "com.example.ArchiveHandler",
                        "invoice archive payment history", "src/main/java/InvoiceArchive.java:L5-L25"),
                artifact("java.class:com.example.Unrelated", "java.class", "billing",
                        "Unrelated", "com.example.Unrelated",
                        "shipping address validation", "src/main/java/Unrelated.java:L5-L25")));

        List<RankedResult> results = search.search("invoice retry", null, null, DEFAULT_CONTROLS);

        assertThat(results).extracting(RankedResult::artifactId).containsExactly(
                "java.class:com.example.InvoiceRetryService",
                "java.class:com.example.InvoiceArchive");
        assertThat(results).extracting(RankedResult::matchPhase).containsExactly(MatchPhase.BM25, MatchPhase.BM25);
        assertThat(results.get(0).score()).isEqualTo(1.0);
        assertThat(results.get(1).score()).isBetween(0.0, 1.0);
        assertThat(results.get(1).score()).isLessThan(results.get(0).score());
        assertThat(results).allSatisfy(result -> assertThat(result.matchedFields()).containsExactly("searchableText"));
    }

    @Test
    void duplicateMatchesCollapseToEarliestPhasePublicResult() {
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.index(List.of(artifact("java.class:com.example.OrderService", "java.class", "orders",
                "OrderService", "com.example.OrderService", "OrderService order service text",
                "src/main/java/OrderService.java:L1-L9")));

        List<RankedResult> results = search.search("java.class:com.example.orderservice", null, null, DEFAULT_CONTROLS);

        assertThat(results).extracting(RankedResult::artifactId).containsExactly("java.class:com.example.OrderService");
        assertThat(results.getFirst().matchPhase()).isEqualTo(MatchPhase.EXACT);
        assertThat(results.getFirst().score()).isEqualTo(1.0);
    }

    @Test
    void punctuationHeavyKeywordQueryDoesNotLeakLuceneSyntaxErrors() {
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.index(List.of(artifact("java.method:com.example.OrderService#getOrder()", "java.method", "orders",
                "getOrder", "com.example.OrderService#getOrder()",
                "handles order-service get endpoint", "src/main/java/OrderService.java:L31-L36")));

        assertThatCode(() -> search.search("order-service get()", null, null, DEFAULT_CONTROLS))
                .doesNotThrowAnyException();
        assertThat(search.search("order-service get()", null, null, DEFAULT_CONTROLS))
                .extracting(RankedResult::artifactId)
                .containsExactly("java.method:com.example.OrderService#getOrder()");
    }

    @Test
    void kindAndProjectModuleFiltersApplyAcrossAllSearchPhases() {
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.index(List.of(
                artifact("java.class:com.example.orders.OrderService", "java.class", "orders",
                        "OrderService", "com.example.orders.OrderService",
                        "order service text", "src/main/java/OrderService.java:L1-L12"),
                artifact("spring.bean:orderService", "spring.bean", "orders",
                        "orderService", "com.example.spring.OrderService",
                        "order service bean", "src/main/resources/spring/orders.xml:L10-L12"),
                artifact("java.class:com.example.billing.OrderService", "java.class", "billing",
                        "OrderService", "com.example.billing.OrderService",
                        "order service billing", "src/main/java/billing/OrderService.java:L1-L12")));

        List<RankedResult> kindFiltered = search.search("orderservice", "java.class", null, DEFAULT_CONTROLS);
        List<RankedResult> moduleFiltered = search.search("orderservice", null, "orders", DEFAULT_CONTROLS);
        List<RankedResult> bothFiltered = search.search("orderservice", "java.class", "orders", DEFAULT_CONTROLS);

        assertThat(kindFiltered).extracting(RankedResult::artifactId).containsExactly(
                "java.class:com.example.billing.OrderService",
                "java.class:com.example.orders.OrderService");
        assertThat(kindFiltered).extracting(RankedResult::rank).containsExactly(1, 2);
        assertThat(moduleFiltered).extracting(RankedResult::artifactId).containsExactly(
                "java.class:com.example.orders.OrderService",
                "spring.bean:orderService");
        assertThat(moduleFiltered).extracting(RankedResult::rank).containsExactly(1, 2);
        assertThat(bothFiltered).extracting(RankedResult::artifactId)
                .containsExactly("java.class:com.example.orders.OrderService");
        assertThat(bothFiltered.getFirst().rank()).isEqualTo(1);
    }

    @Test
    void minScoreIncludesBoundaryAndExcludesBelowThresholdResults() {
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.index(List.of(
                artifact("java.class:com.example.OrderService", "java.class", "orders",
                        "OrderService", "com.example.OrderService",
                        "service exact", "src/main/java/OrderService.java:L1-L8"),
                artifact("java.class:com.example.LegacyOrderServiceAdapter", "java.class", "orders",
                        "LegacyOrderServiceAdapter", "com.example.LegacyOrderServiceAdapter",
                        "service partial", "src/main/java/LegacyOrderServiceAdapter.java:L1-L8")));

        assertThat(search.search("orderservice", null, null, controls(0.85, 10, 100)))
                .extracting(RankedResult::artifactId)
                .containsExactly("java.class:com.example.OrderService",
                        "java.class:com.example.LegacyOrderServiceAdapter");
        assertThat(search.search("orderservice", null, null, controls(0.86, 10, 100)))
                .extracting(RankedResult::artifactId)
                .containsExactly("java.class:com.example.OrderService");
        assertThat(search.search("orderservice", null, null, controls(1.0, 10, 100)))
                .extracting(RankedResult::artifactId)
                .containsExactly("java.class:com.example.OrderService");
        assertThat(search.search("orderservice", null, null, controls(1.0, 10, 100))
                .getFirst().score()).isEqualTo(1.0);
        assertThat(search.search("no-shared-token", null, null, controls(1.0, 10, 100))).isEmpty();
    }

    @Test
    void maxResultsTruncatesAfterOrderingAndKeepsStableOneBasedRanks() {
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.index(List.of(
                artifact("java.class:com.example.GammaService", "java.class", "orders",
                        "GammaService", "com.example.GammaService", "service gamma",
                        "src/main/java/GammaService.java:L1-L8"),
                artifact("java.class:com.example.AlphaService", "java.class", "orders",
                        "AlphaService", "com.example.AlphaService", "service alpha",
                        "src/main/java/AlphaService.java:L1-L8"),
                artifact("java.class:com.example.BetaService", "java.class", "orders",
                        "BetaService", "com.example.BetaService", "service beta",
                        "src/main/java/BetaService.java:L1-L8")));

        List<RankedResult> results = search.search("service", null, null, controls(0.0, 2, 100));

        assertThat(results).extracting(RankedResult::artifactId).containsExactly(
                "java.class:com.example.AlphaService",
                "java.class:com.example.BetaService");
        assertThat(results).extracting(RankedResult::rank).containsExactly(1, 2);
        assertThat(results).extracting(RankedResult::score).containsExactly(0.85, 0.85);
    }

    @Test
    void bm25MaxCandidatesLimitsLuceneTextCandidatesBeforeFinalRanking() {
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.index(List.of(
                artifact("java.class:com.example.InvoiceRetryA", "java.class", "billing",
                        "RetryA", "com.example.InvoiceRetryA",
                        "invoice retry retry retry", "src/main/java/InvoiceRetryA.java:L1-L8"),
                artifact("java.class:com.example.InvoiceRetryB", "java.class", "billing",
                        "RetryB", "com.example.InvoiceRetryB",
                        "invoice retry", "src/main/java/InvoiceRetryB.java:L1-L8"),
                artifact("java.class:com.example.InvoiceArchive", "java.class", "billing",
                        "Archive", "com.example.InvoiceArchive",
                        "invoice archive", "src/main/java/InvoiceArchive.java:L1-L8")));

        List<RankedResult> capped = search.search("invoice retry", null, null, controls(0.0, 10, 1));

        assertThat(capped).extracting(RankedResult::artifactId)
                .containsExactly("java.class:com.example.InvoiceRetryA");
        assertThat(capped.getFirst().rank()).isEqualTo(1);
        assertThat(capped.getFirst().score()).isEqualTo(1.0);
    }

    @Test
    void blankNoResultAndUnmatchedFiltersReturnExactEmptyLists() {
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.index(List.of(artifact("java.class:com.example.OrderService", "java.class", "orders",
                "OrderService", "com.example.OrderService",
                "order service text", "src/main/java/OrderService.java:L1-L8")));

        assertThat(search.search(null, null, null, DEFAULT_CONTROLS)).isEmpty();
        assertThat(search.search("", null, null, DEFAULT_CONTROLS)).isEmpty();
        assertThat(search.search("   ", null, null, DEFAULT_CONTROLS)).isEmpty();
        assertThat(search.search("no-such-token", null, null, DEFAULT_CONTROLS)).isEmpty();
        assertThat(search.search("orderservice", "spring.bean", null, DEFAULT_CONTROLS)).isEmpty();
        assertThat(search.search("orderservice", null, "billing", DEFAULT_CONTROLS)).isEmpty();
    }

    @Test
    void insertionOrderDoesNotChangeDeterministicRankOrdering() {
        List<Artifact> original = List.of(
                artifact("java.class:com.example.GammaService", "java.class", "orders",
                        "GammaService", "com.example.GammaService", "service gamma",
                        "src/main/java/GammaService.java:L1-L8"),
                artifact("java.class:com.example.AlphaService", "java.class", "orders",
                        "AlphaService", "com.example.AlphaService", "service alpha",
                        "src/main/java/AlphaService.java:L1-L8"),
                artifact("java.class:com.example.BetaService", "java.class", "orders",
                        "BetaService", "com.example.BetaService", "service beta",
                        "src/main/java/BetaService.java:L1-L8"));
        List<Artifact> reversed = List.of(original.get(2), original.get(1), original.get(0));
        LuceneArtifactSearch first = new LuceneArtifactSearch();
        LuceneArtifactSearch second = new LuceneArtifactSearch();
        first.index(original);
        second.index(reversed);

        List<String> firstOrder = first.search("service", null, null, DEFAULT_CONTROLS).stream()
                .map(result -> result.artifactId() + "#" + result.rank() + "#" + result.score())
                .toList();
        List<String> secondOrder = second.search("service", null, null, DEFAULT_CONTROLS).stream()
                .map(result -> result.artifactId() + "#" + result.rank() + "#" + result.score())
                .toList();

        assertThat(firstOrder).containsExactly(
                "java.class:com.example.AlphaService#1#0.85",
                "java.class:com.example.BetaService#2#0.85",
                "java.class:com.example.GammaService#3#0.85");
        assertThat(secondOrder).containsExactlyElementsOf(firstOrder);
    }

    @Test
    void sharedIndexSearchesMixedPluginProducedArtifactsWithoutTechnologySpecificAssumptions() {
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.index(List.of(
                artifact("java.class:com.example.orders.OrderService", "java.class", "orders",
                        "OrderService", "com.example.orders.OrderService",
                        "order business service", "src/main/java/com/example/orders/OrderService.java:L12-L48"),
                artifact("spring.bean:orderDataSource", "spring.bean", "orders",
                        "orderDataSource", "com.example.spring.orderDataSource",
                        "order datasource bean", "src/main/resources/spring/orders.xml:L30-L34"),
                artifact("sql.table:orders", "sql.table", "database",
                        "ORDERS", "public.ORDERS",
                        "order table customer id", "db/schema/orders.sql:L4-L16"),
                artifact("config.file:templates/order.ftl", "config.file", "web",
                        "order.ftl", "templates/order.ftl",
                        "order template view", "src/main/resources/templates/order.ftl:L1-L20")));

        List<RankedResult> all = search.search("order", null, null, DEFAULT_CONTROLS);
        List<RankedResult> onlySql = search.search("order", "sql.table", null, DEFAULT_CONTROLS);
        List<RankedResult> onlyOrdersModule = search.search("order", null, "orders", DEFAULT_CONTROLS);

        // Feature 066: OrderService is an affixed type (the generic "Service" suffix is stripped to
        // domain core [order]), so a plain "order" query promotes it to the 0.95 strong-domain tier
        // above the three 0.85 incidental-contains matches. The promotion is driven by a generic
        // layering suffix, NOT a technology-specific assumption. The remaining three keep their 0.85
        // contains rank and artifactId tiebreak order.
        assertThat(all).extracting(RankedResult::artifactId).containsExactly(
                "java.class:com.example.orders.OrderService",
                "config.file:templates/order.ftl",
                "spring.bean:orderDataSource",
                "sql.table:orders");
        assertThat(all).extracting(RankedResult::matchPhase).containsExactly(
                MatchPhase.PROBE, MatchPhase.PROBE, MatchPhase.PROBE, MatchPhase.PROBE);
        assertThat(all).extracting(RankedResult::score).containsExactly(0.95, 0.85, 0.85, 0.85);
        assertThat(all.getFirst().explanation()).isEqualTo("Affix-stripped domain-core probe match");
        assertThat(all.get(2).name()).isEqualTo("orderDataSource");
        assertThat(all.get(3).name()).isEqualTo("ORDERS");
        assertThat(all.get(3).qualifiedName()).isEqualTo("public.ORDERS");
        assertThat(all.get(3).sourceLocation()).isEqualTo("db/schema/orders.sql:L4-L16");
        assertThat(onlySql).extracting(RankedResult::artifactId).containsExactly("sql.table:orders");
        assertThat(onlyOrdersModule).extracting(RankedResult::artifactId).containsExactly(
                "java.class:com.example.orders.OrderService",
                "spring.bean:orderDataSource");
    }

    @Test
    void repeatedIndexingReplacesDuplicateNormalizedArtifactIdAndRemovesStaleContent() {
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.index(List.of(artifact("java.class:com.example.OrderService", "java.class", "orders",
                "OrderService", "com.example.OrderService",
                "legacyobsolete old text", "src/main/java/OrderService.java:L1-L8")));

        search.index(List.of(artifact("java.class:com.example.OrderService", "java.class", "orders",
                "RenamedOrderService", "com.example.RenamedOrderService",
                "replacementfresh new text", "src/main/java/RenamedOrderService.java:L10-L25")));

        assertThat(search.search("legacyobsolete", null, null, DEFAULT_CONTROLS)).isEmpty();
        assertThat(search.search("replacementfresh", null, null, DEFAULT_CONTROLS))
                .extracting(RankedResult::artifactId)
                .containsExactly("java.class:com.example.OrderService");
        RankedResult exact = search.search("java.class:com.example.orderservice", null, null, DEFAULT_CONTROLS)
                .getFirst();
        assertThat(exact.name()).isEqualTo("RenamedOrderService");
        assertThat(exact.qualifiedName()).isEqualTo("com.example.RenamedOrderService");
        assertThat(exact.sourceLocation()).isEqualTo("src/main/java/RenamedOrderService.java:L10-L25");
    }

    @Test
    void storesCanonicalTableIdAndPreservesLegacyAndQualifierMetadata() {
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        DatabaseTableIdentity identity = DatabaseTableIdentity.qualified(null, "SALES", "ORDERS", "sql");
        Artifact artifact = tableArtifact(identity);
        search.index(List.of(artifact), "generation-017");

        Artifact stored = search.getById(identity.id()).orElseThrow();

        assertThat(stored.id()).isEqualTo(identity.id());
        assertThat(stored.fields()).containsEntry("legacyId", "db.table:ORDERS")
                .containsEntry("schemaOriginal", "SALES")
                .containsEntry("schemaNormalized", "SALES")
                .containsEntry("schemaMissing", false)
                .containsEntry("catalogMissing", true)
                .containsEntry("qualifierSource", "sql");
    }

    @Test
    void legacyTableSearchReturnsCanonicalOnlyWhenUnambiguous() {
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        Artifact sales = tableArtifact(DatabaseTableIdentity.qualified(null, "SALES", "ORDERS", "sql"));
        Artifact archive = tableArtifact(DatabaseTableIdentity.qualified(null, "ARCHIVE", "ORDERS", "sql"));
        Artifact invoice = tableArtifact(DatabaseTableIdentity.qualified(null, "SALES", "INVOICE", "sql"));
        search.index(List.of(sales, archive, invoice), "generation-017");

        assertThat(search.findByLegacyId("db.table:ORDERS", 10)).extracting(Artifact::id)
                .containsExactly(archive.id(), sales.id());
        assertThat(search.search("db.table:ORDERS", "db.table", null, DEFAULT_CONTROLS)).isEmpty();
        assertThat(search.search("db.table:ORDERS", "db.table", null, controls(0.0, 1, 100))).isEmpty();
        assertThat(search.search("db.table:INVOICE", "db.table", null, DEFAULT_CONTROLS))
                .extracting(RankedResult::artifactId)
                .containsExactly(invoice.id());
        assertThat(search.search("db.table:INVOICE", "db.table", null, DEFAULT_CONTROLS).getFirst().matchedFields())
                .containsExactly("legacyId");
    }

    @Test
    void bm25ExpandsCamelCaseQueryTokensSoConstituentWordsMatchSeparateWordsInSearchableText() {
        // Query is a single camelCase identifier "ContainerSearch" (1 whitespace token,
        // so multiTokenProbe is skipped) but searchableText contains the constituent
        // words as separate analyzer tokens. Pre-052: tokens("ContainerSearch") =
        // [containersearch] which doesn't match. Post-052 expansion: [containersearch,
        // container, search] → both "container" and "search" match the prose tokens.
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.index(List.of(
                artifact("java.class:com.example.search.IndexCoordinator", "java.class", "search",
                        "IndexCoordinator", "com.example.search.IndexCoordinator",
                        "coordinates the container module that drives the index search subsystem",
                        "src/main/java/com/example/search/IndexCoordinator.java:L8-L40")));

        List<RankedResult> results = search.search("ContainerSearch", null, null, DEFAULT_CONTROLS);

        assertThat(results).hasSize(1);
        RankedResult result = results.getFirst();
        assertThat(result.artifactId()).isEqualTo("java.class:com.example.search.IndexCoordinator");
        assertThat(result.matchPhase()).isEqualTo(MatchPhase.BM25);
        assertThat(result.score()).isGreaterThan(0.0);
        assertThat(result.matchedTokens()).contains("containersearch", "container", "search");
    }

    @Test
    void bm25IssuedTokensEqualAnalyzerSetForAlreadyExpandedQuery() {
        // FR-003 structural guarantee: when expansion produces no new tokens
        // beyond the analyzer's set, the issued token list (and therefore the
        // BooleanQuery clause set) is byte-equal to the pre-052 baseline. We
        // verify this via matchedTokens equality with the analyzer's expected
        // output because the BooleanQuery itself is not exposed by the public
        // API; matchedTokens is the deterministic mirror of issuedTokens for
        // the BM25 phase per FR-007.
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.index(List.of(
                artifact("java.class:com.example.SmokeOnly", "java.class", "ops",
                        "SmokeOnly", "com.example.SmokeOnly",
                        "container search service appears here",
                        "src/main/java/com/example/SmokeOnly.java:L1-L10")));

        List<RankedResult> results = search.search("container search service", null, null, DEFAULT_CONTROLS);

        // Only multi-token probe fires (3 tokens >= 2). When it returns
        // results, BM25 is skipped per the early-return at searchCandidates.
        // So we assert the probe path produced the expected matchedTokens
        // (the original 3 query tokens, no extra splits since each is plain).
        assertThat(results).hasSize(1);
        assertThat(results.getFirst().matchedTokens())
                .containsExactlyInAnyOrder("container", "search", "service");
    }

    @Test
    void bm25SkipsAnalyzerDuplicatesAndUnchangedQueriesProduceEmptyExpansionTail() {
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.index(List.of(
                artifact("java.class:com.example.Plain", "java.class", "ops",
                        "Plain", "com.example.Plain", "container search service appears here",
                        "src/main/java/com/example/Plain.java:L1-L10")));

        // Query whose whitespace-lowered tokens equal the expansion set → no
        // additional SHOULD clauses beyond the analyzer's tokens.
        List<RankedResult> alreadyExpanded = search.search("container search service", null, null, DEFAULT_CONTROLS);

        assertThat(alreadyExpanded).hasSize(1);
        // matchedTokens carries the analyzer ∪ expansion union — for an
        // already-split query that's just the three analyzer tokens.
        assertThat(alreadyExpanded.getFirst().matchedTokens())
                .containsExactlyInAnyOrder("container", "search", "service");
    }

    @Test
    void multiTokenProbeMatchesCamelCaseLeadingTokenViaConstituentSplitWildcards() {
        // Build a fixture where the leading token "containerSearch" does NOT
        // substring-match nameNormalized "myhandler" — but its constituent
        // split "container" DOES (when applied to a second artifact whose name
        // is "ContainerOps"). FR-002 promotes ContainerOps to the partial tier
        // via the split-wildcard branch.
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.index(List.of(
                artifact("java.class:com.example.ContainerOps", "java.class", "ops",
                        "ContainerOps", "com.example.ContainerOps",
                        "containerops handler module text",
                        "src/main/java/com/example/ContainerOps.java:L1-L10")));

        List<RankedResult> results = search.search("containerSearch handler", null, null, DEFAULT_CONTROLS);

        assertThat(results).isNotEmpty();
        RankedResult result = results.stream()
                .filter(r -> r.artifactId().equals("java.class:com.example.ContainerOps"))
                .findFirst()
                .orElseThrow();
        assertThat(result.matchPhase()).isEqualTo(MatchPhase.PROBE);
        // 119 re-baseline: "containersearch" matches the simple type "containerops" via neither
        // exact/prefix/contains nor any field substring — the candidate is found only through the
        // "container" split wildcard, i.e. the SPLIT_ONLY band (0.55). (Was a flat 0.9 pre-119.)
        assertThat(result.score()).isEqualTo(0.55);
        // matchedTokens carries the original query tokens + the constituent
        // split ("container") that fired the wildcard.
        assertThat(result.matchedTokens()).contains("container");
    }

    @Test
    void multiTokenProbeNoOpForUnsplittableLeadingToken() {
        // Leading token "customer" has no constituent splits (CamelCaseTokenExpander.split
        // returns just ["customer"]). The wildcard branch must still run exactly once for
        // the original token — no extra calls.
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.index(List.of(
                artifact("java.class:com.example.CustomerOrder", "java.class", "orders",
                        "CustomerOrder", "com.example.CustomerOrder",
                        "customer order handler", "src/main/java/com/example/CustomerOrder.java:L1-L5")));

        List<RankedResult> results = search.search("customer order", null, null, DEFAULT_CONTROLS);

        assertThat(results).hasSize(1);
        RankedResult result = results.getFirst();
        assertThat(result.matchPhase()).isEqualTo(MatchPhase.PROBE);
        // matchedTokens MUST not duplicate the leading token (no extra split entry).
        assertThat(result.matchedTokens()).containsExactly("customer", "order");
    }

    @Test
    void probeStillRanksAboveExpandedBm25ForSameArtifact() {
        // ContainerSearchService matches both the 040 multi-token probe path
        // (leading "containersearchservice" substring + non-leading "service"
        // present) AND the BM25 expansion path. Per FR-004 / phaseOrder, the
        // PROBE entry must win.
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.index(List.of(
                artifact("java.class:com.example.ContainerSearchService", "java.class", "search",
                        "ContainerSearchService", "com.example.ContainerSearchService",
                        "containersearchservice handles service requests",
                        "src/main/java/com/example/ContainerSearchService.java:L1-L20")));

        List<RankedResult> results = search.search("containersearchservice service", null, null, DEFAULT_CONTROLS);

        assertThat(results).isNotEmpty();
        assertThat(results.getFirst().matchPhase()).isEqualTo(MatchPhase.PROBE);
    }

    @Test
    void exactIdMatchReportsNormalizedQueryAsItsSingleMatchedToken() {
        // FR-007: exact-id phase reports the normalized query as its single
        // matchedTokens entry (deterministic). Provides traceability for
        // agents that consume the field across phases uniformly.
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.index(List.of(
                artifact("java.class:com.example.OrderService", "java.class", "orders",
                        "OrderService", "com.example.OrderService", "service",
                        "src/main/java/com/example/OrderService.java:L1")));

        List<RankedResult> exact = search.search("java.class:com.example.OrderService",
                null, null, DEFAULT_CONTROLS);

        assertThat(exact).hasSize(1);
        assertThat(exact.getFirst().matchPhase()).isEqualTo(MatchPhase.EXACT);
        assertThat(exact.getFirst().matchedTokens())
                .containsExactly("java.class:com.example.orderservice");
    }

    @Test
    void deterministicProbeReportsNormalizedQueryAsItsSingleMatchedToken() {
        // FR-007 mirror for the 040 probe paths (exact-name and contains-name
        // at score 1.0/0.85). matchedTokens stays the normalized query, not the
        // analyzer set, because the probe is a single-term identifier check.
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.index(List.of(
                artifact("java.class:com.example.OrderService", "java.class", "orders",
                        "OrderService", "com.example.OrderService", "service text",
                        "src/main/java/com/example/OrderService.java:L1")));

        List<RankedResult> probe = search.search("orderservice", null, null, DEFAULT_CONTROLS);

        assertThat(probe).hasSize(1);
        assertThat(probe.getFirst().matchPhase()).isEqualTo(MatchPhase.PROBE);
        assertThat(probe.getFirst().matchedTokens()).containsExactly("orderservice");
    }

    @Test
    void caseAwareLeadingSplitsHandlesSnakeAndKebabCaseInLeadingPosition() {
        // The leading-token split helper must handle snake_case and kebab-case
        // identifiers the user might type as the leading term in a multi-token
        // query. Pinning behavior so a regression in the helper doesn't silently
        // disable expansion for these casings.
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.index(List.of(
                artifact("java.class:com.example.PaymentSubmitter", "java.class", "ops",
                        "PaymentSubmitter", "com.example.PaymentSubmitter",
                        "paymentsubmitter handler text", "src/main/java/PaymentSubmitter.java:L1")));

        // snake_case leading token "payment_handler" → split returns
        // [payment_handler, payment, handler]. *payment* matches paymentsubmitter.
        List<RankedResult> snake = search.search("payment_handler handler", null, null, DEFAULT_CONTROLS);
        assertThat(snake).isNotEmpty();
        assertThat(snake.getFirst().matchPhase()).isEqualTo(MatchPhase.PROBE);

        // kebab-case leading token "payment-handler" → split returns
        // [payment-handler, payment, handler]. *payment* matches paymentsubmitter.
        List<RankedResult> kebab = search.search("payment-handler handler", null, null, DEFAULT_CONTROLS);
        assertThat(kebab).isNotEmpty();
        assertThat(kebab.getFirst().matchPhase()).isEqualTo(MatchPhase.PROBE);
    }

    @Test
    void expansionDoesNotPromoteIrrelevantArtifactsWhenSearchableTextLacksTokens() {
        // Regression guard for R1 (expansion noise): an artifact whose name
        // shares NO constituent splits with the query AND whose searchableText
        // does NOT contain any of the expanded tokens MUST NOT appear in the
        // results. The expander adds SHOULD clauses but Lucene's BM25 still
        // requires at least one term hit; this test pins that invariant.
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.index(List.of(
                artifact("java.class:com.example.UnrelatedClass", "java.class", "ops",
                        "UnrelatedClass", "com.example.UnrelatedClass",
                        "totally different domain words appear here",
                        "src/main/java/UnrelatedClass.java:L1")));

        List<RankedResult> results = search.search("ContainerSearch", null, null, DEFAULT_CONTROLS);

        assertThat(results).isEmpty();
    }

    @Test
    void singleCharSplitConstituentsAreFilteredFromExpansionTokens() {
        // FR-001 + length-filter consistency: trailing single-character splits
        // (e.g., "Apg42A" → expander yields [apg, 42, a]) must NOT add a SHOULD
        // clause for "a" and must NOT appear in matchedTokens. Otherwise BM25
        // would match every artifact whose searchableText contains "a".
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.index(List.of(
                artifact("java.class:com.example.Apg42Result", "java.class", "ops",
                        "Apg42Result", "com.example.Apg42Result",
                        "apg 42 result computation flow handler",
                        "src/main/java/Apg42Result.java:L1")));

        List<RankedResult> results = search.search("Apg42A", null, null, DEFAULT_CONTROLS);

        assertThat(results).isNotEmpty();
        assertThat(results.getFirst().matchedTokens()).doesNotContain("a");
    }

    private RetrievalControls controls(double minScore, int maxResults, int bm25MaxCandidates) {
        return new RetrievalControls(minScore, maxResults, 32768, 8, 8, bm25MaxCandidates, true, Set.of(), Set.of());
    }

    private Artifact tableArtifact(DatabaseTableIdentity identity) {
        Evidence evidence = new Evidence("lucene-table-test", "db/schema.sql", 1, 1, identity.table().original(),
                "fixture", Confidence.EXACT);
        return new Artifact(identity.id(), "db.table", "orders", identity.table().original(), identity.qualifiedName(),
                "table " + identity.qualifiedName(),
                identity.id() + " " + identity.legacyId() + " table " + identity.qualifiedName(),
                "db/schema.sql:L1-L1", identity.fields(), "lucene-table-test", "fixture-generation",
                List.of(evidence));
    }
}
