package io.effective.retrieval.index.lucene;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.MatchPhase;
import io.effective.retrieval.core.api.model.RankedResult;
import java.util.List;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;

/**
 * Feature 196 (T005, FR-009 surface (i)) — OWNS the L5 lever.
 *
 * <p>The frozen {@link MultiTokenParityOracle} (pre-change algorithm, fresh reader per query) and
 * the PRODUCTION {@code searchCandidates} path run over the SAME fixture index for every parity
 * corpus arg (8 real benchmark args + every generated edge class), asserting FULL
 * {@link RankedResult} list equality — ids, order, {@code MatchPhase}, exact scores,
 * matchedFields, explanation strings, matchedTokens, kind/module/moduleSource/location,
 * contentMatch (record equality covers every component exactly).
 *
 * <p>This test was GREEN against the UNCHANGED production path BEFORE any optimization landed
 * (plan R1 — transcription validation), and must stay green after L5.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class MultiTokenParityOracleTest {

    private LuceneArtifactSearch production;
    private MultiTokenParityOracle oracle;

    @BeforeAll
    void setUp() {
        production = ParityCorpus.indexedFixture();
        oracle = new MultiTokenParityOracle();
    }

    private List<RankedResult> productionResults(ParityCorpus.SearchArgs args) {
        return production.searchCandidates(args.query(), args.kindFilter(), null, args.controls());
    }

    private List<RankedResult> oracleResults(ParityCorpus.SearchArgs args) {
        return oracle.searchCandidates(production.currentDirectory(), args.query(), args.kindFilter(),
                null, args.controls());
    }

    @Test
    void realBenchmarkArgsAreFullyEqualToTheOracle() {
        for (ParityCorpus.SearchArgs args : ParityCorpus.realBenchmarkArgs()) {
            assertThat(productionResults(args))
                    .as("full RankedResult parity for %s (%s)", args.label(), args.query())
                    .containsExactlyElementsOf(oracleResults(args));
        }
    }

    @Test
    void generatedEdgeArgsAreFullyEqualToTheOracle() {
        for (ParityCorpus.SearchArgs args : ParityCorpus.generatedEdgeArgs()) {
            assertThat(productionResults(args))
                    .as("full RankedResult parity for %s (%s)", args.label(), args.query())
                    .containsExactlyElementsOf(oracleResults(args));
        }
    }

    @Test
    void bm25FallThroughBoundaryProducesIdenticalBm25Rows() {
        ParityCorpus.SearchArgs args = ParityCorpus.generatedEdgeArgs().stream()
                .filter(a -> a.label().equals("edge-bm25-fallthrough"))
                .findFirst().orElseThrow();
        List<RankedResult> productionRows = productionResults(args);
        // The boundary itself: the empty multiToken result falls through to BM25 rows.
        assertThat(productionRows).isNotEmpty();
        assertThat(productionRows).allMatch(r -> r.matchPhase() == MatchPhase.BM25);
        assertThat(productionRows).containsExactlyElementsOf(oracleResults(args));
    }

    @Test
    void seenIdsFirstWinsParityNoDuplicateArtifactAcrossPasses() {
        // The 013 savePatient member is admitted by the wildcard pass AND is join-tier-eligible
        // (type EXACT / member EXACT) — first-wins must serve it exactly once, identically.
        ParityCorpus.SearchArgs args = ParityCorpus.realBenchmarkArgs().get(0);
        List<RankedResult> productionRows = productionResults(args);
        long occurrences = productionRows.stream()
                .filter(r -> r.artifactId()
                        .equals("java.method:org.openmrs.api.impl.PatientServiceImpl#savePatient(Patient)"))
                .count();
        assertThat(occurrences).isEqualTo(1);
        assertThat(productionRows).containsExactlyElementsOf(oracleResults(args));
    }

    @Test
    void joinAcceptAndRejectTierParity() {
        // 079: join-only EXACT/EXACT accept + PREFIX-member accept present; SUBSTRING_FALLBACK
        // tier-reject absent — identically in both implementations.
        ParityCorpus.SearchArgs args = ParityCorpus.realBenchmarkArgs().stream()
                .filter(a -> a.label().equals("openmrs-079")).findFirst().orElseThrow();
        List<RankedResult> productionRows = productionResults(args);
        List<String> ids = productionRows.stream().map(RankedResult::artifactId).toList();
        assertThat(ids).contains(
                "test.junit.method:org.openmrs.api.OrderServiceTest#discontinue()",
                "test.junit.method:org.openmrs.api.OrderServiceTest#discontinueOrder()");
        assertThat(ids).doesNotContain("test.junit.method:com.orderservicetest.util.HelperTest#format()");
        assertThat(productionRows).containsExactlyElementsOf(oracleResults(args));
    }

    @Test
    void exactNameBucketStaysAtScoreOneAndIsExcludedFromThePartialBucket() {
        // Plan-critique I-1 pin: the leading-token exact-name doc sits in the exact bucket at 1.0
        // (rank 1, full token list) and never re-appears via the wildcard union.
        ParityCorpus.SearchArgs args = ParityCorpus.generatedEdgeArgs().stream()
                .filter(a -> a.label().equals("edge-exact-name")).findFirst().orElseThrow();
        List<RankedResult> productionRows = productionResults(args);
        RankedResult exactRow = productionRows.stream()
                .filter(r -> r.artifactId().equals("java.class:com.example.OrderService"))
                .findFirst().orElseThrow();
        assertThat(exactRow.score()).isEqualTo(1.0);
        assertThat(exactRow.matchPhase()).isEqualTo(MatchPhase.PROBE);
        assertThat(exactRow.explanation()).isEqualTo("Multi-token structural probe exact-name match");
        assertThat(productionRows.stream()
                .filter(r -> r.artifactId().equals("java.class:com.example.OrderService")).count())
                .isEqualTo(1);
        assertThat(productionRows).containsExactlyElementsOf(oracleResults(args));
    }

    @Test
    void splitAttributionParityEarliestProbeTermWins() {
        // "ContainerSearch deploy": SearchContainer's name contains BOTH split terms; the
        // sequential pre-change loop attributes the EARLIEST probeTerm in leadingProbeTerms order
        // ("container" before "search"), reflected in matchedTokens.
        ParityCorpus.SearchArgs args = ParityCorpus.generatedEdgeArgs().stream()
                .filter(a -> a.label().equals("edge-camelcase-split")).findFirst().orElseThrow();
        List<RankedResult> productionRows = productionResults(args);
        RankedResult row = productionRows.stream()
                .filter(r -> r.artifactId().equals("java.class:com.example.SearchContainer"))
                .findFirst().orElseThrow();
        assertThat(row.matchedTokens()).containsExactly("containersearch", "deploy", "container");
        assertThat(productionRows).containsExactlyElementsOf(oracleResults(args));
    }

    @Test
    void wildcardMetacharactersMatchLiterally() {
        // escapeWildcard parity pin: *, ?, \ in query tokens match literally (no wildcard
        // semantics), in both implementations.
        for (String label : List.of("edge-metachar-star", "edge-metachar-question",
                "edge-metachar-backslash")) {
            ParityCorpus.SearchArgs args = ParityCorpus.generatedEdgeArgs().stream()
                    .filter(a -> a.label().equals(label)).findFirst().orElseThrow();
            List<RankedResult> productionRows = productionResults(args);
            assertThat(productionRows)
                    .as("metachar arg %s serves the literal-name artifact via PROBE", label)
                    .anyMatch(r -> r.matchPhase() == MatchPhase.PROBE);
            assertThat(productionRows).containsExactlyElementsOf(oracleResults(args));
        }
    }

    @Test
    void emptySearchableTextArtifactsAreRejectedIdentically() {
        ParityCorpus.SearchArgs args = ParityCorpus.generatedEdgeArgs().stream()
                .filter(a -> a.label().equals("edge-exact-name")).findFirst().orElseThrow();
        List<RankedResult> productionRows = productionResults(args);
        assertThat(productionRows)
                .noneMatch(r -> r.artifactId().equals("java.class:com.example.OrderServiceGraph"));
        assertThat(productionRows).containsExactlyElementsOf(oracleResults(args));
    }

    @Test
    void emptyAndMissingIndexParity() {
        // Feature 351 (FR-025): pin `legacy` EXPLICITLY rather than inheriting the default. This
        // suite's invariant is "scores/rows do not drift", and a deliberate default flip to
        // identifier-aware would drift them for a reason that is not a regression. Inheriting the
        // default would turn that into a red build about the wrong thing; pinning keeps this
        // oracle measuring what it was written to measure.
        LuceneArtifactSearch empty = new LuceneArtifactSearch();
        empty.configure(TokenizationFixtures.profileWith(TokenizationMode.LEGACY), d -> { });
        MultiTokenParityOracle freshOracle = new MultiTokenParityOracle();
        ParityCorpus.SearchArgs args = ParityCorpus.realBenchmarkArgs().get(0);
        assertThat(empty.searchCandidates(args.query(), args.kindFilter(), null, args.controls()))
                .isEmpty();
        assertThat(freshOracle.searchCandidates(empty.currentDirectory(), args.query(),
                args.kindFilter(), null, args.controls())).isEmpty();
    }

    @Test
    void blankAndNullQueriesAreEmptyInBoth() {
        for (String query : new String[] {null, "", "   "}) {
            assertThat(production.searchCandidates(query, null, null,
                    ParityCorpus.realBenchmarkArgs().get(0).controls())).isEmpty();
            assertThat(oracle.searchCandidates(production.currentDirectory(), query, null, null,
                    ParityCorpus.realBenchmarkArgs().get(0).controls())).isEmpty();
        }
    }

    @Test
    void repeatedRunsAreDeterministicallyIdentical() {
        // Determinism pin (T018 seed): three repeated runs of every corpus arg produce identical
        // ranked lists (no iteration-order or cache-warmth dependence).
        for (ParityCorpus.SearchArgs args : ParityCorpus.allArgs()) {
            List<RankedResult> first = productionResults(args);
            assertThat(productionResults(args)).containsExactlyElementsOf(first);
            assertThat(productionResults(args)).containsExactlyElementsOf(first);
        }
    }

    @Test
    void memberKindSetMatchesSearchSideConstant() {
        assertThat(MultiTokenParityOracle.memberKindsForParity())
                .containsExactlyInAnyOrderElementsOf(LuceneArtifactSearch.MEMBER_KINDS);
    }
}
