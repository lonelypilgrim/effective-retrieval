package io.effective.retrieval.index.lucene;

import static io.effective.retrieval.index.lucene.LuceneArtifactSearchFixtures.DEFAULT_CONTROLS;
import static io.effective.retrieval.index.lucene.LuceneArtifactSearchFixtures.artifact;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.MatchPhase;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.RetrievalControls;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * Feature 090 — equivalence proof for the indexed-query candidate generation that replaced the
 * {@code MatchAllDocsQuery} full-scan in {@link LuceneArtifactSearch#search} 's single-token
 * deterministic identifier probe ({@code probeMatches}).
 *
 * <p>The proof is DIFFERENTIAL: an in-test {@link #fullScanOracle} re-implements the OLD full-scan
 * probe predicate (classify EVERY artifact into exact 1.0 / affix domain-core 0.95 / contains 0.85,
 * sort by the same total order, dedup-by-id keeping the best, rank 1-based) directly over the
 * fixture {@link Artifact} list — completely independent of the production Lucene path. Each test
 * asserts the production {@code search(...)} output (which now uses the indexed candidate query)
 * equals the oracle EXACTLY: ids, ranks, scores (±1e-9), phase, matchedFields, explanation,
 * matchedTokens. If the indexed candidate query were not a true superset of the predicate, or the
 * predicate had drifted, a query shape would diverge here.
 *
 * <p>Scope: the SINGLE-TOKEN probe only. Multi-token queries take the {@code multiTokenProbe} early
 * return (a different, already-indexed path) and are covered by their own tests; the oracle here is
 * exercised with single-token queries so it models exactly the {@code probeMatches} contribution
 * after the (possible) exact-id phase.
 */
class LuceneArtifactSearchProbeEquivalenceTest {

    private static final String PROD = "module/src/main/java/com/example/";

    // Default affixes (066) — the oracle must use the SAME lists the production probe reads.
    private static final List<String> PREFIXES = SearchSettings.DEFAULT_AFFIX_PREFIXES;
    private static final List<String> SUFFIXES = SearchSettings.DEFAULT_AFFIX_SUFFIXES;

    // A heterogeneous corpus exercising every tier and the contains-miss domain-core case.
    private static List<Artifact> corpus() {
        return List.of(
                artifact("java.class:com.example.Organization", "java.class", "org",
                        "Organization", "com.example.Organization", "domain model",
                        PROD + "Organization.java"),
                artifact("java.class:com.example.IbatisOrganizationDao", "java.class", "org",
                        "IbatisOrganizationDao", "com.example.IbatisOrganizationDao",
                        "persists organizations", PROD + "IbatisOrganizationDao.java"),
                artifact("java.class:com.example.OrganizationalChart", "java.class", "org",
                        "OrganizationalChart", "com.example.OrganizationalChart", "rendering",
                        PROD + "OrganizationalChart.java"),
                artifact("java.class:com.example.OrderService", "java.class", "orders",
                        "OrderService", "com.example.OrderService", "orders service",
                        PROD + "OrderService.java"),
                artifact("java.class:com.example.ReorderService", "java.class", "orders",
                        "ReorderService", "com.example.ReorderService", "reorders items",
                        PROD + "ReorderService.java"),
                artifact("spring.bean:orderService", "spring.bean", "orders",
                        "orderService", "com.example.spring.OrderServiceBean", "bean text",
                        "src/main/resources/spring/orders.xml:L1-L4"),
                artifact("java.class:com.example.Unrelated", "java.class", "misc",
                        "Unrelated", "com.example.Unrelated", "shipping address",
                        PROD + "Unrelated.java"));
    }

    private static LuceneArtifactSearch indexed(List<Artifact> artifacts) {
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.index(artifacts, "generation-090");
        return search;
    }

    // ---- equivalence across query shapes -------------------------------------------------

    @Test
    void exactNameQueryMatchesOracle() {
        assertProbeEquivalence(corpus(), "organization", null, null);
    }

    @Test
    void exactQualifiedNameQueryMatchesOracle() {
        assertProbeEquivalence(corpus(), "com.example.organization", null, null);
    }

    @Test
    void containsSubstringQueryMatchesOracle() {
        assertProbeEquivalence(corpus(), "order", null, null);
    }

    @Test
    void affixDomainCoreContainsMissQueryMatchesOracle() {
        // "organizationservice" is NOT a substring of "ibatisorganizationdao" — the artifact is
        // surfaced ONLY by the domain-core branch (proves the *token* wildcard superset reaches it).
        assertProbeEquivalence(corpus(), "OrganizationService", null, null);
    }

    @Test
    void camelCaseQueryMatchesOracle() {
        assertProbeEquivalence(corpus(), "ReorderService", null, null);
    }

    @Test
    void caseFoldingQueryMatchesOracle() {
        assertProbeEquivalence(corpus(), "ORGANIZATION", null, null);
    }

    @Test
    void noMatchQueryMatchesOracleEmpty() {
        List<RankedResult> production = indexed(corpus())
                .search("zzznosuchtokenzzz", null, null, DEFAULT_CONTROLS);
        assertThat(production).isEmpty();
        assertProbeEquivalence(corpus(), "zzznosuchtokenzzz", null, null);
    }

    @Test
    void unicodeQueryMatchesOracle() {
        List<Artifact> withUnicode = new ArrayList<>(corpus());
        withUnicode.add(artifact("java.class:com.example.Café", "java.class", "misc",
                "Café", "com.example.Café", "unicode name", PROD + "Cafe.java"));
        assertProbeEquivalence(withUnicode, "café", null, null);
        assertProbeEquivalence(withUnicode, "CAFÉ", null, null);
    }

    // ---- filter parity --------------------------------------------------------------------

    @Test
    void kindFilterMatchesOracle() {
        assertProbeEquivalence(corpus(), "order", "java.class", null);
    }

    @Test
    void moduleFilterMatchesOracle() {
        assertProbeEquivalence(corpus(), "order", null, "orders");
    }

    @Test
    void kindAndModuleFilterMatchesOracle() {
        assertProbeEquivalence(corpus(), "organization", "java.class", "org");
    }

    @Test
    void testScopeFilterMatchesOracle() {
        List<Artifact> withTest = new ArrayList<>(corpus());
        withTest.add(artifact("java.class:com.example.OrderServiceTest", "java.class", "orders",
                "OrderServiceTest", "com.example.OrderServiceTest", "test text",
                "module/src/test/java/com/example/OrderServiceTest.java"));
        RetrievalControls prodScope = DEFAULT_CONTROLS.withQueryFilters(
                new io.effective.retrieval.core.api.model.QueryFilters(Set.of(), Set.of(), Set.of(),
                        Set.of(), io.effective.retrieval.core.api.model.TestScope.PROD, Set.of()));
        assertProbeEquivalence(withTest, "orderservicetest", null, null, prodScope,
                io.effective.retrieval.core.api.model.TestScope.PROD);
    }

    // ---- determinism (candidate-query Lucene score must NOT leak into output) -------------

    @Test
    void insertionOrderDoesNotChangeRankedOutput() {
        List<Artifact> forward = corpus();
        List<Artifact> reversed = new ArrayList<>(forward);
        java.util.Collections.reverse(reversed);

        List<String> a = signature(indexed(forward).search("order", null, null, DEFAULT_CONTROLS));
        List<String> b = signature(indexed(reversed).search("order", null, null, DEFAULT_CONTROLS));

        assertThat(b).containsExactlyElementsOf(a);
    }

    // ---- wildcard metacharacter literalness ----------------------------------------------

    @Test
    void wildcardMetacharacterQueryIsLiteralAndDoesNotThrow() {
        List<Artifact> withStar = new ArrayList<>(corpus());
        // An artifact whose name literally contains a '*' — pathological but must be matched
        // literally by the escaped wildcard, never treated as a Lucene wildcard.
        withStar.add(artifact("java.class:com.example.Wild", "java.class", "misc",
                "a*b", "com.example.a*b", "star name", PROD + "Wild.java"));
        LuceneArtifactSearch search = indexed(withStar);

        List<RankedResult> star = search.search("a*b", null, null, DEFAULT_CONTROLS);
        // "a*b" must match the literal "a*b" artifact (exact name 1.0), NOT every "a...b" doc.
        assertThat(star).extracting(RankedResult::artifactId)
                .containsExactly("java.class:com.example.Wild");
        assertThat(star.getFirst().score()).isCloseTo(1.0, within(1e-9));

        // '?' and '\\' must not throw and must not match unrelated docs.
        assertThat(search.search("a?b", null, null, DEFAULT_CONTROLS)).isEmpty();
        assertThat(search.search("c\\d", null, null, DEFAULT_CONTROLS)).isEmpty();
    }

    // ---- superset lemma: every constituent / domain-core token is a substring of nameNormalized

    @Test
    void everyConstituentTokenIsSubstringOfNormalizedName() {
        List<String> names = List.of("Apg42Result", "XMLParser", "container_search",
                "payment-handler", "IbatisOrganizationDao", "OrganizationalChart", "Café");
        for (String name : names) {
            String normalized = LuceneIndexSchema.normalize(name);
            for (String token : CamelCaseTokenExpander.constituents(name)) {
                assertThat(normalized)
                        .as("constituent '%s' of '%s' must be a substring of '%s'", token, name, normalized)
                        .contains(token);
            }
            for (String token : AffixStripper.domainCore(name, PREFIXES, SUFFIXES)) {
                assertThat(normalized)
                        .as("domain-core token '%s' of '%s' must be a substring of '%s'", token, name, normalized)
                        .contains(token);
            }
        }
    }

    // ---- no full-scan: candidate count is bounded by matching docs, independent of N -----

    @Test
    void probeCandidateSetIsBoundedByMatchingDocsNotTotalIndexSize() throws Exception {
        // Index 1 matching + many unrelated docs; the indexed candidate query must hit only the
        // matching doc (plus any incidental substring matches), independent of corpus size.
        List<Artifact> small = new ArrayList<>();
        small.add(artifact("java.class:com.example.Organization", "java.class", "org",
                "Organization", "com.example.Organization", "domain", PROD + "Organization.java"));
        for (int i = 0; i < 50; i++) {
            small.add(artifact("java.class:com.example.Noise" + i, "java.class", "misc",
                    "Noise" + i, "com.example.Noise" + i, "noise " + i, PROD + "Noise" + i + ".java"));
        }
        List<Artifact> large = new ArrayList<>(small);
        for (int i = 50; i < 200; i++) {
            large.add(artifact("java.class:com.example.Noise" + i, "java.class", "misc",
                    "Noise" + i, "com.example.Noise" + i, "noise " + i, PROD + "Noise" + i + ".java"));
        }

        int smallHits = candidateHitCount(small, "organization");
        int largeHits = candidateHitCount(large, "organization");

        // "organization" matches only the Organization doc; adding 150 more unrelated docs must NOT
        // grow the candidate hit set (proves O(matching), not O(all)).
        assertThat(smallHits).isEqualTo(1);
        assertThat(largeHits).isEqualTo(1);

        // And the production result is exactly the one expected match in both corpora.
        assertThat(indexed(small).search("organization", null, null, DEFAULT_CONTROLS))
                .extracting(RankedResult::artifactId)
                .containsExactly("java.class:com.example.Organization");
        assertThat(indexed(large).search("organization", null, null, DEFAULT_CONTROLS))
                .extracting(RankedResult::artifactId)
                .containsExactly("java.class:com.example.Organization");
    }

    // ======================= helpers: production vs oracle ================================

    private void assertProbeEquivalence(List<Artifact> artifacts, String query,
            String kindFilter, String moduleFilter) {
        assertProbeEquivalence(artifacts, query, kindFilter, moduleFilter, DEFAULT_CONTROLS,
                io.effective.retrieval.core.api.model.TestScope.ANY);
    }

    private void assertProbeEquivalence(List<Artifact> artifacts, String query,
            String kindFilter, String moduleFilter, RetrievalControls controls,
            io.effective.retrieval.core.api.model.TestScope testScope) {
        List<RankedResult> full = indexed(artifacts).search(query, kindFilter, moduleFilter, controls);
        // The probe (EXACT-id + probeMatches) tiers sort strictly BEFORE the unchanged BM25 phase
        // (candidateOrder phaseOrder EXACT=0 < PROBE=1 < BM25=2) and a doc matched by both collapses
        // to its earliest phase via rank() dedup. So the EXACT+PROBE prefix of the full output is
        // exactly the deterministic-probe contribution this feature governs; we prove THAT prefix is
        // byte-identical to the full-scan oracle. (BM25 rows are appended by an unchanged phase and
        // are covered by their own tests.) The single-token oracle models the probeMatches rows; any
        // exact-id row would also be PROBE-prefix and is absent for these single-token name queries.
        List<RankedResult> production = full.stream()
                .filter(r -> r.matchPhase() == MatchPhase.PROBE)
                .toList();
        List<ExpectedRow> oracle = fullScanOracle(artifacts, query, kindFilter, moduleFilter, testScope);

        assertThat(production).as("probe-row count for query '%s' (full=%s)", query, full).hasSameSizeAs(oracle);
        for (int i = 0; i < oracle.size(); i++) {
            RankedResult actual = production.get(i);
            ExpectedRow expected = oracle.get(i);
            assertThat(actual.artifactId()).as("id @probe-rank %d for '%s'", i + 1, query).isEqualTo(expected.id);
            // The probe rows occupy the leading ranks of the full result (PROBE sorts before BM25),
            // so their 1-based ranks are contiguous from 1.
            assertThat(actual.rank()).as("rank @%d for '%s'", i + 1, query).isEqualTo(i + 1);
            assertThat(actual.score()).as("score of %s for '%s'", expected.id, query)
                    .isCloseTo(expected.score, within(1e-9));
            assertThat(actual.matchPhase()).as("phase of %s for '%s'", expected.id, query)
                    .isEqualTo(MatchPhase.PROBE);
            assertThat(actual.matchedFields()).as("matchedFields of %s for '%s'", expected.id, query)
                    .containsExactlyElementsOf(expected.matchedFields);
            assertThat(actual.explanation()).as("explanation of %s for '%s'", expected.id, query)
                    .isEqualTo(expected.explanation);
            assertThat(actual.matchedTokens()).as("matchedTokens of %s for '%s'", expected.id, query)
                    .containsExactlyElementsOf(expected.matchedTokens);
        }
    }

    /**
     * Re-implements the OLD {@code probeMatches} full-scan predicate over the artifact list,
     * mirroring {@code searchCandidates}'s exact-id shortcut + dedup-keep-best + rank order, so the
     * production indexed path can be proven equivalent. Single-token queries only.
     */
    private List<ExpectedRow> fullScanOracle(List<Artifact> artifacts, String query,
            String kindFilter, String moduleFilter, io.effective.retrieval.core.api.model.TestScope testScope) {
        String nq = LuceneIndexSchema.normalize(query);
        List<String> queryDomainCore = AffixStripper.domainCore(query, PREFIXES, SUFFIXES);
        // mergeKindFilter: positional kind unions into the kind set (here testScope passed separately)
        List<ExpectedRow> rows = new ArrayList<>();
        for (Artifact a : artifacts) {
            if (kindFilter != null && !kindFilter.isBlank() && !kindFilter.equals(a.kind())) {
                continue;
            }
            if (moduleFilter != null && !moduleFilter.isBlank() && !moduleFilter.equals(a.module())) {
                continue;
            }
            boolean isTest = ArtifactSearchDocument.isTestScope(a.sourceLocation() == null ? "" : a.sourceLocation());
            if (testScope == io.effective.retrieval.core.api.model.TestScope.PROD && isTest) {
                continue;
            }
            if (testScope == io.effective.retrieval.core.api.model.TestScope.TEST && !isTest) {
                continue;
            }
            String name = a.name();
            String n = LuceneIndexSchema.normalize(name);
            String qn = LuceneIndexSchema.normalize(a.qualifiedName() == null ? "" : a.qualifiedName());
            double derank = isTest ? SearchSettings.DEFAULT_FACTOR : 1.0;

            boolean exactName = n.equals(nq);
            boolean exactQn = qn.equals(nq);
            if (exactName || exactQn) {
                rows.add(new ExpectedRow(a.id(), n, clamp(1.0 * derank),
                        matchedFields(exactName, exactQn),
                        "Deterministic identifier probe matched", List.of(nq)));
            } else if (isDomainCoreMatch(queryDomainCore, name)) {
                rows.add(new ExpectedRow(a.id(), n, clamp(0.95 * derank),
                        List.of("name"), "Affix-stripped domain-core probe match",
                        List.copyOf(queryDomainCore)));
            } else if (!nq.isBlank() && (n.contains(nq) || qn.contains(nq))) {
                rows.add(new ExpectedRow(a.id(), n, clamp(0.85 * derank),
                        matchedFields(n.contains(nq), qn.contains(nq)),
                        "Partial deterministic identifier probe matched", List.of(nq)));
            }
        }
        // dedup by id keeping the candidateOrder()-best, then final sort + 1-based rank.
        Map<String, ExpectedRow> best = new LinkedHashMap<>();
        rows.stream().sorted(rowOrder()).forEach(r -> best.putIfAbsent(r.id, r));
        List<ExpectedRow> out = new ArrayList<>(best.values());
        out.sort(rowOrder());
        return out;
    }

    private boolean isDomainCoreMatch(List<String> queryDomainCore, String artifactName) {
        if (queryDomainCore.isEmpty()) {
            return false;
        }
        List<String> constituents = CamelCaseTokenExpander.constituents(artifactName);
        List<String> core = AffixStripper.domainCore(artifactName, PREFIXES, SUFFIXES);
        if (core.equals(constituents)) {
            return false;
        }
        return core.containsAll(queryDomainCore);
    }

    private static List<String> matchedFields(boolean name, boolean qualifiedName) {
        List<String> fields = new ArrayList<>();
        if (name) {
            fields.add("name");
        }
        if (qualifiedName) {
            fields.add("qualifiedName");
        }
        return fields;
    }

    private static double clamp(double v) {
        return Math.max(0.0, Math.min(1.0, v));
    }

    private static Comparator<ExpectedRow> rowOrder() {
        // Mirrors candidateOrder(): phase (all PROBE here) → score desc → fieldOrder → id.
        return Comparator
                .comparingDouble((ExpectedRow r) -> r.score).reversed()
                .thenComparingInt(r -> fieldOrder(r.matchedFields))
                .thenComparing(r -> r.id);
    }

    private static int fieldOrder(List<String> fields) {
        if (fields.contains("id")) {
            return 0;
        }
        if (fields.contains("name")) {
            return 1;
        }
        if (fields.contains("qualifiedName")) {
            return 2;
        }
        return 3;
    }

    private static List<String> signature(List<RankedResult> results) {
        List<String> out = new ArrayList<>();
        for (RankedResult r : results) {
            out.add(r.artifactId() + "#" + r.rank() + "#" + String.format(Locale.ROOT, "%.6f", r.score()));
        }
        return out;
    }

    /** Counts how many documents the production-equivalent candidate query hits (proves O(matching)). */
    private int candidateHitCount(List<Artifact> artifacts, String query) throws Exception {
        org.apache.lucene.store.Directory directory = new org.apache.lucene.store.ByteBuffersDirectory();
        try (org.apache.lucene.index.IndexWriter writer = new org.apache.lucene.index.IndexWriter(directory,
                new org.apache.lucene.index.IndexWriterConfig(new org.apache.lucene.analysis.standard.StandardAnalyzer()))) {
            for (Artifact a : artifacts) {
                writer.addDocument(ArtifactSearchDocument.fromArtifact(a, "generation-090"));
            }
            writer.commit();
        }
        String nq = LuceneIndexSchema.normalize(query);
        List<String> queryDomainCore = AffixStripper.domainCore(query, PREFIXES, SUFFIXES);
        try (org.apache.lucene.index.DirectoryReader reader =
                org.apache.lucene.index.DirectoryReader.open(directory)) {
            org.apache.lucene.search.IndexSearcher searcher =
                    new org.apache.lucene.search.IndexSearcher(reader);
            org.apache.lucene.search.BooleanQuery.Builder b = new org.apache.lucene.search.BooleanQuery.Builder();
            b.add(new org.apache.lucene.search.TermQuery(new org.apache.lucene.index.Term(
                    LuceneIndexSchema.NAME_NORMALIZED, nq)), org.apache.lucene.search.BooleanClause.Occur.SHOULD);
            b.add(new org.apache.lucene.search.TermQuery(new org.apache.lucene.index.Term(
                    LuceneIndexSchema.QUALIFIED_NAME_NORMALIZED, nq)), org.apache.lucene.search.BooleanClause.Occur.SHOULD);
            b.add(new org.apache.lucene.search.WildcardQuery(new org.apache.lucene.index.Term(
                    LuceneIndexSchema.NAME_NORMALIZED, "*" + escape(nq) + "*")),
                    org.apache.lucene.search.BooleanClause.Occur.SHOULD);
            b.add(new org.apache.lucene.search.WildcardQuery(new org.apache.lucene.index.Term(
                    LuceneIndexSchema.QUALIFIED_NAME_NORMALIZED, "*" + escape(nq) + "*")),
                    org.apache.lucene.search.BooleanClause.Occur.SHOULD);
            for (String t : queryDomainCore) {
                b.add(new org.apache.lucene.search.WildcardQuery(new org.apache.lucene.index.Term(
                        LuceneIndexSchema.NAME_NORMALIZED, "*" + escape(t) + "*")),
                        org.apache.lucene.search.BooleanClause.Occur.SHOULD);
            }
            org.apache.lucene.search.TopDocs docs =
                    searcher.search(b.build(), Math.max(1, reader.numDocs()));
            return docs.scoreDocs.length;
        }
    }

    private static String escape(String token) {
        StringBuilder sb = new StringBuilder(token.length());
        for (int i = 0; i < token.length(); i++) {
            char c = token.charAt(i);
            if (c == '*' || c == '?' || c == '\\') {
                sb.append('\\');
            }
            sb.append(c);
        }
        return sb.toString();
    }

    private static final class ExpectedRow {
        final String id;
        final String name;
        final double score;
        final List<String> matchedFields;
        final String explanation;
        final List<String> matchedTokens;

        ExpectedRow(String id, String name, double score, List<String> matchedFields,
                String explanation, List<String> matchedTokens) {
            this.id = id;
            this.name = name;
            this.score = score;
            this.matchedFields = matchedFields;
            this.explanation = explanation;
            this.matchedTokens = matchedTokens;
        }
    }
}
