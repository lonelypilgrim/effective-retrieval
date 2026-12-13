package io.effective.retrieval.core.runtime.service.resolve;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GenerationFreshnessState;
import io.effective.retrieval.core.api.model.structural.Cardinality;
import io.effective.retrieval.core.api.model.structural.MatchStyle;
import io.effective.retrieval.core.api.model.structural.StructuralAttribute;
import io.effective.retrieval.core.runtime.workflow.RecoveryHintBuilder;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import io.effective.retrieval.index.lucene.NearMissCandidate;
import io.effective.retrieval.index.lucene.TokenNearMissCandidate;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Feature 515 (US1, US2, FR-001, FR-005, FR-006, FR-008) — {@code tokenNearMisses} on the shared resolve
 * engine: present only on NONE + {@code resolve.no_match} with an interpretation, read from the same simple
 * name and kind rule as 317's near misses, and switched off by the search flag.
 */
class ResolveTokenNearMissServiceTest {

    private static final String TABLE = "sql.table:CUSTODY_TXN";
    private static final String SETTLEMENT = "sql.table:SETTLEMENT_TXN";
    private static final String DAO = "java.class:com.acme.storage.MybatisStorageDao";
    private static final String FIND_ALL = "java.method:com.acme.storage.MybatisStorageDao#findAll()";

    private static final RecoveryHintBuilder HINTS = new RecoveryHintBuilder();

    private LuceneArtifactSearch lucene;
    private ResolveSymbolService service;

    @BeforeEach
    void setUp() {
        lucene = new LuceneArtifactSearch();
        lucene.setStructuralAttributeProjection(Map.of("java.method", List.of(new StructuralAttribute(
                "java.method", "containingType", Cardinality.SINGLE, MatchStyle.GLOB, Confidence.EXACT))));
        lucene.index(List.of(
                artifact(TABLE, "sql.table", "CUSTODY_TXN", "CUSTODY_TXN", Map.of()),
                artifact(SETTLEMENT, "sql.table", "SETTLEMENT_TXN", "SETTLEMENT_TXN", Map.of()),
                artifact(DAO, "java.class", "MybatisStorageDao", "com.acme.storage.MybatisStorageDao", Map.of()),
                artifact(FIND_ALL, "java.method", "findAll", "com.acme.storage.MybatisStorageDao#findAll()",
                        Map.of("containingType", "com.acme.storage.MybatisStorageDao"))),
                "gen-1");
        service = new ResolveSymbolService(lucene);
    }

    // --- US1 / US2 ------------------------------------------------------------------------------------

    @Test
    void aVersionSuffixedTableNamePointsAtTheTable() {
        ResolveSymbolOutcome outcome = resolve("CUSTODY_TXN_V2");

        assertThat(outcome.variant()).isEqualTo(ResolveSymbolOutcome.Variant.NONE);
        assertThat(codes(outcome)).containsExactly(ResolveDiagnosticCodes.NO_MATCH);
        assertThat(outcome.nearMisses()).isEmpty();
        assertThat(outcome.tokenNearMisses()).containsExactly(row("CUSTODY_TXN", TABLE, "v", "2"));
        assertThat(noMatch(outcome).recommendedAction()).isEqualTo(HINTS.retryWithTokenNearMiss(false).reason());
    }

    @Test
    void aProjectPrefixedTableNamePointsAtTheTable() {
        assertThat(resolve("ACME_SETTLEMENT_TXN").tokenNearMisses())
                .containsExactly(row("SETTLEMENT_TXN", SETTLEMENT, "acme"));
    }

    @Test
    void aVersionSuffixedClassNameCarriesBothListsAndTheActionNamesBoth() {
        ResolveSymbolOutcome outcome = resolve("MybatisStorageDaoV2");

        assertThat(outcome.nearMisses()).containsExactly(new NearMissCandidate("MybatisStorageDao", 2, DAO));
        assertThat(outcome.tokenNearMisses()).containsExactly(row("MybatisStorageDao", DAO, "v", "2"));
        assertThat(noMatch(outcome).recommendedAction()).isEqualTo(HINTS.retryWithTokenNearMiss(true).reason());
    }

    @Test
    void aNameNoIndexedNameIsBuiltFromKeepsThePre515OutcomeExactly() {
        ResolveSymbolOutcome outcome = resolve("custodyTransactionAction");

        assertThat(outcome.tokenNearMisses()).isEmpty();
        assertThat(outcome.nearMisses()).isEmpty();
        assertThat(noMatch(outcome).recommendedAction()).isEqualTo(HINTS.searchInsteadOfResolving().reason());
    }

    @Test
    void anEditDistanceOnlyMissKeepsThe317Action() {
        ResolveSymbolOutcome outcome = resolve("MybatisStorageDa");

        assertThat(outcome.tokenNearMisses()).isEmpty();
        assertThat(outcome.nearMisses()).extracting(NearMissCandidate::name).containsExactly("MybatisStorageDao");
        assertThat(noMatch(outcome).recommendedAction()).isEqualTo(HINTS.retryWithNearMiss().reason());
    }

    @Test
    void theSamePiecesReorderedPointAtTheTableWithNoAddedPieces() {
        assertThat(resolve("TxnCustody").tokenNearMisses()).containsExactly(row("CUSTODY_TXN", TABLE));
    }

    // --- forms and kind ---------------------------------------------------------------------------------

    @Test
    void aDottedNameReadsItsSimpleName() {
        assertThat(resolve("com.acme.storage.MybatisStorageDaoV2").tokenNearMisses())
                .containsExactly(row("MybatisStorageDao", DAO, "v", "2"));
    }

    @Test
    void aMemberFormReadsTheMemberName() {
        assertThat(resolve("MybatisStorageDao#findAllV2").tokenNearMisses())
                .containsExactly(row("findAll", FIND_ALL, "v", "2"));
    }

    @Test
    void aRecognisedKindNarrowsTheRows() {
        assertThat(resolve("CUSTODY_TXN_V2", "sql.table").tokenNearMisses())
                .containsExactly(row("CUSTODY_TXN", TABLE, "v", "2"));
        assertThat(resolve("CUSTODY_TXN_V2", "java.class").tokenNearMisses()).isEmpty();
    }

    @Test
    void anUnrecognisedKindDoesNotNarrowTheRows() {
        ResolveSymbolOutcome outcome = resolve("CUSTODY_TXN_V2", "no.such.kind");

        assertThat(codes(outcome)).containsExactly(ResolveDiagnosticCodes.INVALID_KIND, ResolveDiagnosticCodes.NO_MATCH);
        assertThat(outcome.tokenNearMisses()).containsExactly(row("CUSTODY_TXN", TABLE, "v", "2"));
    }

    // --- FR-005 truncation --------------------------------------------------------------------------------

    @Test
    void aCutReadAddsItsDiagnosticBeforeNoMatch() {
        lucene.setTokenNearMissCapsForTests(LuceneArtifactSearch.TOKEN_INDEX_MAX_NAMES, 1,
                LuceneArtifactSearch.TOKEN_NEAR_MISS_COLLECTOR_CAP);

        ResolveSymbolOutcome outcome = resolve("AcmeSettlementTxnCustody");

        assertThat(codes(outcome)).containsExactly(
                ResolveDiagnosticCodes.TOKEN_NEAR_MISS_SCAN_TRUNCATED, ResolveDiagnosticCodes.NO_MATCH);
        // Both tables add two pieces; SETTLEMENT_TXN is contiguous in the request, so the one-name cut keeps it.
        assertThat(outcome.tokenNearMisses()).containsExactly(row("SETTLEMENT_TXN", SETTLEMENT, "acme", "custody"));
        Diagnostic truncated = outcome.diagnostics().getFirst();
        assertThat(truncated.message())
                .isEqualTo("The token near-miss read reached its bound; the rows are the best among those read.");
    }

    @Test
    void theTruncationCodeJoinsTheClosedList() {
        assertThat(ResolveDiagnosticCodes.all()).endsWith(ResolveDiagnosticCodes.TOKEN_NEAR_MISS_SCAN_TRUNCATED);
        assertThat(ResolveDiagnosticCodes.TOKEN_NEAR_MISS_SCAN_TRUNCATED)
                .isEqualTo("resolve.token_near_miss_scan_truncated");
    }

    // --- FR-001: never off the NONE + no_match + interpretation path ----------------------------------------

    @Test
    void uniqueAndCandidatesCarryNoTokenRows() {
        assertThat(resolve("CUSTODY_TXN").variant()).isEqualTo(ResolveSymbolOutcome.Variant.UNIQUE);
        assertThat(resolve("CUSTODY_TXN").tokenNearMisses()).isEmpty();

        LuceneArtifactSearch colliding = new LuceneArtifactSearch();
        colliding.index(List.of(
                artifact("java.class:a.OrderLine", "java.class", "OrderLine", "a.OrderLine", Map.of()),
                artifact("java.class:b.OrderLine", "java.class", "OrderLine", "b.OrderLine", Map.of())), "gen-1");
        ResolveSymbolOutcome candidates = new ResolveSymbolService(colliding)
                .resolve(new ResolveSymbolRequest("OrderLine", null, null), "gen-1", GenerationFreshnessState.CURRENT);
        assertThat(candidates.variant()).isEqualTo(ResolveSymbolOutcome.Variant.CANDIDATES);
        assertThat(candidates.tokenNearMisses()).isEmpty();
    }

    @Test
    void noIndexABlankNameAndNoInterpretationPerformNoTokenRead() {
        LuceneArtifactSearch empty = new LuceneArtifactSearch();
        ResolveSymbolOutcome unavailable = new ResolveSymbolService(empty)
                .resolve(new ResolveSymbolRequest("CUSTODY_TXN_V2", null, null), null, GenerationFreshnessState.CURRENT);
        assertThat(codes(unavailable)).containsExactly(ResolveDiagnosticCodes.INDEX_UNAVAILABLE);
        assertThat(unavailable.tokenNearMisses()).isEmpty();

        assertThat(resolve("   ").tokenNearMisses()).isEmpty();
        ResolveSymbolOutcome noInterpretation = resolve("CUSTODY_TXN_V2#");
        assertThat(codes(noInterpretation)).containsExactly(ResolveDiagnosticCodes.NO_MATCH);
        assertThat(noInterpretation.tokenNearMisses()).isEmpty();

        assertThat(empty.tokenNearMissReadsForTests()).isZero();
        assertThat(lucene.tokenNearMissReadsForTests()).isZero();
    }

    // --- FR-008: the search flag ------------------------------------------------------------------------

    @Test
    void theServiceAsksForAtMostFiveRows() {
        // Seven qualifying names: the cap is the service's NEAR_MISS_RETURN_CAP, not only the read's parameter.
        LuceneArtifactSearch seven = new LuceneArtifactSearch();
        List<String> names = List.of("AlphaBeta", "AlphaGamma", "AlphaDelta", "BetaGamma", "BetaDelta", "GammaDelta",
                "AlphaBetaGamma");
        seven.index(names.stream().map(n -> artifact("java.class:a." + n, "java.class", n, "a." + n, Map.of()))
                .toList(), "gen-1");

        ResolveSymbolOutcome outcome = new ResolveSymbolService(seven).resolve(
                new ResolveSymbolRequest("AlphaBetaGammaDeltaV2", null, null), "gen-1", GenerationFreshnessState.CURRENT);

        assertThat(outcome.tokenNearMisses()).hasSize(ResolveSymbolService.NEAR_MISS_RETURN_CAP).hasSize(5);
        assertThat(outcome.tokenNearMisses().getFirst().name()).isEqualTo("AlphaBetaGamma");
    }

    @Test
    void theSearchFlagSkipsTheReadAndKeepsThePre515Action() {
        ResolveSymbolOutcome outcome = service.resolve(new ResolveSymbolRequest("CUSTODY_TXN_V2", null, 1),
                "gen-1", GenerationFreshnessState.CURRENT, false);

        assertThat(outcome.tokenNearMisses()).isEmpty();
        assertThat(noMatch(outcome).recommendedAction()).isEqualTo(HINTS.searchInsteadOfResolving().reason());
        assertThat(lucene.tokenNearMissReadsForTests()).isZero();

        resolve("CUSTODY_TXN_V2");
        assertThat(lucene.tokenNearMissReadsForTests()).isEqualTo(1);
    }

    @Test
    void theTwoTokenActionsAreDistinctFromEachOtherAndFromThe317Ones() {
        List<String> reasons = List.of(HINTS.retryWithTokenNearMiss(true).reason(),
                HINTS.retryWithTokenNearMiss(false).reason(), HINTS.retryWithNearMiss().reason(),
                HINTS.searchInsteadOfResolving().reason());

        assertThat(reasons).doesNotHaveDuplicates();
        assertThat(HINTS.retryWithTokenNearMiss(true).reason()).isEqualTo(
                "No symbol resolved under that name. Re-issue resolve_symbol with one of the returned "
                        + "nearMisses or tokenNearMisses names.");
        assertThat(HINTS.retryWithTokenNearMiss(false).reason()).isEqualTo(
                "No symbol resolved under that name. Re-issue resolve_symbol with one of the returned "
                        + "tokenNearMisses names.");
    }

    // --- helpers --------------------------------------------------------------------------------------

    private ResolveSymbolOutcome resolve(String name) {
        return resolve(name, null);
    }

    private ResolveSymbolOutcome resolve(String name, String kind) {
        return service.resolve(new ResolveSymbolRequest(name, kind, null), "gen-1", GenerationFreshnessState.CURRENT);
    }

    private static TokenNearMissCandidate row(String name, String id, String... extra) {
        return new TokenNearMissCandidate(name, id, List.of(extra));
    }

    private static List<String> codes(ResolveSymbolOutcome outcome) {
        return outcome.diagnostics().stream().map(Diagnostic::code).toList();
    }

    private static Diagnostic noMatch(ResolveSymbolOutcome outcome) {
        return outcome.diagnostics().stream()
                .filter(d -> ResolveDiagnosticCodes.NO_MATCH.equals(d.code()))
                .findFirst()
                .orElseThrow(() -> new AssertionError("expected resolve.no_match on " + outcome.variant()));
    }

    private static Artifact artifact(String id, String kind, String name, String qn, Map<String, Object> fields) {
        Evidence evidence = new Evidence("p", "F.java", 1, 1, name, "x", Confidence.EXACT);
        return new Artifact(id, kind, "root", name, qn, "s", "t", "F.java:L1", fields, "p", "gen-1",
                List.of(evidence));
    }
}
