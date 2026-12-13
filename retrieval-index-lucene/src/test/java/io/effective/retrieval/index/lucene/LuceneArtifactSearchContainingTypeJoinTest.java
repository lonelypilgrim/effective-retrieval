package io.effective.retrieval.index.lucene;

import static io.effective.retrieval.index.lucene.LuceneArtifactSearchFixtures.DEFAULT_CONTROLS;
import static io.effective.retrieval.index.lucene.LuceneArtifactSearchFixtures.artifact;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.MatchPhase;
import io.effective.retrieval.core.api.model.QueryFilters;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.api.model.TestScope;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * Feature 125 — compound test-query recall: the cross-artifact containing-type JOIN in
 * {@code multiTokenProbe}. A query that mixes a containing-TYPE context token with a MEMBER token
 * (e.g. "OrderServiceTest discontinue") now surfaces the member artifacts of the matching type,
 * scored on the feature-119 ladder (NOT BM25). Each test asserts a distinct behaviour with EXACT
 * id/rank/phase/score (ladder bands; ×0.7 test-scope deranking accounted for) and explanation.
 */
class LuceneArtifactSearchContainingTypeJoinTest {

    private static RankedResult byId(List<RankedResult> results, String id) {
        return results.stream().filter(r -> r.artifactId().equals(id)).findFirst().orElse(null);
    }

    // --- T002: test-method join, exact containing type, test-scope deranking ---------------------
    @Test
    void testMethodJoinedByExactContainingTypeAndMemberToken() {
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.index(List.of(
                artifact("java.class:com.example.OrderServiceTest", "java.class", "api",
                        "OrderServiceTest", "com.example.OrderServiceTest",
                        "OrderServiceTest com.example.OrderServiceTest",
                        "/api/src/test/java/com/example/OrderServiceTest.java"),
                artifact("test.junit.method:com.example.OrderServiceTest#discontinueOrder_shouldFail",
                        "test.junit.method", "api", "discontinueOrder_shouldFail",
                        "com.example.OrderServiceTest#discontinueOrder_shouldFail",
                        "discontinueOrder_shouldFail com.example.OrderServiceTest assertThrows",
                        "/api/src/test/java/com/example/OrderServiceTest.java")), "generation-125");

        List<RankedResult> results = search.search("OrderServiceTest discontinue", null, null, DEFAULT_CONTROLS);

        RankedResult method = byId(results,
                "test.junit.method:com.example.OrderServiceTest#discontinueOrder_shouldFail");
        assertThat(method).isNotNull();
        assertThat(method.matchPhase()).isEqualTo(MatchPhase.PROBE);
        // type EXACT (0.95) + member PREFIX (0.02) = 0.97, then ×0.7 test-scope deranking = 0.679.
        assertThat(method.score()).isCloseTo(0.679, within(0.0005));
        assertThat(method.explanation()).contains("type EXACT").contains("member PREFIX");
    }

    // --- T003: production-method join via the production type ------------------------------------
    @Test
    void productionMethodJoinedWhenLeadingTokenIsTheProductionType() {
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.index(List.of(
                artifact("java.method:com.example.OrderService#discontinueOrder", "java.method", "api",
                        "discontinueOrder", "com.example.OrderService#discontinueOrder",
                        "discontinueOrder com.example.OrderService Order reason",
                        "/api/src/main/java/com/example/OrderService.java")), "generation-125");

        List<RankedResult> results = search.search("OrderService discontinue", null, null, DEFAULT_CONTROLS);

        RankedResult method = byId(results, "java.method:com.example.OrderService#discontinueOrder");
        assertThat(method).isNotNull();
        assertThat(method.matchPhase()).isEqualTo(MatchPhase.PROBE);
        // type EXACT (0.95) + member PREFIX (0.02) = 0.97, no deranking (production scope).
        assertThat(method.score()).isCloseTo(0.97, within(0.0005));
        assertThat(method.explanation()).contains("type EXACT").contains("member PREFIX");
    }

    // --- T004: exact member name join -----------------------------------------------------------
    @Test
    void exactMemberNameJoinScoresTopBand() {
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.index(List.of(
                artifact("java.method:com.example.PatientServiceImpl#savePatient", "java.method", "api",
                        "savePatient", "com.example.PatientServiceImpl#savePatient",
                        "savePatient com.example.PatientServiceImpl Patient",
                        "/api/src/main/java/com/example/PatientServiceImpl.java")), "generation-125");

        List<RankedResult> results = search.search("PatientServiceImpl savePatient", null, null, DEFAULT_CONTROLS);

        RankedResult method = byId(results, "java.method:com.example.PatientServiceImpl#savePatient");
        assertThat(method).isNotNull();
        assertThat(method.matchPhase()).isEqualTo(MatchPhase.PROBE);
        // type EXACT (0.95) + member EXACT (0.03) = 0.98.
        assertThat(method.score()).isCloseTo(0.98, within(0.0005));
        assertThat(method.explanation()).contains("type EXACT").contains("member EXACT");
    }

    // --- T005: negative — non-matching containing type ------------------------------------------
    @Test
    void memberWithNonMatchingContainingTypeIsNotJoined() {
        // Pinned to LEGACY deliberately. This control's premise is that a query token which is only
        // PART of an identifier (`discontinue` of `discontinueOrder`) does not match on its own, so
        // any hit must have come from the containing-type join. Identifier-aware tokenization makes
        // that partial match by design -- it is the feature, not a regression -- which would make
        // the control vacuous rather than failing honestly. The join's behaviour is unchanged; only
        // the premise the control needs is. The cost of the new default is asserted on purpose in
        // IdentifierAwareSuffixCollisionTest.
        LuceneArtifactSearch search = legacySearch();
        search.index(List.of(
                artifact("java.method:com.example.OrderService#discontinueOrder", "java.method", "api",
                        "discontinueOrder", "com.example.OrderService#discontinueOrder",
                        "discontinueOrder com.example.OrderService",
                        "/api/src/main/java/com/example/OrderService.java")), "generation-125");

        List<RankedResult> results = search.search("PaymentServiceTest discontinue", null, null, DEFAULT_CONTROLS);

        assertThat(byId(results, "java.method:com.example.OrderService#discontinueOrder")).isNull();
    }

    // --- T006: negative — non-matching member token ---------------------------------------------
    @Test
    void memberWithNonMatchingMemberTokenIsNotJoined() {
        // Pinned to LEGACY for the same reason: `saveOrder` shares the constituent `order` with
        // `discontinueOrder`, so under identifier-aware the member token is no longer non-matching.
        LuceneArtifactSearch search = legacySearch();
        search.index(List.of(
                artifact("java.method:com.example.OrderService#discontinueOrder", "java.method", "api",
                        "discontinueOrder", "com.example.OrderService#discontinueOrder",
                        "discontinueOrder com.example.OrderService",
                        "/api/src/main/java/com/example/OrderService.java")), "generation-125");

        List<RankedResult> results = search.search("OrderService saveOrder", null, null, DEFAULT_CONTROLS);

        assertThat(byId(results, "java.method:com.example.OrderService#discontinueOrder")).isNull();
    }

    // --- T007: negative — package-segment collision rejected (only SIMPLE-type bands accepted) ---
    @Test
    void packageSegmentCollisionIsRejected() {
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.index(List.of(
                // The leading token "order" is in the PACKAGE (com.order.api) but the simple type is
                // FooService — typeTier would be SUBSTRING_FALLBACK, which the join rejects.
                artifact("java.method:com.order.api.FooService#run", "java.method", "api",
                        "run", "com.order.api.FooService#run",
                        "run com.order.api.FooService",
                        "/api/src/main/java/com/order/api/FooService.java")), "generation-125");

        List<RankedResult> results = search.search("order run", null, null, DEFAULT_CONTROLS);

        // The join must NOT promote it (its simple type FooService does not contain "order" — only the
        // package does, a SUBSTRING_FALLBACK tier the join rejects). It may still surface via BM25
        // fallback (its name == "run"), but never as a PROBE-phase ladder match.
        RankedResult hit = byId(results, "java.method:com.order.api.FooService#run");
        if (hit != null) {
            assertThat(hit.matchPhase()).isEqualTo(MatchPhase.BM25);
        }
    }

    // --- T008: negative — the JOIN never promotes a non-member kind -----------------------------
    @Test
    void nonMemberKindIsNotJoined() {
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.index(List.of(
                // A java.class whose OWN name does NOT contain the leading token "ordercontext" (so the
                // existing name-wildcard probe path cannot fire), but whose qualifiedName DOES contain it
                // as a package segment. The member-kind FILTER must keep this class out of the join.
                artifact("java.class:com.ordercontext.Widget", "java.class", "ui",
                        "Widget", "com.ordercontext.Widget",
                        "Widget render com.ordercontext.Widget",
                        "/ui/src/main/java/com/ordercontext/Widget.java")), "generation-125");

        List<RankedResult> results = search.search("ordercontext render", null, null, DEFAULT_CONTROLS);

        // The class is NOT a member kind, so the join never adds it as a PROBE result. (It may still
        // appear via BM25 fallback since the join — and thus the probe — is empty.)
        RankedResult cls = byId(results, "java.class:com.ordercontext.Widget");
        if (cls != null) {
            assertThat(cls.matchPhase()).isEqualTo(MatchPhase.BM25);
        }
    }

    // --- T009: 3-token intermediate-token presence gate -----------------------------------------
    @Test
    void intermediateTokenPresenceGateFiltersMembers() {
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.index(List.of(
                artifact("java.method:com.example.OrderService#discontinueOrder", "java.method", "api",
                        "discontinueOrder", "com.example.OrderService#discontinueOrder",
                        "discontinueOrder com.example.OrderService async path",
                        "/api/src/main/java/com/example/OrderService.java"),
                artifact("java.method:com.example.OrderService#discontinueVisit", "java.method", "api",
                        "discontinueVisit", "com.example.OrderService#discontinueVisit",
                        "discontinueVisit com.example.OrderService sync path",
                        "/api/src/main/java/com/example/OrderService.java")), "generation-125");

        List<RankedResult> results = search.search("OrderService async discontinue", null, null, DEFAULT_CONTROLS);

        // Only the member whose searchableText contains the intermediate token "async" is joined.
        assertThat(byId(results, "java.method:com.example.OrderService#discontinueOrder")).isNotNull();
        assertThat(byId(results, "java.method:com.example.OrderService#discontinueVisit")).isNull();
    }

    // --- T010: dedup with the existing single-artifact split-wildcard path -----------------------
    @Test
    void memberMatchedByBothPathsAppearsExactlyOnce() {
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        // The member name "orderservicehandler" contains the leading split "order"/"service" so it is
        // also eligible for the existing split-wildcard branch; the join must not duplicate it.
        search.index(List.of(
                artifact("java.method:com.example.OrderService#orderServiceHandler", "java.method", "api",
                        "orderServiceHandler", "com.example.OrderService#orderServiceHandler",
                        "orderServiceHandler com.example.OrderService handler",
                        "/api/src/main/java/com/example/OrderService.java")), "generation-125");

        List<RankedResult> results = search.search("OrderService handler", null, null, DEFAULT_CONTROLS);

        long count = results.stream()
                .filter(r -> r.artifactId().equals("java.method:com.example.OrderService#orderServiceHandler"))
                .count();
        assertThat(count).isEqualTo(1L);
    }

    // --- T011: join results rank below an exact-name probe --------------------------------------
    @Test
    void joinResultRanksBelowExactNameProbe() {
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.index(List.of(
                // An artifact whose OWN name == the leading token, with the member token in its text →
                // exact-name probe at 1.0.
                artifact("java.class:com.example.PatientService", "java.class", "api",
                        "patientservice", "com.example.PatientService",
                        "patientservice savePatient com.example.PatientService",
                        "/api/src/main/java/com/example/PatientService.java"),
                artifact("java.method:com.example.PatientService#savePatient", "java.method", "api",
                        "savePatient", "com.example.PatientService#savePatient",
                        "savePatient com.example.PatientService",
                        "/api/src/main/java/com/example/PatientService.java")), "generation-125");

        List<RankedResult> results = search.search("patientservice savePatient", null, null, DEFAULT_CONTROLS);

        RankedResult exactName = byId(results, "java.class:com.example.PatientService");
        RankedResult joined = byId(results, "java.method:com.example.PatientService#savePatient");
        assertThat(exactName).isNotNull();
        assertThat(joined).isNotNull();
        assertThat(exactName.score()).isCloseTo(1.0, within(0.0005));
        assertThat(joined.score()).isLessThan(exactName.score());
        assertThat(exactName.rank()).isLessThan(joined.rank());
    }

    // --- T012: determinism across insertion order -----------------------------------------------
    @Test
    void joinIsDeterministicAcrossInsertionOrder() {
        Artifact cls = artifact("java.class:com.example.OrderServiceTest", "java.class", "api",
                "OrderServiceTest", "com.example.OrderServiceTest",
                "OrderServiceTest com.example.OrderServiceTest",
                "/api/src/test/java/com/example/OrderServiceTest.java");
        Artifact m1 = artifact("test.junit.method:com.example.OrderServiceTest#discontinueOrder_a",
                "test.junit.method", "api", "discontinueOrder_a",
                "com.example.OrderServiceTest#discontinueOrder_a",
                "discontinueOrder_a com.example.OrderServiceTest",
                "/api/src/test/java/com/example/OrderServiceTest.java");
        Artifact m2 = artifact("test.junit.method:com.example.OrderServiceTest#discontinueOrder_b",
                "test.junit.method", "api", "discontinueOrder_b",
                "com.example.OrderServiceTest#discontinueOrder_b",
                "discontinueOrder_b com.example.OrderServiceTest",
                "/api/src/test/java/com/example/OrderServiceTest.java");

        LuceneArtifactSearch a = new LuceneArtifactSearch();
        a.index(List.of(cls, m1, m2), "generation-125");
        LuceneArtifactSearch b = new LuceneArtifactSearch();
        b.index(List.of(m2, cls, m1), "generation-125");

        List<RankedResult> ra = a.search("OrderServiceTest discontinue", null, null, DEFAULT_CONTROLS);
        List<RankedResult> rb = b.search("OrderServiceTest discontinue", null, null, DEFAULT_CONTROLS);

        assertThat(ra.stream().map(RankedResult::artifactId).toList())
                .isEqualTo(rb.stream().map(RankedResult::artifactId).toList());
        assertThat(ra.stream().map(RankedResult::score).toList())
                .isEqualTo(rb.stream().map(RankedResult::score).toList());
        assertThat(ra.stream().map(RankedResult::rank).toList())
                .isEqualTo(rb.stream().map(RankedResult::rank).toList());
    }

    // --- T013: probe non-empty (via join) short-circuits BM25 -----------------------------------
    @Test
    void joinResultShortCircuitsBm25Fallback() {
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.index(List.of(
                artifact("java.method:com.example.OrderService#discontinueOrder", "java.method", "api",
                        "discontinueOrder", "com.example.OrderService#discontinueOrder",
                        "discontinueOrder com.example.OrderService",
                        "/api/src/main/java/com/example/OrderService.java"),
                // BM25-only candidate: shares the token "discontinue" only in searchableText, no
                // type/member join eligibility (name/type unrelated).
                artifact("java.class:com.example.LoggerImpl", "java.class", "logging",
                        "LoggerImpl", "com.example.LoggerImpl",
                        "LoggerImpl discontinue trace event",
                        "/api/src/main/java/com/example/LoggerImpl.java")), "generation-125");

        List<RankedResult> results = search.search("OrderService discontinue", null, null, DEFAULT_CONTROLS);

        assertThat(byId(results, "java.method:com.example.OrderService#discontinueOrder")).isNotNull();
        // BM25 was short-circuited because the probe (join) returned a result.
        assertThat(byId(results, "java.class:com.example.LoggerImpl")).isNull();
        assertThat(results).allMatch(r -> r.matchPhase() == MatchPhase.PROBE);
    }

    // --- T014: BM25 fallback unchanged when the join is empty ------------------------------------
    @Test
    void bm25FallbackUnchangedWhenJoinEmpty() {
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.index(List.of(
                artifact("java.class:com.example.LoggerImpl", "java.class", "logging",
                        "LoggerImpl", "com.example.LoggerImpl",
                        "LoggerImpl orderservice discontinue trace event",
                        "/api/src/main/java/com/example/LoggerImpl.java")), "generation-125");

        List<RankedResult> results = search.search("orderservice discontinue", null, null, DEFAULT_CONTROLS);

        assertThat(results).hasSize(1);
        assertThat(results.get(0).artifactId()).isEqualTo("java.class:com.example.LoggerImpl");
        assertThat(results.get(0).matchPhase()).isEqualTo(MatchPhase.BM25);
    }

    // --- T015: user kindFilter intersects the member-kind set -----------------------------------
    @Test
    void userKindFilterIntersectsMemberKinds() {
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.index(List.of(
                artifact("java.method:com.example.OrderService#discontinueOrder", "java.method", "api",
                        "discontinueOrder", "com.example.OrderService#discontinueOrder",
                        "discontinueOrder com.example.OrderService",
                        "/api/src/main/java/com/example/OrderService.java"),
                artifact("test.junit.method:com.example.OrderServiceTest#discontinueOrder_shouldFail",
                        "test.junit.method", "api", "discontinueOrder_shouldFail",
                        "com.example.OrderServiceTest#discontinueOrder_shouldFail",
                        "discontinueOrder_shouldFail com.example.OrderServiceTest",
                        "/api/src/test/java/com/example/OrderServiceTest.java")), "generation-125");

        RetrievalControls onlyMethods = DEFAULT_CONTROLS.withQueryFilters(new QueryFilters(
                Set.of("java.method"), Set.of(), Set.of(), Set.of(), TestScope.ANY, Set.of()));
        List<RankedResult> results = search.search("OrderService discontinue", null, null, onlyMethods);

        assertThat(byId(results, "java.method:com.example.OrderService#discontinueOrder")).isNotNull();
        assertThat(byId(results,
                "test.junit.method:com.example.OrderServiceTest#discontinueOrder_shouldFail")).isNull();
    }

    // --- T016: generic, non-OpenMRS domain ------------------------------------------------------
    @Test
    void genericNonOpenmrsDomainIsJoined() {
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.index(List.of(
                artifact("java.method:com.acme.widget.WidgetCatalog#findWidget", "java.method", "catalog",
                        "findWidget", "com.acme.widget.WidgetCatalog#findWidget",
                        "findWidget com.acme.widget.WidgetCatalog Widget",
                        "/catalog/src/main/java/com/acme/widget/WidgetCatalog.java")), "generation-125");

        List<RankedResult> results = search.search("WidgetCatalog findWidget", null, null, DEFAULT_CONTROLS);

        RankedResult method = byId(results, "java.method:com.acme.widget.WidgetCatalog#findWidget");
        assertThat(method).isNotNull();
        assertThat(method.matchPhase()).isEqualTo(MatchPhase.PROBE);
        // type EXACT (0.95) + member EXACT (0.03) = 0.98.
        assertThat(method.score()).isCloseTo(0.98, within(0.0005));
    }

    /** A search pinned to LEGACY, for controls whose premise is whole-token matching. */
    private static LuceneArtifactSearch legacySearch() {
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.configure(TokenizationFixtures.profileWith(TokenizationMode.LEGACY), d -> { });
        return search;
    }
}
