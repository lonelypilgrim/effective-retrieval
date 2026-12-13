package io.effective.retrieval.index.lucene;

import static io.effective.retrieval.index.lucene.LuceneArtifactSearchFixtures.artifact;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import io.effective.retrieval.core.api.model.MatchPhase;
import io.effective.retrieval.core.api.model.QueryFilters;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.api.model.TestScope;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Feature 091a: structured FILTER controls applied through {@link LuceneArtifactSearch}. The fixture
 * index spans two kinds (java.method, java.class), two producers (java-source, freemarker), prod + test
 * source locations, and overlapping searchableText tokens (transfer, amount, test). Every survivor name
 * shares the leading token {@code Transfer} so the deterministic PROBE phase ranks them — scores are
 * pure per-doc functions there, so filtering preserves both ORDER and SCORE (Gate-1 C1). A separate
 * BM25 fixture covers the score-rescale characterization.
 */
class LuceneArtifactSearchQueryFiltersTest {

    private static final RetrievalControls CONTROLS =
            new RetrievalControls(0.0, 20, 32768, 8, 8, 200, true, Set.of(), Set.of());

    private static final String PROD_A = "module/src/main/java/com/example/TransferProd.java";
    private static final String PROD_B = "module/src/main/java/com/example/TransferAmount.java";
    private static final String TEST_C = "module/src/test/java/com/example/TransferTest.java";

    private LuceneArtifactSearch search;

    @BeforeEach
    void indexFixture() {
        search = new LuceneArtifactSearch();
        search.index(List.of(
                // method, java-source, prod, tokens: transfer amount
                artifact("java.method:com.example.TransferProd#m", "java.method", "orders", "transferMethod",
                        "com.example.TransferProd.transferMethod", "transfer amount payment", PROD_A, "java-source"),
                // class, java-source, prod, tokens: transfer (no amount)
                artifact("java.class:com.example.TransferProd", "java.class", "orders", "transferProd",
                        "com.example.TransferProd", "transfer payment", PROD_A, "java-source"),
                // class, freemarker, prod, tokens: transfer amount
                artifact("java.class:com.example.TransferAmount", "java.class", "orders", "transferAmount",
                        "com.example.TransferAmount", "transfer amount template", PROD_B, "freemarker"),
                // class, java-source, TEST, tokens: transfer test
                artifact("java.class:com.example.TransferTest", "java.class", "orders", "transferTest",
                        "com.example.TransferTest", "transfer verify test", TEST_C, "java-source")),
                "generation-091a");
    }

    private List<String> ids(QueryFilters filters) {
        return search.searchCandidates("transfer", null, null, CONTROLS.withQueryFilters(filters)).stream()
                .map(RankedResult::artifactId).toList();
    }

    private List<String> ids(String positionalKind, QueryFilters filters) {
        return search.searchCandidates("transfer", positionalKind, null, CONTROLS.withQueryFilters(filters)).stream()
                .map(RankedResult::artifactId).toList();
    }

    private List<String> unfilteredIds() {
        return ids(QueryFilters.empty());
    }

    // ---------- kindFilter (T010-T015) ----------

    @Test
    void kindFilterPositiveKeepsOnlyMatchingKind() {
        List<String> result = ids(new QueryFilters(Set.of("java.method"), Set.of(), Set.of(), Set.of(), TestScope.ANY, Set.of()));
        assertThat(result).containsExactly("java.method:com.example.TransferProd#m");
    }

    @Test
    void kindFilterNegativeExcludesOtherKinds() {
        List<String> result = ids(new QueryFilters(Set.of("java.method"), Set.of(), Set.of(), Set.of(), TestScope.ANY, Set.of()));
        assertThat(result).doesNotContain(
                "java.class:com.example.TransferProd",
                "java.class:com.example.TransferAmount",
                "java.class:com.example.TransferTest");
    }

    @Test
    void kindFilterMultiValueOrEqualsUnionOfBothKinds() {
        List<String> result = ids(new QueryFilters(Set.of("java.method", "java.class"),
                Set.of(), Set.of(), Set.of(), TestScope.ANY, Set.of()));
        assertThat(result).containsExactlyInAnyOrderElementsOf(unfilteredIds());
        assertThat(result).hasSize(4);
    }

    @Test
    void kindFilterSingleElementSetEqualsLegacyPositionalKindFilter() {
        List<String> viaSet = ids(new QueryFilters(Set.of("java.class"), Set.of(), Set.of(), Set.of(), TestScope.ANY, Set.of()));
        List<String> viaPositional = ids("java.class", QueryFilters.empty());
        assertThat(viaSet).containsExactlyElementsOf(viaPositional);
        // PROBE-phase ties (all 0.85 contains-matches) break by artifactId ascending.
        assertThat(viaSet).containsExactly(
                "java.class:com.example.TransferAmount",
                "java.class:com.example.TransferProd",
                "java.class:com.example.TransferTest");
    }

    @Test
    void positionalKindFilterUnionsWithStructuredKindSet() {
        // positional java.method + structured java.class ⇒ both kinds survive (union, I2 merge).
        List<String> result = ids("java.method",
                new QueryFilters(Set.of("java.class"), Set.of(), Set.of(), Set.of(), TestScope.ANY, Set.of()));
        assertThat(result).containsExactlyInAnyOrderElementsOf(unfilteredIds());
    }

    @Test
    void kindFilterPreservesRelativeOrderAndScoreOfSurvivors() {
        List<RankedResult> unfiltered = search.searchCandidates("transfer", null, null, CONTROLS);
        List<RankedResult> filtered = search.searchCandidates("transfer", null, null,
                CONTROLS.withQueryFilters(new QueryFilters(Set.of("java.class"), Set.of(), Set.of(), Set.of(),
                        TestScope.ANY, Set.of())));
        List<String> survivingIds = filtered.stream().map(RankedResult::artifactId).toList();
        List<String> expectedOrder = unfiltered.stream().map(RankedResult::artifactId)
                .filter(survivingIds::contains).toList();
        assertThat(survivingIds).containsExactlyElementsOf(expectedOrder);
        // PROBE-phase scores are pure per-doc functions ⇒ byte-identical under filtering.
        for (RankedResult r : filtered) {
            RankedResult original = unfiltered.stream().filter(u -> u.artifactId().equals(r.artifactId()))
                    .findFirst().orElseThrow();
            assertThat(r.matchPhase()).isEqualTo(MatchPhase.PROBE);
            assertThat(r.score()).isCloseTo(original.score(), within(1e-9));
        }
    }

    // ---------- producerFilter (T020-T023) ----------

    @Test
    void producerFilterPositiveKeepsOnlyMatchingProducer() {
        List<String> result = ids(new QueryFilters(Set.of(), Set.of("freemarker"), Set.of(), Set.of(), TestScope.ANY, Set.of()));
        assertThat(result).containsExactly("java.class:com.example.TransferAmount");
    }

    @Test
    void producerFilterNegativeExcludesOtherProducers() {
        List<String> result = ids(new QueryFilters(Set.of(), Set.of("freemarker"), Set.of(), Set.of(), TestScope.ANY, Set.of()));
        assertThat(result).doesNotContain(
                "java.method:com.example.TransferProd#m",
                "java.class:com.example.TransferProd",
                "java.class:com.example.TransferTest");
    }

    @Test
    void producerFilterMultiValueOrKeepsEither() {
        List<String> result = ids(new QueryFilters(Set.of(), Set.of("freemarker", "java-source"),
                Set.of(), Set.of(), TestScope.ANY, Set.of()));
        assertThat(result).containsExactlyInAnyOrderElementsOf(unfilteredIds());
    }

    @Test
    void producerFilterPreservesRelativeOrder() {
        List<RankedResult> unfiltered = search.searchCandidates("transfer", null, null, CONTROLS);
        List<RankedResult> filtered = search.searchCandidates("transfer", null, null,
                CONTROLS.withQueryFilters(new QueryFilters(Set.of(), Set.of("java-source"), Set.of(), Set.of(),
                        TestScope.ANY, Set.of())));
        List<String> survivingIds = filtered.stream().map(RankedResult::artifactId).toList();
        List<String> expectedOrder = unfiltered.stream().map(RankedResult::artifactId)
                .filter(survivingIds::contains).toList();
        assertThat(survivingIds).containsExactlyElementsOf(expectedOrder);
    }

    // ---------- requiredTokens / prohibitedTokens (T030-T036) ----------

    @Test
    void requiredTokensSingleKeepsOnlyArtifactsContainingToken() {
        List<String> result = ids(new QueryFilters(Set.of(), Set.of(), Set.of("amount"), Set.of(), TestScope.ANY, Set.of()));
        assertThat(result).containsExactlyInAnyOrder(
                "java.method:com.example.TransferProd#m",
                "java.class:com.example.TransferAmount");
    }

    @Test
    void requiredTokensAndRequiresEveryToken() {
        List<String> result = ids(new QueryFilters(Set.of(), Set.of(), Set.of("transfer", "amount"), Set.of(),
                TestScope.ANY, Set.of()));
        assertThat(result).containsExactlyInAnyOrder(
                "java.method:com.example.TransferProd#m",
                "java.class:com.example.TransferAmount");
    }

    @Test
    void requiredTokensAreCaseNormalizedToMatchIndex() {
        List<String> upper = ids(new QueryFilters(Set.of(), Set.of(), Set.of("AMOUNT"), Set.of(), TestScope.ANY, Set.of()));
        List<String> lower = ids(new QueryFilters(Set.of(), Set.of(), Set.of("amount"), Set.of(), TestScope.ANY, Set.of()));
        assertThat(upper).containsExactlyElementsOf(lower);
        assertThat(upper).hasSize(2);
    }

    @Test
    void prohibitedTokensExcludeAnyArtifactContainingToken() {
        List<String> result = ids(new QueryFilters(Set.of(), Set.of(), Set.of(), Set.of("test"), TestScope.ANY, Set.of()));
        assertThat(result).doesNotContain("java.class:com.example.TransferTest");
        assertThat(result).hasSize(3);
    }

    @Test
    void requiredAndProhibitedTokensIntersect() {
        List<String> result = ids(new QueryFilters(Set.of(), Set.of(), Set.of("amount"), Set.of("template"),
                TestScope.ANY, Set.of()));
        assertThat(result).containsExactly("java.method:com.example.TransferProd#m");
    }

    @Test
    void tokenFiltersPreserveRelativeOrder() {
        List<RankedResult> unfiltered = search.searchCandidates("transfer", null, null, CONTROLS);
        List<RankedResult> filtered = search.searchCandidates("transfer", null, null,
                CONTROLS.withQueryFilters(new QueryFilters(Set.of(), Set.of(), Set.of("transfer"), Set.of("test"),
                        TestScope.ANY, Set.of())));
        List<String> survivingIds = filtered.stream().map(RankedResult::artifactId).toList();
        List<String> expectedOrder = unfiltered.stream().map(RankedResult::artifactId)
                .filter(survivingIds::contains).toList();
        assertThat(survivingIds).containsExactlyElementsOf(expectedOrder);
    }

    @Test
    void analyzerDroppedTokenContributesNoClause() {
        // StandardAnalyzer emits NO term for a pure-punctuation token; the required-token filter for it
        // is therefore a no-op (documented edge case) rather than an impossible always-empty clause.
        List<String> punctuationOnly = ids(new QueryFilters(Set.of(), Set.of(), Set.of("!!!"), Set.of(),
                TestScope.ANY, Set.of()));
        assertThat(punctuationOnly).containsExactlyInAnyOrderElementsOf(unfilteredIds());
    }

    // ---------- testScope (T040-T044) ----------

    @Test
    void testScopeProdKeepsOnlyNonTestArtifacts() {
        List<String> result = ids(new QueryFilters(Set.of(), Set.of(), Set.of(), Set.of(), TestScope.PROD, Set.of()));
        assertThat(result).containsExactlyInAnyOrder(
                "java.method:com.example.TransferProd#m",
                "java.class:com.example.TransferProd",
                "java.class:com.example.TransferAmount");
        assertThat(result).doesNotContain("java.class:com.example.TransferTest");
    }

    @Test
    void testScopeTestKeepsOnlyTestArtifacts() {
        List<String> result = ids(new QueryFilters(Set.of(), Set.of(), Set.of(), Set.of(), TestScope.TEST, Set.of()));
        assertThat(result).containsExactly("java.class:com.example.TransferTest");
    }

    @Test
    void testScopeAnyKeepsBoth() {
        List<String> result = ids(new QueryFilters(Set.of(), Set.of(), Set.of(), Set.of(), TestScope.ANY, Set.of()));
        assertThat(result).containsExactlyInAnyOrderElementsOf(unfilteredIds());
        assertThat(result).hasSize(4);
    }

    @Test
    void testScopePreservesRelativeOrder() {
        List<RankedResult> unfiltered = search.searchCandidates("transfer", null, null, CONTROLS);
        List<RankedResult> filtered = search.searchCandidates("transfer", null, null,
                CONTROLS.withQueryFilters(new QueryFilters(Set.of(), Set.of(), Set.of(), Set.of(), TestScope.PROD, Set.of())));
        List<String> survivingIds = filtered.stream().map(RankedResult::artifactId).toList();
        List<String> expectedOrder = unfiltered.stream().map(RankedResult::artifactId)
                .filter(survivingIds::contains).toList();
        assertThat(survivingIds).containsExactlyElementsOf(expectedOrder);
    }

    // ---------- cross-filter, no-op, determinism (T050-T055) ----------

    @Test
    void distinctFiltersCombineWithAnd() {
        List<String> result = ids(new QueryFilters(Set.of("java.class"), Set.of("java-source"),
                Set.of("transfer"), Set.of("test"), TestScope.PROD, Set.of()));
        assertThat(result).containsExactly("java.class:com.example.TransferProd");
    }

    @Test
    void unsatisfiableFilterReturnsEmptySet() {
        List<String> result = ids(new QueryFilters(Set.of("java.method"), Set.of("freemarker"),
                Set.of(), Set.of(), TestScope.ANY, Set.of()));
        assertThat(result).isEmpty();
    }

    @Test
    void emptyFilterSetsAreNoOp() {
        List<String> result = ids(new QueryFilters(Set.of(), Set.of(), Set.of(), Set.of(), TestScope.ANY, Set.of()));
        assertThat(result).containsExactlyElementsOf(unfilteredIds());
    }

    @Test
    void whitespaceAndDuplicateValuesAreNormalizedAway() {
        List<String> normalized = ids(new QueryFilters(
                Set.of("java.method", "  java.method  ", "  "), Set.of(), Set.of(), Set.of(), TestScope.ANY, Set.of()));
        assertThat(normalized).containsExactly("java.method:com.example.TransferProd#m");
    }

    @Test
    void blankQueryWithFilterStillReturnsEmpty() {
        List<RankedResult> result = search.searchCandidates("   ", null, null,
                CONTROLS.withQueryFilters(new QueryFilters(Set.of("java.class"), Set.of(), Set.of(), Set.of(),
                        TestScope.ANY, Set.of())));
        assertThat(result).isEmpty();
    }

    @Test
    void filteredQueryIsDeterministicAcrossRuns() {
        QueryFilters filters = new QueryFilters(Set.of("java.class"), Set.of(), Set.of("transfer"), Set.of(),
                TestScope.PROD, Set.of());
        assertThat(ids(filters)).containsExactlyElementsOf(ids(filters));
    }
}
