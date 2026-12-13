package io.effective.retrieval.core.runtime.service.resolve;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GenerationFreshnessState;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import io.effective.retrieval.index.lucene.NearMissCandidate;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Feature 317 US2 (FR-006) — {@code resolve_symbol} attaches "did you mean" candidates on
 * {@code NONE} + {@code resolve.no_match}, and on no other outcome.
 *
 * <p>The population is the same one an exact resolve queries, so a suggestion can never name a
 * symbol the caller could not then resolve. The scan must not run at all when there is no index —
 * {@code resolve.index_unavailable} is answered before any corpus read, and that is asserted by
 * counting calls rather than by observing an empty list, which would pass either way.
 */
class ResolveSymbolNearMissTest {

    private LuceneArtifactSearch lucene;
    private ResolveSymbolService service;

    @BeforeEach
    void setUp() {
        lucene = new LuceneArtifactSearch();
        lucene.index(List.of(
                artifact("java.class:org.example.OrderService", "java.class", "OrderService",
                        "org.example.OrderService"),
                artifact("java.class:org.example.PaymentService", "java.class", "PaymentService",
                        "org.example.PaymentService"),
                artifact("java.method:org.example.OrderService#placeOrder", "java.method", "placeOrder",
                        "org.example.OrderService#placeOrder")),
                "gen-1");
        service = new ResolveSymbolService(lucene);
    }

    // --- the near-miss is attached on NONE + no_match ------------------------------------------

    @Test
    void anEditDistanceOneMissReturnsTheIntendedSymbol() {
        ResolveSymbolOutcome outcome = resolve("OrderServics");

        assertThat(outcome.variant()).isEqualTo(ResolveSymbolOutcome.Variant.NONE);
        assertThat(codes(outcome)).contains(ResolveDiagnosticCodes.NO_MATCH);
        assertThat(outcome.nearMisses()).extracting(NearMissCandidate::name).contains("OrderService");
    }

    @Test
    void aTranspositionMissReturnsTheIntendedSymbol() {
        // The metric divergence that matters: Damerau counts this as 1 edit.
        ResolveSymbolOutcome outcome = resolve("OrderSevrice");

        assertThat(outcome.nearMisses()).extracting(NearMissCandidate::name).contains("OrderService");
    }

    @Test
    void nearMissesAreCappedAtFiveOnACorpusThatOffersMore() {
        // The query must be in range of MORE than five names or the cap is not exercised. An earlier
        // version used "Servic", which is >= 6 edits from every name in this fixture, so it asserted
        // "at most 5" against an empty list.
        LuceneArtifactSearch crowded = new LuceneArtifactSearch();
        crowded.index(List.of(
                artifact("java.class:a.Alpha", "java.class", "Alpha", "a.Alpha"),
                artifact("java.class:a.Alphb", "java.class", "Alphb", "a.Alphb"),
                artifact("java.class:a.Alphc", "java.class", "Alphc", "a.Alphc"),
                artifact("java.class:a.Alphd", "java.class", "Alphd", "a.Alphd"),
                artifact("java.class:a.Alphe", "java.class", "Alphe", "a.Alphe"),
                artifact("java.class:a.Alphf", "java.class", "Alphf", "a.Alphf"),
                artifact("java.class:a.Alphg", "java.class", "Alphg", "a.Alphg")),
                "gen-1");

        ResolveSymbolOutcome outcome = new ResolveSymbolService(crowded)
                .resolve(new ResolveSymbolRequest("Alphx", null, null), "gen-1",
                        GenerationFreshnessState.CURRENT);

        assertThat(outcome.nearMisses())
                .as("the service must apply NEAR_MISS_RETURN_CAP = 5")
                .hasSize(5);
    }

    @Test
    void nearMissesUseATotalOrderSoRepeatRunsAgree() {
        List<NearMissCandidate> first = resolve("OrderServics").nearMisses();
        assertThat(first)
                .as("the query must actually produce near-misses, or this compares empty to empty")
                .isNotEmpty();

        for (int run = 0; run < 5; run++) {
            assertThat(resolve("OrderServics").nearMisses()).isEqualTo(first);
        }
    }

    @Test
    void aNameWithNoCandidateWithinDistanceTwoReturnsAnEmptyListNotAnAbsentOne() {
        // Empty is the honest answer to "did you mean" — it is still an UNKNOWN_SYMBOL outcome, not
        // a different class, and the field must be present-and-empty rather than null.
        ResolveSymbolOutcome outcome = resolve("Ordyryzervicexyz");

        assertThat(outcome.variant()).isEqualTo(ResolveSymbolOutcome.Variant.NONE);
        assertThat(codes(outcome)).contains(ResolveDiagnosticCodes.NO_MATCH);
        assertThat(outcome.nearMisses()).isNotNull().isEmpty();
    }

    // --- kind narrowing (FR-006) ---------------------------------------------------------------

    @Test
    void aRecognizedKindNarrowsTheNearMissPopulation() {
        ResolveSymbolOutcome asClass = resolve("placeOrdr", "java.class");

        assertThat(asClass.nearMisses()).extracting(NearMissCandidate::name)
                .doesNotContain("placeOrder");
    }

    @Test
    void anUnrecognizedKindDoesNotNarrowTheNearMissPopulation() {
        // The branch a wrong implementation gets wrong: filtering by a kind the index does not have
        // returns an empty list that looks exactly like "no near-misses exist". The invalid_kind
        // diagnostic must still fire, and the suggestions must match the unfiltered run.
        ResolveSymbolOutcome unrecognized = resolve("placeOrdr", "java.nosuchkind");
        ResolveSymbolOutcome unfiltered = resolve("placeOrdr");

        assertThat(codes(unrecognized)).contains(ResolveDiagnosticCodes.INVALID_KIND);
        assertThat(unrecognized.nearMisses()).isEqualTo(unfiltered.nearMisses());
        assertThat(unrecognized.nearMisses()).extracting(NearMissCandidate::name).contains("placeOrder");
    }

    // --- outcomes that must NOT carry near-misses -----------------------------------------------

    @Test
    void aUniqueResolveCarriesNoNearMisses() {
        ResolveSymbolOutcome outcome = resolve("PaymentService");

        assertThat(outcome.variant()).isEqualTo(ResolveSymbolOutcome.Variant.UNIQUE);
        assertThat(outcome.nearMisses()).isEmpty();
    }

    @Test
    void aCandidatesResolveCarriesNoNearMisses() {
        // Two artifacts sharing a simple name make the resolve ambiguous. Built as its own index
        // rather than by re-indexing the shared fixture, which would not produce a second row.
        LuceneArtifactSearch ambiguous = new LuceneArtifactSearch();
        ambiguous.index(List.of(
                artifact("java.class:org.example.OrderService", "java.class", "OrderService",
                        "org.example.OrderService"),
                artifact("java.class:org.other.OrderService", "java.class", "OrderService",
                        "org.other.OrderService")),
                "gen-1");

        ResolveSymbolOutcome outcome = new ResolveSymbolService(ambiguous)
                .resolve(new ResolveSymbolRequest("OrderService", null, null), "gen-1",
                        GenerationFreshnessState.CURRENT);

        assertThat(outcome.variant()).isEqualTo(ResolveSymbolOutcome.Variant.CANDIDATES);
        assertThat(outcome.nearMisses()).isEmpty();
    }

    @Test
    void aBlankNameCarriesNoNearMisses() {
        // rejectBlankName returns before resolution; asserted at the SERVICE level because the
        // Lucene guard alone would not catch a regression that adds suggestions on this path.
        ResolveSymbolOutcome outcome = resolve("   ");

        assertThat(codes(outcome)).contains(ResolveDiagnosticCodes.BLANK_NAME);
        assertThat(outcome.nearMisses()).isEmpty();
    }

    // --- no index: answered before any corpus read ----------------------------------------------

    @Test
    void anAbsentIndexReturnsIndexUnavailableWithNoNearMissesAndNoScan() {
        CountingArtifactSearch counting = new CountingArtifactSearch();
        ResolveSymbolOutcome outcome = new ResolveSymbolService(counting)
                .resolve(new ResolveSymbolRequest("OrderService", null, null), "gen-1",
                        GenerationFreshnessState.CURRENT);

        assertThat(codes(outcome)).contains(ResolveDiagnosticCodes.INDEX_UNAVAILABLE);
        assertThat(outcome.nearMisses()).isEmpty();
        assertThat(counting.nearMissCalls)
                .as("the no-index guard must return BEFORE any near-miss scan, not scan and discard")
                .isZero();
    }

    /** Counts near-miss calls so "did not scan" is proven, not inferred from an empty result. */
    private static final class CountingArtifactSearch extends LuceneArtifactSearch {
        private int nearMissCalls;

        @Override
        public synchronized List<NearMissCandidate> resolveSymbolNearMisses(
                String simpleName, String kindHintOrNull, int returnCap) {
            nearMissCalls++;
            return super.resolveSymbolNearMisses(simpleName, kindHintOrNull, returnCap);
        }
    }

    // --- FR-007 recovery, asserted on the LIVE envelope for BOTH sub-cases --------------------

    @Test
    void aNonEmptyNearMissListCarriesTheReResolveRecovery() {
        // The gate found this untested end-to-end: a swap of the two branches would leave the
        // builder-level mapping suite green while shipping the wrong advice.
        io.effective.retrieval.core.api.model.Diagnostic noMatch = noMatchDiagnostic(resolve("OrderServics"));

        assertThat(noMatch.recommendedAction())
                .isEqualTo(new io.effective.retrieval.core.runtime.workflow.RecoveryHintBuilder()
                        .retryWithNearMiss().reason());
    }

    @Test
    void anEmptyNearMissListCarriesTheSearchInsteadRecovery() {
        io.effective.retrieval.core.api.model.Diagnostic noMatch =
                noMatchDiagnostic(resolve("Ordyryzervicexyz"));

        assertThat(noMatch.recommendedAction())
                .isEqualTo(new io.effective.retrieval.core.runtime.workflow.RecoveryHintBuilder()
                        .searchInsteadOfResolving().reason());
    }

    @Test
    void theTwoNearMissRecoveriesAreDifferentStringsOnTheLiveEnvelope() {
        // Proves the branch is real rather than both arms rendering one string.
        assertThat(noMatchDiagnostic(resolve("OrderServics")).recommendedAction())
                .isNotEqualTo(noMatchDiagnostic(resolve("Ordyryzervicexyz")).recommendedAction());
    }

    private static io.effective.retrieval.core.api.model.Diagnostic noMatchDiagnostic(
            ResolveSymbolOutcome outcome) {
        return outcome.diagnostics().stream()
                .filter(d -> ResolveDiagnosticCodes.NO_MATCH.equals(d.code()))
                .findFirst()
                .orElseThrow(() -> new AssertionError("expected resolve.no_match on " + outcome.variant()));
    }

    // --- helpers --------------------------------------------------------------------------------

    private ResolveSymbolOutcome resolve(String name) {
        return resolve(name, null);
    }

    private ResolveSymbolOutcome resolve(String name, String kind) {
        return service.resolve(new ResolveSymbolRequest(name, kind, null), "gen-1",
                GenerationFreshnessState.CURRENT);
    }

    private static List<String> codes(ResolveSymbolOutcome outcome) {
        return outcome.diagnostics().stream()
                .map(io.effective.retrieval.core.api.model.Diagnostic::code)
                .toList();
    }

    private static Artifact artifact(String id, String kind, String name, String qn) {
        Evidence evidence = new Evidence("p", "F.java", 1, 1, name, "x", Confidence.EXACT);
        return new Artifact(id, kind, "root", name, qn, "s", "t", "F.java:L1", Map.of(), "p", "gen-1",
                List.of(evidence));
    }
}
