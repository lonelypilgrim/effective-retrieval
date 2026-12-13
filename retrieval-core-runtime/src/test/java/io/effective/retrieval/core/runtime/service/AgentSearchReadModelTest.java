package io.effective.retrieval.core.runtime.service;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.AgentNavigationResponse;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.DetailLevel;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.MatchPhase;
import io.effective.retrieval.core.api.model.QueryFilters;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.RefinementHint;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.api.model.RetrievalStatus;
import io.effective.retrieval.core.api.model.SearchCursor;
import io.effective.retrieval.core.api.model.SearchCursorCodec;
import io.effective.retrieval.core.api.model.SearchDiagnosticCodes;
import io.effective.retrieval.core.api.model.TestScope;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.core.runtime.service.resolve.ResolveSymbolOutcome;
import io.effective.retrieval.core.runtime.service.resolve.ResolveSymbolRequest;
import io.effective.retrieval.core.runtime.service.search.AppendixPlacements;
import io.effective.retrieval.core.runtime.service.search.AppendixWindows;
import io.effective.retrieval.core.runtime.service.search.TieBreakRules;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import org.junit.jupiter.api.Test;

/**
 * Feature 325 (ROADMAP #144) — the composer under a FAKE callback seam.
 *
 * <p>This suite exists because the extraction created something that did not exist before: a
 * {@code search_artifacts} composer that can be driven in isolation. Before feature 325 every one of
 * these branches could only be reached by standing up a wired {@code RetrievalService} with a Lucene
 * index on disk, which is why several of them — the two freshness vocabularies, the probe's
 * strip-and-re-search argument shape, the size-bounding trim loop — had no direct assertion at all.
 *
 * <p><b>Deliberately not a second identity corpus.</b> Byte-identity of the served envelope stays
 * with {@code SearchEnvelopeByteIdentityTest} and its frozen {@code golden196/} goldens; nothing here
 * re-asserts an end-to-end envelope. What is asserted here is the composer's decision structure and
 * the exact shape of what it asks the facade for — the seam itself.
 */
class AgentSearchReadModelTest {

    private static final String STALE_GENERATION = "retrieval.stale_generation";
    private static final String OVER_CONSTRAINED = "retrieval.over_constrained";
    private static final String NO_RESULTS = "retrieval.no_results";
    private static final String GENERATION = "gen-1";

    // ── the fake seam ─────────────────────────────────────────────────────────────────────────────

    /**
     * A recording {@link AgentSearchReadModel.ServiceCallbacks}.
     *
     * <p>Every field is a knob a real {@code RetrievalService} would set from live state, and
     * {@link #candidateCalls} is the record of what the composer asked for — the only way to assert
     * that the path-exclusion probe re-searches with pathFilter stripped and everything else retained.
     */
    private static final class FakeCallbacks implements AgentSearchReadModel.ServiceCallbacks {

        /** The RAW field vocabulary: CURRENT / STALE / NOT_INDEXED. */
        private String freshness = "CURRENT";
        /** The status vocabulary: FRESH / ... — deliberately independent of the field above. */
        private String statusFreshness = "STALE";
        private boolean indexUnusable = false;
        private Optional<AgentNavigationResponse<RankedResult>> legacyResponse = Optional.empty();
        private Function<RetrievalControls, List<RankedResult>> candidates = controls -> List.of();

        private final List<RetrievalControls> candidateCalls = new ArrayList<>();

        @Override
        public QueryFilters mergeKindFilter(String positionalKindFilter, QueryFilters filters) {
            // Deliberately NOT a re-implementation of the facade's rule. This operation is reached only
            // inside the graph-expansion gate, which no test here opens (resolveActiveSnapshot returns
            // null throughout), so a copy of the real merge would be unexercised code whose only
            // possible contribution is drifting away from the original and false-greening a kind-strip
            // or graph-seed path. A test that DOES open the gate must supply a real merge, and this
            // message says so. (Cursor diff gate, Important.)
            throw new AssertionError("mergeKindFilter is reachable only inside the graph-expansion gate; "
                    + "a test that opens that gate must supply a merge matching RetrievalService's");
        }

        private int snapshotResolutions = 0;

        @Override
        public GraphSnapshot resolveActiveSnapshot() {
            snapshotResolutions++;
            return null;
        }

        @Override
        public List<RankedResult> searchArtifactCandidates(String query, String kindFilter, String moduleFilter,
                RetrievalControls controls) {
            candidateCalls.add(controls);
            return candidates.apply(controls);
        }

        @Override
        public java.util.Map<String, String> literalTexts(java.util.Collection<String> artifactIds) {
            return java.util.Map.of(); // feature 472: no index behind this double
        }

        @Override
        public RetrievalStatus status() {
            return new RetrievalStatus(GENERATION, GENERATION, statusFreshness, List.of());
        }

        /** Feature 507 A1.1: the resolver a cell supplies; unset, reaching it is a test failure. */
        private Function<ResolveSymbolRequest, ResolveSymbolOutcome> resolver = request -> {
            throw new AssertionError("resolveSymbol must not be reached with subjectSeed off");
        };

        @Override
        public ResolveSymbolOutcome resolveSymbol(ResolveSymbolRequest request) {
            return resolver.apply(request);
        }

        @Override
        public int serializedBytes(List<RankedResult> ranked) {
            // One byte per row: enough to keep every page inside the default budget, so no test here
            // trips the size-bounding trim loop. That loop is NOT this suite's business — the shipped
            // SizeBoundingSerializeOnceTest already drives it through the facade and asserts tail-first
            // removal, the single-oversized-item skip AND the serialization counts. (Final review, I1.)
            return ranked.size();
        }

        @Override
        public Optional<AgentNavigationResponse<RankedResult>> legacyTableFastPath(String query, String kindFilter,
                String moduleFilter, RetrievalControls effective, String responseGeneration) {
            return legacyResponse;
        }

        @Override
        public String freshness() {
            return freshness;
        }

        /**
         * Feature 369 (final-review finding 2): NULLABLE, because {@code null} is the state a real
         * facade reports when no project is bound, and it is the state in which the grounding signal
         * had no evidence at all.
         */
        private String responseGeneration = GENERATION;

        @Override
        public String responseGeneration() {
            return responseGeneration;
        }

        @Override
        public boolean indexUnusable() {
            return indexUnusable;
        }

        @Override
        public Diagnostic diagnostic(String code, DiagnosticSeverity severity, String message, String generationId) {
            return new Diagnostic(code, severity, message, List.of(), null, List.of(), "remediation",
                    generationId, "core-runtime");
        }

        /**
         * Feature 351 (FR-018): the tokens the search path issued. The fake reproduces the LEGACY
         * derivation — stock whitespace/lowercase plus the camelCase expander — because every existing
         * cell in this class was written against that behaviour and must stay unmoved. The
         * identifier-aware behaviour of this seam is covered where it belongs, against a real index,
         * by {@code QueryExpandedHintEndToEndTest}.
         */
        @Override
        public List<String> issuedQueryTokens(String query) {
            if (query == null || query.isBlank()) {
                return List.of();
            }
            java.util.LinkedHashSet<String> issued = new java.util.LinkedHashSet<>();
            for (String word : query.trim().split("\\s+")) {
                if (!word.isEmpty()) {
                    issued.add(word.toLowerCase(java.util.Locale.ROOT));
                }
            }
            issued.addAll(io.effective.retrieval.index.lucene.CamelCaseTokenExpander.expandQuery(query));
            return List.copyOf(issued);
        }

        /**
         * Feature 369: the fake's vocabulary is the artifacts it was handed, matched on the same
         * three identifier fields production reads — id, name and qualifiedName, lowercased and
         * compared for EQUALITY. Containment is deliberately not implemented: {@code order} must not
         * resolve against {@code OrderService}, and a fake that let it would green a cell production
         * fails.
         *
         * <p>Answering a constant here would make every existing cell in this class emit the
         * grounding signal (or none of them) for a reason unrelated to what the cell tests.
         */
        @Override
        public boolean identifierPresent(String token) {
            if (token == null || token.isBlank()) {
                return false;
            }
            for (io.effective.retrieval.core.api.model.Artifact artifact : vocabulary()) {
                for (String candidate : List.of(
                        artifact.id() == null ? "" : artifact.id(),
                        artifact.name() == null ? "" : artifact.name(),
                        artifact.qualifiedName() == null ? "" : artifact.qualifiedName())) {
                    if (candidate.toLowerCase(java.util.Locale.ROOT).equals(token)) {
                        return true;
                    }
                }
            }
            return false;
        }

        @Override
        public boolean sourceFilePresent(String name) {
            return false; // feature 507: no files behind this double
        }

        /** The artifacts this fake stands for. Empty unless a cell supplies them. */
        private List<io.effective.retrieval.core.api.model.Artifact> vocabulary = List.of();

        List<io.effective.retrieval.core.api.model.Artifact> vocabulary() {
            return vocabulary;
        }
    }

    private static AgentSearchReadModel composer(FakeCallbacks callbacks) {
        return new AgentSearchReadModel(null, AppendixPlacements.shipped(), TieBreakRules.shipped(),
                AppendixWindows.shipped(), callbacks);
    }

    /** Default controls: 20 rows, a large byte budget, no filters. */
    private static RetrievalControls controls() {
        return RetrievalControls.defaults();
    }

    private static RetrievalControls controls(int maxResults, int maxResponseSize) {
        return new RetrievalControls(0.25, maxResults, maxResponseSize, 8, 8, 200, true, Set.of(), Set.of(),
                DetailLevel.STANDARD, QueryFilters.empty(), false, false);
    }

    /**
     * EXACT-phase rows on purpose: {@code Bm25SuppressionPolicy} withholds BM25-only candidate sets, and
     * these tests are about the composer's own branches, not about re-testing suppression.
     */
    private static List<RankedResult> rows(String... ids) {
        List<RankedResult> rows = new ArrayList<>(ids.length);
        for (int i = 0; i < ids.length; i++) {
            rows.add(new RankedResult(ids[i], ids[i], ids[i], "", MatchPhase.EXACT, i + 1, 1.0,
                    List.of("name"), "src/main/java/" + ids[i] + ".java", false, "exact match",
                    Confidence.EXACT, List.of(), kindOf(ids[i]), null, null, null, null, null));
        }
        return rows;
    }

    private static String kindOf(String artifactId) {
        int separator = artifactId.indexOf(':');
        return separator <= 0 ? "java.class" : artifactId.substring(0, separator);
    }

    private static List<String> hintCodes(AgentNavigationResponse<RankedResult> response) {
        return response.refinementHints().stream().map(RefinementHint::reason).toList();
    }

    private static AgentNavigationResponse<RankedResult> search(AgentSearchReadModel model, String query,
            String kindFilter, RetrievalControls controls) {
        return model.search(query, kindFilter, null, controls, null, false, false, false);
    }

    // ── pathFilter partitioning at the service boundary (feature 091b) ────────────────────────────

    @Test
    void anEntirelyMalformedPathFilterShortCircuitsBeforeAnySearchRuns() {
        FakeCallbacks callbacks = new FakeCallbacks();
        callbacks.candidates = ignored -> rows("java.class:A");
        RetrievalControls withLeadingSlashGlobs = controls().withQueryFilters(new QueryFilters(
                Set.of(), Set.of(), Set.of(), Set.of(), TestScope.ANY, Set.of("/abs/**", "/other/**")));

        AgentNavigationResponse<RankedResult> response =
                search(composer(callbacks), "anything", null, withLeadingSlashGlobs);

        assertThat(response.data()).isEmpty();
        assertThat(response.diagnostics()).containsExactly(SearchDiagnosticCodes.INVALID_PATH_FILTER);
        assertThat(response.pageInfo().total()).isZero();
        assertThat(callbacks.candidateCalls)
                .as("an unsatisfiable pathFilter must never reach the candidate route")
                .isEmpty();
    }

    @Test
    void aPartiallyMalformedPathFilterIsSanitisedBeforeTheCandidateSearchAndStillWarns() {
        FakeCallbacks callbacks = new FakeCallbacks();
        callbacks.candidates = ignored -> rows("java.class:A");
        RetrievalControls mixedGlobs = controls().withQueryFilters(new QueryFilters(
                Set.of(), Set.of(), Set.of(), Set.of(), TestScope.ANY, Set.of("/abs/**", "src/**")));

        AgentNavigationResponse<RankedResult> response =
                search(composer(callbacks), "anything", null, mixedGlobs);

        assertThat(response.data()).hasSize(1);
        assertThat(response.diagnostics()).contains(SearchDiagnosticCodes.INVALID_PATH_FILTER);
        assertThat(callbacks.candidateCalls).hasSize(1);
        assertThat(callbacks.candidateCalls.get(0).queryFilters().pathFilter())
                .as("Lucene must receive only the satisfiable globs")
                .containsExactly("src/**");
    }

    // ── the legacy db.table fast path, which stayed on the facade ─────────────────────────────────

    @Test
    void aPresentLegacyFastPathResponseIsReturnedVerbatimAndNoSearchRuns() {
        FakeCallbacks callbacks = new FakeCallbacks();
        AgentNavigationResponse<RankedResult> canned = new AgentNavigationResponse<>(GENERATION,
                rows("db.table:public.orders"), "1 ranked result(s)", List.of("db.table:public.orders"),
                false, 7, null, List.of(), null, List.of(), null);
        callbacks.legacyResponse = Optional.of(canned);
        callbacks.candidates = ignored -> rows("java.class:A");

        AgentNavigationResponse<RankedResult> response = search(composer(callbacks), "ORDERS", null, controls());

        assertThat(response).isSameAs(canned);
        assertThat(callbacks.candidateCalls).isEmpty();
    }

    @Test
    void anAbsentLegacyFastPathFallsThroughToTheFilteredSearch() {
        FakeCallbacks callbacks = new FakeCallbacks();
        callbacks.candidates = ignored -> rows("java.class:A", "java.class:B");

        AgentNavigationResponse<RankedResult> response = search(composer(callbacks), "A", null, controls());

        assertThat(response.data()).extracting(RankedResult::artifactId)
                .containsExactly("java.class:A", "java.class:B");
        assertThat(callbacks.candidateCalls).hasSize(1);
    }

    // ── the two freshness vocabularies (the substitution trap this extraction had to survive) ─────

    @Test
    void theEmptyPageClassifierReadsTheRawFreshnessFieldAndNotTheStatusVocabulary() {
        // status() says CURRENT, the raw field says STALE. The pairing is chosen so the substitution is
        // OBSERVABLE: with status()="FRESH" both readings land on the stale branch (the classifier's
        // guard is !"CURRENT".equals(x) && !"NOT_INDEXED".equals(x), which "FRESH" also satisfies) and
        // the test would pass either way. With "CURRENT", swapping the source skips the stale branch
        // entirely and the page classifies as no_results instead. (Final review, I2 — the first version
        // of this test named itself the guard for this substitution and did not actually catch it.)
        FakeCallbacks callbacks = new FakeCallbacks();
        callbacks.freshness = "STALE";
        callbacks.statusFreshness = "CURRENT";

        AgentNavigationResponse<RankedResult> response = search(composer(callbacks), "anything", null, controls());

        assertThat(response.diagnostics()).containsExactly(STALE_GENERATION);
    }

    @Test
    void theNotIndexedFieldValueIsNotTreatedAsStale() {
        // "NOT_INDEXED" is explicitly excluded from the stale branch, so classification continues into
        // the empty-result region rather than reporting a stale generation that does not exist.
        FakeCallbacks callbacks = new FakeCallbacks();
        callbacks.freshness = "NOT_INDEXED";

        AgentNavigationResponse<RankedResult> response = search(composer(callbacks), "anything", null, controls());

        assertThat(response.diagnostics()).doesNotContain(STALE_GENERATION).containsExactly(NO_RESULTS);
    }

    // ── empty-page classification precedence (features 257 / 317 / 226) ───────────────────────────

    @Test
    void anUnusableIndexSupersedesOverConstrainedForANonBlankQuery() {
        FakeCallbacks callbacks = new FakeCallbacks();
        callbacks.indexUnusable = true;

        AgentNavigationResponse<RankedResult> response =
                search(composer(callbacks), "anything", "java.class", controls());

        assertThat(response.diagnostics()).containsExactly(SearchDiagnosticCodes.NOT_INDEXED);
        // Feature 507 (FR-006): no resolve pointer on an unusable index, where resolve answers index_unavailable.
        assertThat(hintCodes(response)).containsExactly(SearchDiagnosticCodes.NOT_INDEXED);
    }

    @Test
    void aBlankQuerySupersedesTheUnusableIndexCode() {
        // A blank query enumerates nothing however healthy the index is, so answering it with
        // "not indexed" would send the agent to a remedy that cannot help.
        FakeCallbacks callbacks = new FakeCallbacks();
        callbacks.indexUnusable = true;

        AgentNavigationResponse<RankedResult> response =
                search(composer(callbacks), "   ", "java.class", controls());

        assertThat(response.diagnostics()).containsExactly(SearchDiagnosticCodes.EMPTY_QUERY_NO_ENUMERATION);
        assertThat(hintCodes(response))
                .containsExactly(SearchDiagnosticCodes.EMPTY_QUERY_NO_ENUMERATION);
    }

    @Test
    void aFilteredEmptyPageReportsOverConstrainedAheadOfThePathExclusionCode() {
        FakeCallbacks callbacks = new FakeCallbacks();
        // Empty under the pathFilter, non-empty once it is stripped: the probe's firing condition.
        callbacks.candidates = c -> c.queryFilters().pathFilter().isEmpty()
                ? rows("java.class:A") : List.of();
        RetrievalControls filtered = controls().withQueryFilters(new QueryFilters(
                Set.of(), Set.of(), Set.of(), Set.of(), TestScope.ANY, Set.of("src/**")));

        AgentNavigationResponse<RankedResult> response =
                search(composer(callbacks), "anything", "java.class", filtered);

        assertThat(response.diagnostics())
                .containsExactly(OVER_CONSTRAINED, SearchDiagnosticCodes.PATH_EXCLUDED_ALL);
        // Feature 507 (FR-006): "anything" names no identifier, so the resolve pointer follows, LAST.
        assertThat(hintCodes(response))
                .containsExactly(SearchDiagnosticCodes.PATH_EXCLUDED_ALL, SearchDiagnosticCodes.NO_EXACT_MATCH);
    }

    // ── the path-exclusion probe (feature 226) ────────────────────────────────────────────────────

    @Test
    void theProbeReRunsTheSearchWithOnlyThePathFilterStripped() {
        FakeCallbacks callbacks = new FakeCallbacks();
        callbacks.candidates = c -> c.queryFilters().pathFilter().isEmpty()
                ? rows("java.class:A") : List.of();
        QueryFilters rich = new QueryFilters(Set.of("java.class"), Set.of("java"), Set.of("token"),
                Set.of("banned"), TestScope.PROD, Set.of("src/**"));

        search(composer(callbacks), "anything", null, controls().withQueryFilters(rich));

        assertThat(callbacks.candidateCalls).hasSize(2);
        QueryFilters probeFilters = callbacks.candidateCalls.get(1).queryFilters();
        assertThat(probeFilters.pathFilter()).isEmpty();
        assertThat(probeFilters.kindFilter()).containsExactly("java.class");
        assertThat(probeFilters.producerFilter()).containsExactly("java");
        assertThat(probeFilters.requiredTokens()).containsExactly("token");
        assertThat(probeFilters.prohibitedTokens()).containsExactly("banned");
        assertThat(probeFilters.testScope()).isEqualTo(TestScope.PROD);
    }

    @Test
    void theProbeNeverRunsOnTheResultsReturnedHotPath() {
        FakeCallbacks callbacks = new FakeCallbacks();
        callbacks.candidates = ignored -> rows("java.class:A");
        RetrievalControls filtered = controls().withQueryFilters(new QueryFilters(
                Set.of(), Set.of(), Set.of(), Set.of(), TestScope.ANY, Set.of("src/**")));

        search(composer(callbacks), "anything", null, filtered);

        assertThat(callbacks.candidateCalls)
                .as("a non-empty page already owns its outcome; the probe is pure extra cost")
                .hasSize(1);
    }

    @Test
    void theProbeDoesNotRunWhenTheRawFreshnessFieldIsNotCurrent() {
        FakeCallbacks callbacks = new FakeCallbacks();
        callbacks.freshness = "STALE";
        callbacks.candidates = c -> c.queryFilters().pathFilter().isEmpty()
                ? rows("java.class:A") : List.of();
        RetrievalControls filtered = controls().withQueryFilters(new QueryFilters(
                Set.of(), Set.of(), Set.of(), Set.of(), TestScope.ANY, Set.of("src/**")));

        AgentNavigationResponse<RankedResult> response = search(composer(callbacks), "anything", null, filtered);

        assertThat(callbacks.candidateCalls).hasSize(1);
        assertThat(response.diagnostics()).doesNotContain(SearchDiagnosticCodes.PATH_EXCLUDED_ALL);
    }

    // ── cursor decoding (feature 131) ─────────────────────────────────────────────────────────────

    @Test
    void anUndecodableCursorWarnsAndServesTheFirstPage() {
        FakeCallbacks callbacks = new FakeCallbacks();
        callbacks.candidates = ignored -> rows("java.class:A", "java.class:B");

        AgentNavigationResponse<RankedResult> response = composer(callbacks)
                .search("anything", null, null, controls(), "not-a-cursor", false, false, false);

        assertThat(response.diagnostics()).contains(SearchDiagnosticCodes.INVALID_CURSOR);
        assertThat(response.data()).extracting(RankedResult::artifactId)
                .containsExactly("java.class:A", "java.class:B");
    }

    @Test
    void aCursorMintedForAnotherGenerationWarnsAndServesTheFirstPage() {
        FakeCallbacks callbacks = new FakeCallbacks();
        callbacks.candidates = ignored -> rows("java.class:A", "java.class:B");
        String foreign = SearchCursorCodec.encode(new SearchCursor(SearchCursor.CURRENT_VERSION,
                "some-other-generation", SearchCursorCodec.fingerprint("anything", null, null, controls()), 1));

        AgentNavigationResponse<RankedResult> response = composer(callbacks)
                .search("anything", null, null, controls(), foreign, false, false, false);

        assertThat(response.diagnostics()).contains(SearchDiagnosticCodes.STALE_CURSOR);
        assertThat(response.data()).hasSize(2);
    }

    @Test
    void aCursorMintedForDifferentParametersWarnsAndServesTheFirstPage() {
        FakeCallbacks callbacks = new FakeCallbacks();
        callbacks.candidates = ignored -> rows("java.class:A", "java.class:B");
        String otherParameters = SearchCursorCodec.encode(new SearchCursor(SearchCursor.CURRENT_VERSION,
                GENERATION, SearchCursorCodec.fingerprint("a different query", null, null, controls()), 1));

        AgentNavigationResponse<RankedResult> response = composer(callbacks)
                .search("anything", null, null, controls(), otherParameters, false, false, false);

        assertThat(response.diagnostics()).contains(SearchDiagnosticCodes.CURSOR_PARAMETER_MISMATCH);
        assertThat(response.data()).hasSize(2);
    }

    @Test
    void aMatchingCursorPaginatesFromItsOffsetWithoutAnyWarning() {
        FakeCallbacks callbacks = new FakeCallbacks();
        callbacks.candidates = ignored -> rows("java.class:A", "java.class:B", "java.class:C");
        // The composer suppresses the no-effect controls in the fingerprint, so mint the cursor with the
        // same suppression the served page will compute — subjectSeed/memberSeed off, placement unset.
        RetrievalControls asServed = controls().withSubjectSeed(false).withMemberSeed(false)
                .withAppendixPlacement(null).withTieBreak(null);
        String page2 = SearchCursorCodec.encode(new SearchCursor(SearchCursor.CURRENT_VERSION, GENERATION,
                SearchCursorCodec.fingerprint("anything", null, null, asServed), 2));

        AgentNavigationResponse<RankedResult> response = composer(callbacks)
                .search("anything", null, null, controls(), page2, false, false, false);

        assertThat(response.diagnostics()).doesNotContain(SearchDiagnosticCodes.INVALID_CURSOR,
                SearchDiagnosticCodes.STALE_CURSOR, SearchDiagnosticCodes.CURSOR_PARAMETER_MISMATCH);
        assertThat(response.data()).extracting(RankedResult::artifactId).containsExactly("java.class:C");
        assertThat(response.pageInfo().total()).isEqualTo(3);
    }

    // ── the parse-boundary flags (features 091a / 289) ────────────────────────────────────────────

    @Test
    void eachParseBoundaryFlagSurfacesItsOwnCodeExactlyOnce() {
        FakeCallbacks callbacks = new FakeCallbacks();
        callbacks.candidates = ignored -> rows("java.class:A");

        AgentNavigationResponse<RankedResult> response = composer(callbacks)
                .search("anything", null, null, controls(), null, true, true, true);

        assertThat(response.diagnostics()).containsExactly(
                SearchDiagnosticCodes.INVALID_TEST_SCOPE,
                SearchDiagnosticCodes.INVALID_MIN_CONFIDENCE,
                SearchDiagnosticCodes.INVALID_PHASE);
    }

    // ── the post-cap read-time filters (feature 289) ──────────────────────────────────────────────

    @Test
    void aMinConfidenceFloorRemovesRowsAndReRanksTheSurvivorsContiguously() {
        FakeCallbacks callbacks = new FakeCallbacks();
        List<RankedResult> mixed = new ArrayList<>(rows("java.class:A"));
        mixed.add(new RankedResult("java.class:B", "java.class:B", "B", "", MatchPhase.EXACT, 2, 0.4,
                List.of("name"), "src/main/java/B.java", false, "weak match", Confidence.HEURISTIC,
                List.of(), "java.class", null, null, null, null, null));
        mixed.add(new RankedResult("java.class:C", "java.class:C", "C", "", MatchPhase.EXACT, 3, 1.0,
                List.of("name"), "src/main/java/C.java", false, "exact match", Confidence.EXACT,
                List.of(), "java.class", null, null, null, null, null));
        callbacks.candidates = ignored -> mixed;

        AgentNavigationResponse<RankedResult> response =
                search(composer(callbacks), "anything", null, controls().withMinConfidence(Confidence.EXACT));

        assertThat(response.data()).extracting(RankedResult::artifactId)
                .containsExactly("java.class:A", "java.class:C");
        assertThat(response.data()).extracting(RankedResult::rank)
                .as("survivor ranks must stay dense so cursor offsets index the served list")
                .containsExactly(1, 2);
        assertThat(response.pageInfo().total()).isEqualTo(2);
    }

    @Test
    void aPhaseFilterThatRemovesEveryRowYieldsAnHonestEmptyPage() {
        FakeCallbacks callbacks = new FakeCallbacks();
        callbacks.candidates = ignored -> rows("java.class:A", "java.class:B");

        AgentNavigationResponse<RankedResult> response = search(composer(callbacks), "anything", null,
                controls().withPhaseFilter(Set.of(MatchPhase.EXACT)));

        assertThat(response.data()).isEmpty();
        assertThat(response.diagnostics()).containsExactly(NO_RESULTS);
    }

    // ── the graph-expansion gate (feature 280) ────────────────────────────────────────────────────

    @Test
    void graphExpansionReportsSkippedOnBothUnusableSnapshotArms() {
        // Two distinct causes, ONE code: the status vocabulary says the graph does not match the served
        // generation, or the snapshot is absent/unreadable. Both must pass the lexical block through
        // untouched — the byte-identity claim for expansion-off rests on it.
        FakeCallbacks staleGraph = new FakeCallbacks();
        staleGraph.statusFreshness = "STALE";
        staleGraph.candidates = ignored -> rows("java.class:A");

        FakeCallbacks absentSnapshot = new FakeCallbacks();
        absentSnapshot.statusFreshness = "FRESH"; // resolveActiveSnapshot() still returns null
        absentSnapshot.candidates = ignored -> rows("java.class:A");

        for (FakeCallbacks callbacks : List.of(staleGraph, absentSnapshot)) {
            AgentNavigationResponse<RankedResult> response =
                    search(composer(callbacks), "anything", null, controls().withGraphExpand(true));

            assertThat(response.diagnostics())
                    .containsExactly(SearchDiagnosticCodes.GRAPH_EXPANSION_SKIPPED);
            assertThat(response.data()).extracting(RankedResult::artifactId)
                    .containsExactly("java.class:A");
        }

        // The two arms reach the SAME code by DIFFERENT routes, and the diagnostic alone cannot tell
        // them apart — so assert the route. The gate must consult status()'s FRESH vocabulary BEFORE
        // touching the snapshot store: a stale graph is never even asked for. Without this the gate
        // could be switched to read the raw freshness field and nothing in the suite would fail.
        // (Final review, I3.)
        assertThat(staleGraph.snapshotResolutions)
                .as("a graph that does not match the served generation must not be loaded at all")
                .isZero();
        assertThat(absentSnapshot.snapshotResolutions)
                .as("a FRESH status must reach the snapshot store, and find nothing there")
                .isEqualTo(1);
    }

    // ── the composer is reusable: the facade holds ONE lazily-built instance ──────────────────────

    @Test
    void oneComposerInstanceServesSuccessiveRequestsWithoutLeakingStateBetweenThem() {
        // RetrievalService caches a single composer in a lazy field, so anything the composer retained
        // across calls would corrupt the NEXT agent's page. Two requests differing in every branch the
        // body latches (filters, page size, parse-boundary flags) must each be classified on their own.
        FakeCallbacks callbacks = new FakeCallbacks();
        callbacks.candidates = c -> c.queryFilters().kindFilter().isEmpty()
                ? rows("java.class:A", "java.class:B") : List.of();
        AgentSearchReadModel model = composer(callbacks);

        AgentNavigationResponse<RankedResult> first =
                model.search("anything", null, null, controls(), null, true, false, false);
        AgentNavigationResponse<RankedResult> second = model.search("anything", null, null,
                controls().withQueryFilters(new QueryFilters(Set.of("java.method"), Set.of(), Set.of(),
                        Set.of(), TestScope.ANY, Set.of())), null, false, false, false);
        AgentNavigationResponse<RankedResult> third =
                model.search("anything", null, null, controls(), null, false, false, false);

        assertThat(first.diagnostics()).containsExactly(SearchDiagnosticCodes.INVALID_TEST_SCOPE);
        assertThat(second.data()).isEmpty();
        assertThat(second.diagnostics()).containsExactly(NO_RESULTS);
        assertThat(third.data()).hasSize(2);
        assertThat(third.diagnostics())
                .as("neither the earlier parse-boundary flag nor the earlier empty page may carry over")
                .isEmpty();
    }

    @Test
    void theFacadeCachesTheComposerInAVolatileFieldSoFirstUseCannotPublishItUnsafely() throws Exception {
        // The diff gate asked for a two-thread first-call smoke to lock this fix. A thread race is the
        // wrong instrument: unsafe publication is essentially unobservable on x86, so such a test passes
        // whether or not the fix is present — it would assert nothing while looking like a guard. The
        // property actually being fixed is a modifier, and a modifier can be asserted exactly.
        Field cached = RetrievalService.class.getDeclaredField("agentSearchReadModel");

        assertThat(Modifier.isVolatile(cached.getModifiers()))
                .as("the lazily-published composer reference must be volatile")
                .isTrue();
    }

    // ── refinement hints (feature 052 / 083) ──────────────────────────────────────────────────────

    @Test
    void theKindFilterHintNamesTheDominantKindOnlyWhenNoKindFilterIsSet() {
        FakeCallbacks callbacks = new FakeCallbacks();
        callbacks.candidates = ignored ->
                rows("java.class:A", "java.method:m1", "java.method:m2");

        AgentNavigationResponse<RankedResult> withoutFilter =
                search(composer(callbacks), "anything", null, controls());

        assertThat(hintCodes(withoutFilter)).contains(SearchDiagnosticCodes.KIND_FILTER_SUGGESTED);
        RefinementHint hint = withoutFilter.refinementHints().stream()
                .filter(h -> h.reason().equals(SearchDiagnosticCodes.KIND_FILTER_SUGGESTED))
                .findFirst().orElseThrow();
        assertThat(hint.suggestedPatch()).containsEntry("kind", "java.method");

        FakeCallbacks filteredCallbacks = new FakeCallbacks();
        filteredCallbacks.candidates = callbacks.candidates;
        AgentNavigationResponse<RankedResult> withFilter =
                search(composer(filteredCallbacks), "anything", "java.method", controls());

        assertThat(hintCodes(withFilter))
                .as("the agent already narrowed by kind; suggesting a kind again is noise")
                .doesNotContain(SearchDiagnosticCodes.KIND_FILTER_SUGGESTED);
    }

    @Test
    void aPageWithMoreBehindItCarriesTheContinuationHintAndACursor() {
        FakeCallbacks callbacks = new FakeCallbacks();
        callbacks.candidates = ignored -> rows("java.class:A", "java.class:B", "java.class:C");

        AgentNavigationResponse<RankedResult> response =
                search(composer(callbacks), "anything", null, controls(2, 32768));

        assertThat(response.data()).hasSize(2);
        assertThat(response.pageInfo().hasMore()).isTrue();
        assertThat(response.pageInfo().cursor()).isNotBlank();
        assertThat(hintCodes(response)).contains(SearchDiagnosticCodes.TOO_MANY_RESULTS);
    }

    // ── feature 369: the grounding signal, on the composer itself ────────────────────────────────

    @Test
    void theGroundingSignalIsABSENTWhenNoProjectIsINDEXED() {
        // Final-review finding 2, and it was a live defect. `responseGeneration == null` is the
        // no-project-bound state; `identifierPresent` answers false for EVERY token there (the
        // `!indexPresent()` arm), so the existential predicate was satisfied by every distinctive
        // query and the signal fired on all of them — asserting a grounding absence from the absence
        // of an INDEX, the one state in which it has examined nothing. The measured FA = 0/400 says
        // nothing about it: D-else refuses any run whose freshness is not CURRENT, so this state was
        // excluded from the measured population by construction.
        FakeCallbacks callbacks = new FakeCallbacks();
        callbacks.responseGeneration = null;
        callbacks.candidates = ignored -> List.of();

        AgentNavigationResponse<RankedResult> response =
                search(composer(callbacks), "PharmacyDispenseService callers", null, controls());

        assertThat(response.queryGrounding())
                .as("no bound index is a SILENCE, never a grounding claim")
                .isNull();
        assertThat(response.generationId())
                .as("and the placeholder every other key carries is unchanged")
                .isEqualTo("not-indexed");
    }

    @Test
    void theGroundingSignalNAMESTheServedGenerationAndTheTokensItExamined() {
        // The positive polarity on the composer path, against a vocabulary that grounds nothing.
        FakeCallbacks callbacks = new FakeCallbacks();
        callbacks.candidates = ignored -> List.of();

        AgentNavigationResponse<RankedResult> response =
                search(composer(callbacks), "PharmacyDispenseService callers", null, controls());

        assertThat(response.queryGrounding()).isNotNull();
        assertThat(response.queryGrounding().generationId())
                .as("FR-002: every sentence this key licenses is about ONE named generation")
                .isEqualTo(GENERATION);
        assertThat(response.queryGrounding().checkedTokens())
                .containsExactly("pharmacydispenseservice", "pharmacy", "dispense", "service",
                        "callers");
    }

    @Test
    void oneRESOLVINGTokenSilencesTheSignalAndTheVocabularySeamIsWhatSaysSo() {
        // The `vocabulary()` seam had no overriding cell, so every cell in this class emitted the key
        // for the same reason (an empty vocabulary) and the existential half of the predicate was
        // never exercised here. It is now: `service` resolves, so the signal is silent on a query
        // whose SUBJECT is entirely absent — which is exactly the P3 mechanism the evidence pack
        // publishes, reproduced at the composer.
        FakeCallbacks callbacks = new FakeCallbacks();
        callbacks.vocabulary = List.of(QueryGroundingFixtures.type("Service", "org.openmrs.api"));
        callbacks.candidates = ignored -> List.of();

        AgentNavigationResponse<RankedResult> response =
                search(composer(callbacks), "PharmacyDispenseService callers", null, controls());

        assertThat(response.queryGrounding())
                .as("EXISTENTIAL: one resolving token is enough, and `service` is that token")
                .isNull();
    }

    // ── Feature 507 Amendment A1.1: the name arm's resolver answer must be about this page ─────────────────

    private static ResolveSymbolOutcome none(String generation, String code) {
        return ResolveSymbolOutcome.none(generation, null, List.of(new Diagnostic(code, DiagnosticSeverity.INFO,
                "fake", List.of(), null, List.of(), "fake", generation, "core-runtime", java.util.Map.of())));
    }

    /** A query 369 cannot ground (its constituent {@code ledger} is an indexed name), on an empty page. */
    private static AgentNavigationResponse<RankedResult> armQuery(ResolveSymbolOutcome answer) {
        FakeCallbacks callbacks = new FakeCallbacks();
        callbacks.vocabulary = List.of(QueryGroundingFixtures.type("Ledger", "com.acme"));
        callbacks.candidates = ignored -> List.of();
        callbacks.resolver = request -> answer;
        return search(composer(callbacks), "AcmeLedgerV9q", null, controls());
    }

    @Test
    void theNameArmFiresOnlyOnANoMatchFromTheServedGeneration() {
        String noMatch = io.effective.retrieval.core.runtime.service.resolve.ResolveDiagnosticCodes.NO_MATCH;
        String unavailable =
                io.effective.retrieval.core.runtime.service.resolve.ResolveDiagnosticCodes.INDEX_UNAVAILABLE;
        AgentNavigationResponse<RankedResult> fired = armQuery(none(GENERATION, noMatch));
        assertThat(fired.queryGrounding()).as("369 is silent; only the arm can mark this").isNull();
        assertThat(hintCodes(fired)).as("control: the arm fires").endsWith(SearchDiagnosticCodes.NO_EXACT_MATCH);
        assertThat(hintCodes(armQuery(none("gen-swapped", noMatch))))
                .as("a no_match from another generation claims nothing about this page")
                .doesNotContain(SearchDiagnosticCodes.NO_EXACT_MATCH);
        assertThat(hintCodes(armQuery(none(GENERATION, unavailable))))
                .as("a NONE that is not a checked absence claims nothing")
                .doesNotContain(SearchDiagnosticCodes.NO_EXACT_MATCH);
    }

    @Test
    void theNameArmTakesOnlyNamesTheResolverReadsAsTyped() {
        for (String name : List.of("SubmitOrderAction", "com.acme.order.SubmitOrderAction", "ACME_ORDERS_V2",
                "SubmitOrderAction.Inner", "SubmitOrderAction#cancelV2", "SubmitOrderAction#cancel(String,int[])",
                "com.acme.Box#put(java.util.List<T>)", "orderExportV2Action")) {
            assertThat(AgentSearchReadModel.identifierShaped(name)).as(name).isTrue();
        }
        for (String name : List.of("src/main/java/com/acme/order/SubmitOrderAction.java", "/acme/order/submit",
                "java.class:com.acme.order.SubmitOrderAction", "SubmitOrderAction::execute", "@AcmeAudited",
                "SubmitOrderAction.execute()", "SubmitOrderAction#execute(", "SubmitOrderAction#a.b",
                "SubmitOrderAction#", "#execute", ".SubmitOrderAction", "com..acme", "9Lives", "a-b",
                "SubmitOrderAction##execute", "SubmitOrderAction$Inner", "SubmitOrderAction#lambda$run$0")) {
            assertThat(AgentSearchReadModel.identifierShaped(name)).as(name).isFalse();
        }
    }
}
