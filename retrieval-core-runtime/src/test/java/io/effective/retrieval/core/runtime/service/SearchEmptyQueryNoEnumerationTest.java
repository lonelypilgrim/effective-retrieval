package io.effective.retrieval.core.runtime.service;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.AgentNavigationResponse;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.RefinementHint;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.api.model.SearchDiagnosticCodes;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.lang.reflect.Method;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 257: an empty/blank {@code query} that yields an empty ranked result must surface the honest
 * {@code search.empty_query_no_enumeration} code (REPLACING the misleading bare {@code retrieval.no_results}
 * and the empty-query {@code retrieval.over_constrained}) plus a coupled {@code RefinementHint} naming
 * {@code get_architecture}. The trigger keys ONLY on the empty/blank query producing an empty result
 * (regardless of kind/module filter), is strictly subordinate to the truncation / stale-generation /
 * BM25-suppression branches, and never fires for a non-empty query or a non-empty page.
 *
 * <p>One named test per contract-matrix row (behaviors (a)–(f),(h),(i),(j) + null-query + NOT_INDEXED +
 * the diagnostic⇔hint coupling invariant). Each empty-query POSITIVE row asserts BOTH the code present
 * AND the coupled hint (reason, exact {@code suggestedPatch}, {@code get_architecture} in expectedEffect);
 * each NEGATIVE row asserts the code absent from BOTH {@code diagnostics} AND {@code refinementHints}.
 */
class SearchEmptyQueryNoEnumerationTest {

    @TempDir
    Path projectRoot;

    private static final String POPULATED_KIND = "java.method";

    // ── (a) US1/FR-002/SC-001: empty query + populated kindFilter ─────────────────────────────────

    @Test
    void emptyQueryWithPopulatedKindFilterEmitsEnumerationCodeNotLegacyCodes() {
        // Given an indexed corpus where kind java.method has ≥1 artifact.
        RetrievalService service = indexedCurrent(populatedKindCorpus());

        // When search is called with an EMPTY query and the populated kindFilter.
        AgentNavigationResponse<RankedResult> response = service.searchArtifactsForAgent(
                "", POPULATED_KIND, null, controls(), null);

        // Then zero ranked results and the diagnostic set is EXACTLY the new code (no legacy code, and
        // no accidental extra diagnostic leaks onto this path — TQ-003 exact spirit).
        assertThat(response.data()).isEmpty();
        assertThat(response.diagnostics()).containsExactly(SearchDiagnosticCodes.EMPTY_QUERY_NO_ENUMERATION);
        assertEnumerationHintPresent(response);
    }

    // ── (c) US1 AS3: blank (whitespace-only) query ≡ empty ────────────────────────────────────────

    @Test
    void blankWhitespaceQueryWithKindFilterEmitsEnumerationCode() {
        // Given an indexed corpus and a whitespace-only query.
        RetrievalService service = indexedCurrent(populatedKindCorpus());

        // When search is called with "   " (blank per String.isBlank()) and a kindFilter.
        AgentNavigationResponse<RankedResult> response = service.searchArtifactsForAgent(
                "   ", POPULATED_KIND, null, controls(), null);

        // Then it behaves identically to the empty-string case — diagnostic set is EXACTLY the new code.
        assertThat(response.data()).isEmpty();
        assertThat(response.diagnostics()).containsExactly(SearchDiagnosticCodes.EMPTY_QUERY_NO_ENUMERATION);
        assertEnumerationHintPresent(response);
    }

    // ── (b) US2/FR-005: empty query, NO filter ────────────────────────────────────────────────────

    @Test
    void emptyQueryWithNoFilterEmitsEnumerationCodeNotBareNoResults() {
        // Given an indexed, populated corpus.
        RetrievalService service = indexedCurrent(populatedKindCorpus());

        // When search is called with an empty query and no kind/module filter.
        AgentNavigationResponse<RankedResult> response = service.searchArtifactsForAgent(
                "", null, null, controls(), null);

        // Then the new code replaces the bare no_results signal — diagnostic set is EXACTLY the new code.
        assertThat(response.data()).isEmpty();
        assertThat(response.diagnostics()).containsExactly(SearchDiagnosticCodes.EMPTY_QUERY_NO_ENUMERATION);
        assertEnumerationHintPresent(response);
    }

    // ── (h) US2 AS2/FR-005: empty query + moduleFilter ONLY (no kindFilter) ───────────────────────

    @Test
    void emptyQueryWithModuleFilterOnlyEmitsEnumerationCodeNotLegacyCodes() {
        // Given an indexed, populated corpus.
        RetrievalService service = indexedCurrent(populatedKindCorpus());

        // When search is called with an empty query and ONLY a moduleFilter.
        AgentNavigationResponse<RankedResult> response = service.searchArtifactsForAgent(
                "", null, "module", controls(), null);

        // Then the trigger is the empty query, not the filter — diagnostic set is EXACTLY the new code.
        assertThat(response.data()).isEmpty();
        assertThat(response.diagnostics()).containsExactly(SearchDiagnosticCodes.EMPTY_QUERY_NO_ENUMERATION);
        assertEnumerationHintPresent(response);
    }

    // ── Edge case: empty query + nonexistent/zero-member kindFilter (trigger is the query, not contents) ─

    @Test
    void emptyQueryWithNonexistentKindFilterStillEmitsEnumerationCode() {
        // Given an indexed, populated corpus.
        RetrievalService service = indexedCurrent(populatedKindCorpus());

        // When an empty query is issued with a kindFilter for a kind that has ZERO members.
        AgentNavigationResponse<RankedResult> response = service.searchArtifactsForAgent(
                "", "kind.does.not.exist", null, controls(), null);

        // Then the trigger is the empty query, not the corpus/kind contents — diagnostic set is EXACTLY
        // the new code (locks that no kind-population guard is added on top of the blank-query predicate).
        assertThat(response.data()).isEmpty();
        assertThat(response.diagnostics()).containsExactly(SearchDiagnosticCodes.EMPTY_QUERY_NO_ENUMERATION);
        assertEnumerationHintPresent(response);
    }

    // ── (T011a) FR-001: null query at the service boundary (no public surface reaches it) ─────────

    @Test
    void nullQueryWithEmptyResultEmitsEnumerationCode() {
        // Given an indexed, populated corpus.
        RetrievalService service = indexedCurrent(populatedKindCorpus());

        // When search is called with a literal null query (the FR-001 query == null half).
        AgentNavigationResponse<RankedResult> response = service.searchArtifactsForAgent(
                null, POPULATED_KIND, null, controls(), null);

        // Then null is treated identically to blank — diagnostic set is EXACTLY the new code.
        assertThat(response.data()).isEmpty();
        assertThat(response.diagnostics()).containsExactly(SearchDiagnosticCodes.EMPTY_QUERY_NO_ENUMERATION);
        assertEnumerationHintPresent(response);
    }

    // ── (T011c) US4 AS1 note / FR-002: NOT_INDEXED is non-blocking — still emits the new code ─────

    @Test
    void emptyQueryUnderNotIndexedGenerationStillEmitsEnumerationCode() {
        // Given an indexed corpus whose freshness is NOT_INDEXED (treated as CURRENT-equivalent by the
        // existing freshness branch — it does NOT short-circuit like STALE).
        RetrievalService service = indexed(populatedKindCorpus(), "NOT_INDEXED");

        // When search is called with an empty query.
        AgentNavigationResponse<RankedResult> response = service.searchArtifactsForAgent(
                "", POPULATED_KIND, null, controls(), null);

        // Then NOT_INDEXED does NOT suppress the new code (locks the settled clarification). NOT_INDEXED is
        // CURRENT-equivalent in the empty-result branch and contributes NO extra diagnostic on this path,
        // so the diagnostic set is EXACTLY the new code (and stale_generation is necessarily absent).
        assertThat(response.data()).isEmpty();
        assertThat(response.diagnostics()).containsExactly(SearchDiagnosticCodes.EMPTY_QUERY_NO_ENUMERATION);
        assertEnumerationHintPresent(response);
    }

    // ── (d) US3/FR-006: non-empty no-results + kindFilter → over_constrained, NOT the new code ────

    @Test
    void nonEmptyNoResultsQueryWithKindFilterKeepsOverConstrainedAndNotEnumerationCode() {
        // Given an indexed corpus.
        RetrievalService service = indexedCurrent(populatedKindCorpus());

        // When a NON-empty query that matches nothing is issued with a kindFilter.
        AgentNavigationResponse<RankedResult> response = service.searchArtifactsForAgent(
                "ZzzzNoSuchSymbolQqqq", POPULATED_KIND, null, controls(), null);

        // Then the pre-existing over_constrained code is kept and the new code is absent from BOTH carriers.
        assertThat(response.data()).isEmpty();
        assertThat(response.diagnostics()).contains("retrieval.over_constrained");
        assertEnumerationCodeAbsentFromBothCarriers(response);
    }

    // ── (e) US3/FR-006: non-empty no-results, NO filter → bare no_results, NOT the new code ───────

    @Test
    void nonEmptyNoResultsQueryWithNoFilterKeepsBareNoResultsAndNotEnumerationCode() {
        // Given an indexed corpus.
        RetrievalService service = indexedCurrent(populatedKindCorpus());

        // When a NON-empty query that matches nothing is issued with no filter.
        AgentNavigationResponse<RankedResult> response = service.searchArtifactsForAgent(
                "ZzzzNoSuchSymbolQqqq", null, null, controls(), null);

        // Then the pre-existing bare no_results code is kept and the new code is absent from BOTH carriers.
        assertThat(response.data()).isEmpty();
        assertThat(response.diagnostics()).contains("retrieval.no_results");
        assertEnumerationCodeAbsentFromBothCarriers(response);
    }

    // ── (f) FR-007: non-empty query WITH results → diagnostics unchanged, new code never appears ──

    @Test
    void nonEmptyQueryWithResultsNeverEmitsEnumerationCode() {
        // Given an indexed corpus.
        RetrievalService service = indexedCurrent(populatedKindCorpus());

        // When a non-empty query DOES return results.
        AgentNavigationResponse<RankedResult> response = service.searchArtifactsForAgent(
                "placeOrder", null, null, controls(), null);

        // Then results are returned and the FULL pre-feature diagnostic/hint surface on this with-results,
        // identity-anchored, non-truncated page is UNCHANGED by feature 257: diagnostics stays EMPTY, and
        // refinementHints carries EXACTLY the pre-existing camelCase query-expansion hint (placeOrder →
        // place/order) — nothing more. This is strictly stronger than "the new code is absent": an
        // accidental extra diagnostic OR an extra hint (e.g. a leaked enumeration hint) on the hot path now
        // fails, because the byte-for-byte pre-feature set is pinned (TQ-001(f)).
        assertThat(response.data()).isNotEmpty();
        assertThat(response.diagnostics()).isEmpty();
        assertThat(response.refinementHints())
                .extracting(RefinementHint::reason)
                .containsExactly(SearchDiagnosticCodes.QUERY_EXPANDED);
        assertEnumerationCodeAbsentFromBothCarriers(response);
    }

    // ── (i) US4 AS1/FR-002: precedence — STALE generation owns the empty result over the new code ─

    @Test
    void emptyQueryUnderStaleGenerationKeepsStaleCodeAndNotEnumerationCode() {
        // Given an indexed corpus whose generation is STALE (non-CURRENT, non-NOT_INDEXED).
        RetrievalService service = indexed(populatedKindCorpus(), "STALE");

        // When an empty query is issued.
        AgentNavigationResponse<RankedResult> response = service.searchArtifactsForAgent(
                "", POPULATED_KIND, null, controls(), null);

        // Then the more-specific stale-generation signal wins; the new code is absent from BOTH carriers
        // (guards the attach-point-B-coupled-to-A precedence split).
        assertThat(response.data()).isEmpty();
        assertThat(response.diagnostics()).contains("retrieval.stale_generation");
        assertEnumerationCodeAbsentFromBothCarriers(response);
    }

    // ── (j) US4 AS2: precedence — higher-priority empty-result owners SUPPRESS the new code ────────

    @Test
    void higherPrecedenceEmptyResultOwnersSuppressEnumerationCodeEvenWithBlankQuery() throws Exception {
        // The new enumeration trigger MUST sit strictly AFTER the truncation / stale-generation /
        // BM25-suppression early-returns inside the empty-result diagnostic branch. The real contract is
        // BEHAVIORAL PRECEDENCE: when a higher-precedence condition co-occurs with a blank query AND an
        // empty ranked set, the higher-precedence branch OWNS the result and the new code is NOT emitted.
        //
        // The branch-order owner is the empty-page classifier — the single method that classifies an
        // empty page. Feature 325 moved it to AgentSearchReadModel with the rest of the search body; the
        // service still owns the state it reads (freshness, index usability) and hands it over through
        // the callback seam, so the composer is resolved FROM the service (see composerOf) rather than
        // built bare — that is what keeps `current` and `stale` genuinely different here. Through the PUBLIC surface a blank query short-circuits Lucene to zero candidates,
        // so truncation (needs a size-trimmed non-empty page) and BM25-suppression (needs a non-empty
        // candidate set) can NEVER co-occur with a blank query — making a public-surface behavioral oracle
        // for those two structurally impossible. We therefore drive the classifier method DIRECTLY (the
        // true contract location) with each higher-precedence flag forced ON alongside a blank query +
        // empty ranked set, and assert the higher-precedence code OWNS the result while the new code is
        // absent. The STALE case additionally has a public-surface behavioral twin
        // (emptyQueryUnderStaleGenerationKeepsStaleCodeAndNotEnumerationCode).
        RetrievalService current = indexedCurrent(populatedKindCorpus());
        RetrievalService stale = indexed(populatedKindCorpus(), "STALE");

        Method responseDiagnostics = AgentSearchReadModel.class.getDeclaredMethod("responseDiagnostics",
                String.class, String.class, String.class, RetrievalControls.class,
                List.class, List.class, boolean.class, boolean.class, boolean.class,
                boolean.class);
        responseDiagnostics.setAccessible(true);
        Object currentComposer = composerOf(current);
        Object staleComposer = composerOf(stale);

        List<RankedResult> emptyRanked = List.of();
        List<RankedResult> emptyVisible = List.of();

        // (i) Truncation precedence: truncated=true with a blank query + empty result → the truncation code
        // owns the result; the new enumeration code is NOT emitted (truncation early-return precedes it).
        @SuppressWarnings("unchecked")
        List<String> truncated = (List<String>) responseDiagnostics.invoke(currentComposer,
                "", POPULATED_KIND, null, controls(), emptyRanked, emptyVisible, true, false, false, false);
        assertThat(truncated)
                .as("truncation must OWN the empty result and supersede the empty-query enumeration code")
                .containsExactly("RESPONSE_TRUNCATED_AT_ITEM_BOUNDARY")
                .doesNotContain(SearchDiagnosticCodes.EMPTY_QUERY_NO_ENUMERATION);

        // (ii) Stale-generation precedence: a STALE service with a blank query + empty result → the stale
        // code owns the result; the new enumeration code is NOT emitted (stale early-return precedes it).
        @SuppressWarnings("unchecked")
        List<String> staleOwned = (List<String>) responseDiagnostics.invoke(staleComposer,
                "", POPULATED_KIND, null, controls(), emptyRanked, emptyVisible, false, false, false, false);
        assertThat(staleOwned)
                .as("stale generation must OWN the empty result and supersede the empty-query enumeration code")
                .containsExactly("retrieval.stale_generation")
                .doesNotContain(SearchDiagnosticCodes.EMPTY_QUERY_NO_ENUMERATION);

        // (iii) BM25-suppression precedence: bm25Suppressed=true with a blank query + empty result → the
        // suppression code owns the result; the new enumeration code is NOT emitted (bm25 early-return
        // precedes it). This branch precedes BOTH over_constrained and the empty-query enumeration code.
        @SuppressWarnings("unchecked")
        List<String> bm25Owned = (List<String>) responseDiagnostics.invoke(currentComposer,
                "", POPULATED_KIND, null, controls(), emptyRanked, emptyVisible, false, true, false, false);
        assertThat(bm25Owned)
                .as("bm25 suppression must OWN the empty result and supersede the empty-query enumeration code")
                .containsExactly("retrieval.bm25_suppressed")
                .doesNotContain(SearchDiagnosticCodes.EMPTY_QUERY_NO_ENUMERATION);

        // Positive control on the SAME method: with every higher-precedence flag OFF, the blank query +
        // empty result DOES yield exactly the new enumeration code — proving the branch is reached (and
        // owned) only once the higher-precedence owners decline it.
        @SuppressWarnings("unchecked")
        List<String> enumerationOwned = (List<String>) responseDiagnostics.invoke(currentComposer,
                "", POPULATED_KIND, null, controls(), emptyRanked, emptyVisible, false, false, false, false);
        assertThat(enumerationOwned)
                .as("with no higher-precedence owner, the blank-query empty result yields the enumeration code")
                .containsExactly(SearchDiagnosticCodes.EMPTY_QUERY_NO_ENUMERATION);
    }

    /**
     * Feature 325: resolve the {@link AgentSearchReadModel} the SERVICE itself uses, through its private
     * lazy factory. Building a bare composer instead would decouple this test from the service state the
     * classifier reads through the callback seam, and the CURRENT-vs-STALE distinction the assertions
     * above rest on would silently vanish.
     */
    private static Object composerOf(RetrievalService service) throws Exception {
        Method factory = RetrievalService.class.getDeclaredMethod("agentSearchReadModel");
        factory.setAccessible(true);
        return factory.invoke(service);
    }

    // ── (j) US4 AS2: diagnostic⇔hint COUPLING invariant across the scenario matrix ────────────────

    @Test
    void enumerationHintPresentIffEnumerationCodePresentAcrossScenarioMatrix() {
        // Drive the same service across the full matrix and assert the structural invariant: the
        // enumeration RefinementHint is present IFF the code is in diagnostics (permanently locks
        // attach point B to A's ownership decision — a higher-precedence owner suppresses BOTH).
        RetrievalService current = indexedCurrent(populatedKindCorpus());
        RetrievalService stale = indexed(populatedKindCorpus(), "STALE");

        List<AgentNavigationResponse<RankedResult>> matrix = List.of(
                current.searchArtifactsForAgent("", POPULATED_KIND, null, controls(), null),   // (a) present
                current.searchArtifactsForAgent("   ", POPULATED_KIND, null, controls(), null), // (c) present
                current.searchArtifactsForAgent("", null, null, controls(), null),             // (b) present
                current.searchArtifactsForAgent("", null, "module", controls(), null),         // (h) present
                current.searchArtifactsForAgent("ZzzzNoSuchSymbolQqqq", POPULATED_KIND, null, controls(), null), // (d) absent
                current.searchArtifactsForAgent("ZzzzNoSuchSymbolQqqq", null, null, controls(), null),           // (e) absent
                current.searchArtifactsForAgent("placeOrder", null, null, controls(), null),   // (f) absent (has results)
                stale.searchArtifactsForAgent("", POPULATED_KIND, null, controls(), null));     // (i) absent (stale wins)

        for (AgentNavigationResponse<RankedResult> response : matrix) {
            boolean codePresent = response.diagnostics()
                    .contains(SearchDiagnosticCodes.EMPTY_QUERY_NO_ENUMERATION);
            boolean hintPresent = response.refinementHints().stream()
                    .anyMatch(hint -> hint.reason().equals(SearchDiagnosticCodes.EMPTY_QUERY_NO_ENUMERATION));
            assertThat(hintPresent)
                    .as("hint present IFF code present for diagnostics=%s", response.diagnostics())
                    .isEqualTo(codePresent);
        }
    }

    // ── shared assertions ─────────────────────────────────────────────────────────────────────────

    private static void assertEnumerationHintPresent(AgentNavigationResponse<RankedResult> response) {
        assertThat(response.refinementHints())
                .filteredOn(hint -> hint.reason().equals(SearchDiagnosticCodes.EMPTY_QUERY_NO_ENUMERATION))
                .singleElement()
                .satisfies(hint -> {
                    assertThat(hint.reason()).isEqualTo(SearchDiagnosticCodes.EMPTY_QUERY_NO_ENUMERATION);
                    assertThat(hint.suggestedPatch()).isEqualTo(Map.of("tool", "get_architecture"));
                    assertThat(hint.expectedEffect()).contains("get_architecture");
                });
    }

    private static void assertEnumerationCodeAbsentFromBothCarriers(AgentNavigationResponse<RankedResult> response) {
        assertThat(response.diagnostics()).doesNotContain(SearchDiagnosticCodes.EMPTY_QUERY_NO_ENUMERATION);
        assertThat(response.refinementHints())
                .noneMatch(hint -> hint.reason().equals(SearchDiagnosticCodes.EMPTY_QUERY_NO_ENUMERATION));
    }

    // ── helpers (mirror PathExcludedAllLuceneTriggerTest#indexed) ─────────────────────────────────

    private RetrievalService indexedCurrent(List<Artifact> artifacts) {
        return indexed(artifacts, "CURRENT");
    }

    private RetrievalService indexed(List<Artifact> artifacts, String freshness) {
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        GraphSnapshotStore graphStore = new GraphSnapshotStore();
        IndexingManifestStore manifestStore = new IndexingManifestStore();
        lucene.index(artifacts, "gen-1");
        graphStore.save(IndexingCoordinator.graphSnapshotPath(projectRoot),
                graphStore.build("gen-1", "gen-1", artifacts, List.of()));
        manifestStore.save(IndexingCoordinator.manifestPath(projectRoot),
                new IndexingManifest("gen-1", artifacts.size(), Map.of(), List.of(), List.of(),
                        "2026-05-27T00:00:00Z"));
        return new RetrievalService(null, lucene, new GraphTraversalService(),
                graphStore, manifestStore, projectRoot).withFreshness(freshness);
    }

    private static List<Artifact> populatedKindCorpus() {
        return List.of(
                method("java.method:com.acme.api.OrderService#placeOrder()", "placeOrder",
                        "placeOrder order service", "src/main/java/com/acme/api/OrderService.java"),
                method("java.method:com.acme.api.OrderRepository#placeOrder()", "placeOrder",
                        "placeOrder order repository", "src/main/java/com/acme/api/OrderRepository.java"));
    }

    private static Artifact method(String id, String name, String searchableText, String sourceLocation) {
        String qualified = id.substring(id.indexOf(':') + 1);
        return new Artifact(id, POPULATED_KIND, "module", name, qualified, "summary " + name,
                searchableText, sourceLocation, Map.of(), "test", "gen-1",
                List.of(new Evidence("test", sourceLocation, 1, 1, "", "fixture", Confidence.EXACT)));
    }

    private static RetrievalControls controls() {
        return new RetrievalControls(0.0, 50, 32768, 8, 8, 200, true, Set.of(), Set.of());
    }
}
