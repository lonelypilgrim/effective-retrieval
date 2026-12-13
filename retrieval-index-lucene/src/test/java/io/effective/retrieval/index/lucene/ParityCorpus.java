package io.effective.retrieval.index.lucene;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.MatchPhase;
import io.effective.retrieval.core.api.model.QueryFilters;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.api.model.TestScope;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Feature 196 (T003, FR-010): the L5 parity corpus — the 8 REAL benchmark args harvested from the
 * live OpenMRS/shopizer baselines (plan D6) + the FR-010(ii) generated edge-query enumeration + a
 * deterministic fixture corpus whose artifacts exercise every multi-word branch:
 *
 * <ul>
 *   <li>exact-name bucket (branch 1, score 1.0) + the exact-name skip in the wildcard pass;</li>
 *   <li>wildcard split-attribution (camelCase leading splits, earliest-probeTerm matchedTokens);</li>
 *   <li>containing-type join with ≥1 ACCEPTED (EXACT and PREFIX member tiers) AND ≥1
 *       tier-REJECTED (SUBSTRING_FALLBACK type tier) candidate;</li>
 *   <li>spring.endpoint kind; graph-derived artifacts with EMPTY searchableText (180 lesson);</li>
 *   <li>unicode / case / stopword-ish / wildcard-metachar / duplicate-token names;</li>
 *   <li>0/1/many-match shapes and an empty-multiToken query falling through to BM25.</li>
 * </ul>
 *
 * The tokenization/unicode/case/stopword-ish parity classes are UNCONDITIONAL corpus members
 * (plan-critique I-1b): the memoized {@code tokens(searchableText)} recompute runs on the default
 * (a+)+(b) path too, not just on the mechanism-(c) pushdown reserve.
 */
final class ParityCorpus {

    static final String GENERATION_ID = "generation-196";

    /** One harvested or generated searchCandidates argument tuple. */
    record SearchArgs(String label, String query, String kindFilter, int maxResults,
                      Set<String> requiredTokens, Set<String> prohibitedTokens) {
        SearchArgs(String label, String query, String kindFilter, int maxResults) {
            this(label, query, kindFilter, maxResults, Set.of(), Set.of());
        }

        RetrievalControls controls() {
            QueryFilters filters = new QueryFilters(Set.of(), Set.of(), requiredTokens,
                    prohibitedTokens, TestScope.ANY, Set.of());
            return new RetrievalControls(0.0, maxResults, 32768, 8, 8, 200, true,
                    Set.of(), Set.of(), null, filters);
        }
    }

    private ParityCorpus() {
    }

    /** Plan D6 — the 8 real benchmark args (OpenMRS 013/053/076/079/086/088 + shopizer 008/039). */
    static List<SearchArgs> realBenchmarkArgs() {
        return List.of(
                new SearchArgs("openmrs-013", "PatientServiceImpl savePatient", "java.method", 5),
                new SearchArgs("openmrs-053", "Context getPatientService", "java.method", 5),
                new SearchArgs("openmrs-076", "PatientServiceTest createPatient", "test.junit.method", 20),
                new SearchArgs("openmrs-079", "OrderServiceTest discontinue", "test.junit.method", 20),
                new SearchArgs("openmrs-086", "PatientServiceImpl savePatient", "java.method", 5,
                        Set.of("PatientServiceImpl", "savePatient"), Set.of()),
                new SearchArgs("openmrs-088", "PatientServiceImpl savePatient", "java.method", 10,
                        Set.of(), Set.of("DAO")),
                new SearchArgs("shopizer-008", "ProductApi create", "spring.endpoint", 5),
                new SearchArgs("shopizer-039", "DataUtilsTest getWeight", "test.junit.method", 10));
    }

    /** FR-010(ii) — the generated edge-query enumeration. */
    static List<SearchArgs> generatedEdgeArgs() {
        return List.of(
                new SearchArgs("edge-exact-name", "OrderService listAll", null, 20),
                new SearchArgs("edge-case-upper", "ORDERSERVICE LISTALL", null, 20),
                new SearchArgs("edge-blank-token", "OrderService  listAll", null, 20),
                new SearchArgs("edge-duplicate-token", "OrderService OrderService", null, 20),
                new SearchArgs("edge-camelcase-split", "ContainerSearch deploy", null, 20),
                new SearchArgs("edge-unicode", "ÜbersichtService anzeigen", null, 20),
                new SearchArgs("edge-unicode-dotted-i", "İstanbulService route", null, 20),
                new SearchArgs("edge-stopwordish", "TheOrderService the", null, 20),
                new SearchArgs("edge-metachar-star", "Order*Service wild", null, 20),
                new SearchArgs("edge-metachar-question", "Or?erThing list", null, 20),
                new SearchArgs("edge-metachar-backslash", "Back\\slashService token", null, 20),
                new SearchArgs("edge-bm25-fallthrough", "widgetfoo barbaz", null, 20),
                new SearchArgs("edge-zero-match", "Zzzz qqqq", null, 20),
                new SearchArgs("edge-empty-searchable-text", "OrderServiceGraph nothing", null, 20),
                new SearchArgs("edge-single-token", "PatientServiceImpl", "java.class", 20),
                new SearchArgs("edge-single-token-lower", "orderservice", null, 20),
                new SearchArgs("edge-three-token-intermediate", "OrderService customers listAll", null, 20));
    }

    static List<SearchArgs> allArgs() {
        List<SearchArgs> all = new ArrayList<>(realBenchmarkArgs());
        all.addAll(generatedEdgeArgs());
        return List.copyOf(all);
    }

    /** The deterministic fixture corpus. Every artifact id below is referenced by an assertion. */
    static List<Artifact> fixtureArtifacts() {
        return List.of(
                // --- 013/086/088 family ---
                artifact("java.class:org.openmrs.api.impl.PatientServiceImpl", "java.class", "api",
                        "PatientServiceImpl", "org.openmrs.api.impl.PatientServiceImpl",
                        "PatientServiceImpl savePatient getPatient patient service impl",
                        "api/src/main/java/org/openmrs/api/impl/PatientServiceImpl.java"),
                artifact("java.method:org.openmrs.api.impl.PatientServiceImpl#savePatient(Patient)",
                        "java.method", "api", "savePatient",
                        "org.openmrs.api.impl.PatientServiceImpl#savePatient",
                        "savePatient PatientServiceImpl patient save",
                        "api/src/main/java/org/openmrs/api/impl/PatientServiceImpl.java"),
                artifact("java.method:org.openmrs.api.impl.PatientServiceImpl#getPatient(Integer)",
                        "java.method", "api", "getPatient",
                        "org.openmrs.api.impl.PatientServiceImpl#getPatient",
                        "getPatient PatientServiceImpl patient get",
                        "api/src/main/java/org/openmrs/api/impl/PatientServiceImpl.java"),
                artifact("java.method:org.openmrs.api.db.hibernate.HibernatePatientDAO#savePatient(Patient)",
                        "java.method", "api", "savePatient",
                        "org.openmrs.api.db.hibernate.HibernatePatientDAO#savePatient",
                        "savePatient HibernatePatientDAO DAO patient save dao",
                        "api/src/main/java/org/openmrs/api/db/hibernate/HibernatePatientDAO.java"),
                // --- 053 family (join-only accept + join tier-reject) ---
                artifact("java.class:org.openmrs.api.context.Context", "java.class", "api",
                        "Context", "org.openmrs.api.context.Context",
                        "Context getPatientService getService context service locator",
                        "api/src/main/java/org/openmrs/api/context/Context.java"),
                artifact("java.method:org.openmrs.api.context.Context#getPatientService()",
                        "java.method", "api", "getPatientService",
                        "org.openmrs.api.context.Context#getPatientService",
                        "getPatientService Context patient service get",
                        "api/src/main/java/org/openmrs/api/context/Context.java"),
                artifact("java.method:org.openmrs.api.context.support.ServiceHolder#getPatientServiceHolder()",
                        "java.method", "api", "getPatientServiceHolder",
                        "org.openmrs.api.context.support.ServiceHolder#getPatientServiceHolder",
                        "getPatientServiceHolder holder",
                        "api/src/main/java/org/openmrs/api/context/support/ServiceHolder.java"),
                // --- 076/079 family (join accept EXACT + PREFIX, tier-reject) ---
                artifact("test.junit.method:org.openmrs.api.PatientServiceTest#createPatient()",
                        "test.junit.method", "api", "createPatient",
                        "org.openmrs.api.PatientServiceTest#createPatient",
                        "createPatient PatientServiceTest create patient test",
                        "api/src/test/java/org/openmrs/api/PatientServiceTest.java"),
                artifact("test.junit.method:org.openmrs.api.OrderServiceTest#discontinue()",
                        "test.junit.method", "api", "discontinue",
                        "org.openmrs.api.OrderServiceTest#discontinue",
                        "discontinue OrderServiceTest order test",
                        "api/src/test/java/org/openmrs/api/OrderServiceTest.java"),
                artifact("test.junit.method:org.openmrs.api.OrderServiceTest#discontinueOrder()",
                        "test.junit.method", "api", "discontinueOrder",
                        "org.openmrs.api.OrderServiceTest#discontinueOrder",
                        "discontinueOrder OrderServiceTest order test",
                        "api/src/test/java/org/openmrs/api/OrderServiceTest.java"),
                artifact("test.junit.method:com.orderservicetest.util.HelperTest#format()",
                        "test.junit.method", "api", "format",
                        "com.orderservicetest.util.HelperTest#format",
                        "format helper test",
                        "api/src/test/java/com/orderservicetest/util/HelperTest.java"),
                // --- shopizer family ---
                artifact("spring.endpoint:POST /api/v1/private/product", "spring.endpoint", "shop",
                        "ProductApi.create", "com.salesmanager.shop.api.ProductApi#create",
                        "ProductApi create product api endpoint POST",
                        "shop/src/main/java/com/salesmanager/shop/api/ProductApi.java"),
                artifact("test.junit.method:com.salesmanager.test.DataUtilsTest#getWeight()",
                        "test.junit.method", "shop", "getWeight",
                        "com.salesmanager.test.DataUtilsTest#getWeight",
                        "getWeight DataUtilsTest weight data utils test",
                        "shop/src/test/java/com/salesmanager/test/DataUtilsTest.java"),
                // --- edge classes ---
                artifact("java.class:com.example.OrderService", "java.class", "orders",
                        "OrderService", "com.example.OrderService",
                        "OrderService listAll customers orderservice list",
                        "src/main/java/com/example/OrderService.java"),
                artifact("java.class:com.example.UserOrderService", "java.class", "orders",
                        "UserOrderService", "com.example.UserOrderService",
                        "UserOrderService listAll customers list",
                        "src/main/java/com/example/UserOrderService.java"),
                artifact("java.class:com.example.OrderServiceGraph", "java.class", "orders",
                        "OrderServiceGraph", "com.example.OrderServiceGraph",
                        "", // graph-derived: EMPTY searchableText (the 180 lesson)
                        "src/main/java/com/example/OrderServiceGraph.java"),
                artifact("java.class:com.example.SearchContainer", "java.class", "infra",
                        "SearchContainer", "com.example.SearchContainer",
                        "SearchContainer deploy run",
                        "src/main/java/com/example/SearchContainer.java"),
                artifact("java.class:com.example.ÜbersichtService", "java.class", "i18n",
                        "ÜbersichtService", "com.example.ÜbersichtService",
                        "ÜbersichtService anzeigen übersicht service",
                        "src/main/java/com/example/UebersichtService.java"),
                artifact("java.class:com.example.İstanbulService", "java.class", "i18n",
                        "İstanbulService", "com.example.İstanbulService",
                        "İstanbulService route istanbul",
                        "src/main/java/com/example/IstanbulService.java"),
                artifact("java.class:com.example.TheOrderService", "java.class", "orders",
                        "TheOrderService", "com.example.TheOrderService",
                        "TheOrderService the and of list",
                        "src/main/java/com/example/TheOrderService.java"),
                artifact("java.class:com.example.Order*Service", "java.class", "orders",
                        "Order*Service", "com.example.Order*Service",
                        "Order*Service wild star list",
                        "src/main/java/com/example/OrderStarService.java"),
                artifact("java.class:com.example.Or?erThing", "java.class", "orders",
                        "Or?erThing", "com.example.Or?erThing",
                        "Or?erThing list question",
                        "src/main/java/com/example/OrQuestionThing.java"),
                artifact("java.class:com.example.Back\\slashService", "java.class", "orders",
                        "Back\\slashService", "com.example.Back\\slashService",
                        "Back\\slashService token escape",
                        "src/main/java/com/example/BackslashService.java"),
                artifact("java.class:com.example.GadgetThing", "java.class", "misc",
                        "GadgetThing", "com.example.GadgetThing",
                        "widgetfoo barbaz gadget",
                        "src/main/java/com/example/GadgetThing.java"));
    }

    /** Indexes the fixture corpus and asserts the branch-coverage preconditions (T003 acceptance). */
    static LuceneArtifactSearch indexedFixture() {
        // Feature 351 (FR-025): pin `legacy` EXPLICITLY rather than inheriting the default. This
        // suite's invariant is "scores/rows do not drift", and a deliberate default flip to
        // identifier-aware would drift them for a reason that is not a regression. Inheriting the
        // default would turn that into a red build about the wrong thing; pinning keeps this
        // oracle measuring what it was written to measure.
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.configure(TokenizationFixtures.profileWith(TokenizationMode.LEGACY), d -> { });
        search.index(fixtureArtifacts(), GENERATION_ID);
        assertBranchCoverage(search);
        return search;
    }

    /**
     * T003 acceptance: the fixture builder asserts its OWN branch-coverage preconditions so corpus
     * rot is loud. Pure {@link IllegalStateException}s (usable from any test or setup path).
     */
    static void assertBranchCoverage(LuceneArtifactSearch search) {
        // (1) join ACCEPT tiers, asserted on the pure ladder directly (kind + name design):
        // 079 join-only candidate = type EXACT + member EXACT.
        MemberQueryRanker.MemberRankScore joinExact = MemberQueryRanker.score(
                new MemberQueryRanker.MemberQuery("orderservicetest", "discontinue"),
                MemberQueryRanker.MemberCandidate.from(
                        "test.junit.method:org.openmrs.api.OrderServiceTest#discontinue()",
                        "test.junit.method:org.openmrs.api.orderservicetest#discontinue()",
                        "discontinue", "org.openmrs.api.orderservicetest#discontinue",
                        "api/src/test/java/org/openmrs/api/OrderServiceTest.java"));
        require(joinExact.typeTier() == MemberQueryRanker.TypeTier.EXACT
                        && joinExact.memberTier() == MemberQueryRanker.MemberTier.EXACT,
                "join EXACT/EXACT accept candidate missing");
        // (2) second join accept at a DIFFERENT member tier (PREFIX).
        MemberQueryRanker.MemberRankScore joinPrefix = MemberQueryRanker.score(
                new MemberQueryRanker.MemberQuery("orderservicetest", "discontinue"),
                MemberQueryRanker.MemberCandidate.from(
                        "test.junit.method:org.openmrs.api.OrderServiceTest#discontinueOrder()",
                        "test.junit.method:org.openmrs.api.orderservicetest#discontinueorder()",
                        "discontinueorder", "org.openmrs.api.orderservicetest#discontinueorder",
                        "api/src/test/java/org/openmrs/api/OrderServiceTest.java"));
        require(joinPrefix.memberTier() == MemberQueryRanker.MemberTier.PREFIX,
                "join PREFIX member-tier accept candidate missing");
        // (3) join tier-REJECT: leading token only in a PACKAGE segment ⇒ SUBSTRING_FALLBACK.
        MemberQueryRanker.MemberRankScore joinReject = MemberQueryRanker.score(
                new MemberQueryRanker.MemberQuery("orderservicetest", "discontinue"),
                MemberQueryRanker.MemberCandidate.from(
                        "test.junit.method:com.orderservicetest.util.HelperTest#format()",
                        "test.junit.method:com.orderservicetest.util.helpertest#format()",
                        "format", "com.orderservicetest.util.helpertest#format",
                        "api/src/test/java/com/orderservicetest/util/HelperTest.java"));
        require(joinReject.typeTier() == MemberQueryRanker.TypeTier.SUBSTRING_FALLBACK,
                "join SUBSTRING_FALLBACK tier-reject candidate missing");

        // (4) the served 079 results prove the join branch fires end-to-end: accept present once,
        // tier-reject absent.
        List<RankedResult> joinResults = search.searchCandidates("OrderServiceTest discontinue",
                "test.junit.method", null, new SearchArgs("pre", "x y", null, 20).controls());
        List<String> joinIds = joinResults.stream().map(RankedResult::artifactId).toList();
        require(joinIds.contains("test.junit.method:org.openmrs.api.OrderServiceTest#discontinue()"),
                "join accept candidate not served");
        require(joinIds.contains("test.junit.method:org.openmrs.api.OrderServiceTest#discontinueOrder()"),
                "join PREFIX accept candidate not served");
        require(!joinIds.contains("test.junit.method:com.orderservicetest.util.HelperTest#format()"),
                "join tier-reject candidate unexpectedly served");
        require(new LinkedHashSet<>(joinIds).size() == joinIds.size(),
                "duplicate ids served (seenIds first-wins broken in fixture)");

        // (5) the 013 arg yields ≥2 wildcard-admitted members (many-match shape).
        List<RankedResult> m013 = search.searchCandidates("PatientServiceImpl savePatient",
                "java.method", null, new SearchArgs("pre", "x y", null, 5).controls());
        require(m013.size() >= 2, "013 arg must yield >=2 candidates, got " + m013.size());

        // (6) the spring.endpoint arg serves the endpoint artifact via the wildcard branch.
        List<RankedResult> endpoint = search.searchCandidates("ProductApi create",
                "spring.endpoint", null, new SearchArgs("pre", "x y", null, 5).controls());
        require(endpoint.stream().anyMatch(r -> r.artifactId().equals("spring.endpoint:POST /api/v1/private/product")),
                "spring.endpoint candidate not served");

        // (7) exact-name bucket: leading-token exact-name doc at probe score 1.0.
        List<RankedResult> exact = search.searchCandidates("OrderService listAll",
                null, null, new SearchArgs("pre", "x y", null, 20).controls());
        require(exact.stream().anyMatch(r -> r.artifactId().equals("java.class:com.example.OrderService")
                        && r.matchPhase() == MatchPhase.PROBE && r.score() == 1.0),
                "exact-name bucket candidate missing or not at score 1.0");
        // (8) graph-derived EMPTY-searchableText artifact is REJECTED by the non-leading gate.
        require(exact.stream().noneMatch(r -> r.artifactId().equals("java.class:com.example.OrderServiceGraph")),
                "empty-searchableText artifact must be rejected by the non-leading-token gate");

        // (9) BM25 fall-through: the multiToken result is empty so BM25 rows are served.
        List<RankedResult> bm25 = search.searchCandidates("widgetfoo barbaz",
                null, null, new SearchArgs("pre", "x y", null, 20).controls());
        require(!bm25.isEmpty() && bm25.stream().allMatch(r -> r.matchPhase() == MatchPhase.BM25),
                "BM25 fall-through arg must serve only BM25 rows");

        // (10) zero-match arg is honestly empty.
        require(search.searchCandidates("Zzzz qqqq", null, null,
                        new SearchArgs("pre", "x y", null, 20).controls()).isEmpty(),
                "zero-match arg must serve no rows");
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new IllegalStateException("ParityCorpus precondition failed: " + message);
        }
    }

    private static Artifact artifact(String id, String kind, String module, String name,
            String qualifiedName, String searchableText, String sourceLocation) {
        Evidence evidence = new Evidence("test-fixture", sourceLocation, 1, 1, name, "fixture",
                Confidence.EXACT);
        return new Artifact(id, kind, module, name, qualifiedName, "summary for " + name,
                searchableText, sourceLocation, Map.of(), "test-fixture", GENERATION_ID, List.of(evidence));
    }
}
