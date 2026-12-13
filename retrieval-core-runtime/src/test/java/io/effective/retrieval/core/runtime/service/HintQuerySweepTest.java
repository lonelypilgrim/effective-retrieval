package io.effective.retrieval.core.runtime.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

import io.effective.retrieval.core.api.model.AgentNavigationResponse;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.DetailLevel;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.GenerationFreshnessState;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.MatchPhase;
import io.effective.retrieval.core.api.model.QueryFilters;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.RefinementHint;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.api.model.RetrievalStatus;
import io.effective.retrieval.core.api.model.SearchDiagnosticCodes;
import io.effective.retrieval.core.runtime.service.resolve.ResolveSymbolOutcome;
import io.effective.retrieval.core.runtime.service.resolve.ResolveSymbolRequest;
import io.effective.retrieval.core.runtime.service.resolve.ResolvedRef;
import io.effective.retrieval.core.runtime.service.search.AppendixPlacements;
import io.effective.retrieval.core.runtime.service.search.AppendixWindows;
import io.effective.retrieval.core.runtime.service.search.TieBreakRules;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;

/**
 * Feature 390 (FR-002, FR-010, FR-011/011a, FR-014, SC-007, TQ-006/TQ-007) — the guard-off sweep.
 *
 * <p>Drives {@link AgentSearchReadModel#search} directly. That entry is guard-off BY CONSTRUCTION:
 * feature 384's {@code VerboseQueryGuard} runs in {@code RetrievalService} before the read model, so
 * the raw query reaches these producer sites exactly as {@code queryMode=verbatim} delivers it. No
 * {@code queryMode} needs setting here, and none is.
 *
 * <p><b>Non-vacuity (plan-gate I2, pre-impl gate I2).</b> Every sweep point runs with recall floor,
 * subject seed and member seed ON and callbacks stubbed so the three producer sites actually fire —
 * a sweep on which the sites are absent proves nothing, which is how feature 386's sweep was vacuous
 * on this very path. Each case asserts the sites are present before asserting anything about bytes.
 *
 * <p><b>What is exact and what is bounded (plan-gate I4).</b> Byte identity is asserted only where
 * the issued term list is identical across lengths: the fixed-vocabulary sweep and the single
 * oversized token. The growing-vocabulary sweep cannot be byte-identical under FR-011a (its omitted
 * count grows), so it asserts the retained-term bytes are constant and the count is monotone.
 *
 * <p>Cases (a)–(f) were run at HEAD before the producer change and recorded RED in
 * {@code specs/390-verbatim-envelope-echo-bound/measurement/red-at-head.md} (TQ-006). Cases (i), (j) and
 * (k) were added AFTER the producer change, from findings the first post-change runs and the final
 * reviews produced; their red-at-HEAD status is argued in that file's addendum, not observed.
 */
class HintQuerySweepTest {

    private static final String GEN = "gen-390";
    private static final String SUBJECT_ID = "java.class:Orchestrator";
    private static final List<String> AFFECTED = List.of(
            SearchDiagnosticCodes.BM25_RECALL_FLOOR_APPLIED,
            SearchDiagnosticCodes.SUBJECT_SEED_APPLIED,
            SearchDiagnosticCodes.SUBJECT_SEED_NO_SUBJECT,
            SearchDiagnosticCodes.MEMBER_SEED_APPLIED,
            SearchDiagnosticCodes.MEMBER_SEED_NOT_APPLIED);
    private static final String PLACEHOLDER = "<your original query>";
    private static final int HINT_TERM_BUDGET = 256;

    /**
     * Twenty words that never appear in the fixture rows' names, so the BM25 rows stay unsupported
     * (dropped, then floored) — and the subject token first, so {@code subject_seed.applied} fires.
     */
    private static final String FIXED_VOCAB = "Orchestrator noclassdeffounderror configuration jmeter "
            + "modcluster undertow deployment cluster session replication failover balancer worker "
            + "thread pool timeout retry backoff logging shutdown";

    // ------------------------------------------------------------------ (a) fixed vocabulary

    @Test
    void fixedVocabularySweepLeavesTheAffectedPayloadsByteIdentical() {
        Map<Integer, byte[]> perLength = new TreeMap<>();
        for (int target : List.of(500, 2_000, 20_000, 200_000)) {
            String query = repeatTo(FIXED_VOCAB, target);
            AgentNavigationResponse<RankedResult> response = sweep(query, controls());
            assertAllSitesFire(response, target);
            perLength.put(target, affectedPayloadBytes(response));
        }
        byte[] first = perLength.get(500);
        for (Map.Entry<Integer, byte[]> e : perLength.entrySet()) {
            assertThat(e.getValue())
                    .as("SC-007: affected payload bytes at %d code points must equal those at 500", e.getKey())
                    .isEqualTo(first);
        }
        // The raw query never reaches a payload: two ADJACENT vocabulary words separated by a space can
        // only come from the query text -- queryTerms lists tokens separated by ", ".
        assertThat(new String(first, StandardCharsets.UTF_8)).doesNotContain("noclassdeffounderror configuration");
    }

    // ------------------------------------------------------------------ (j) whole envelope, real clamp

    @Test
    void theWholeSerializedEnvelopeIsFlatInQueryLengthAtTheGatewayBudget() {
        // Diff-gate I1: SC-003 / US2 ask for TOTAL envelope bytes, not only the five payloads, and at
        // the gateway's real clamp (65,536) so envelope_too_large would be observable. The canonical
        // renderer covers every envelope field including expectedEffect and every other hint.
        RetrievalControls clamped = new RetrievalControls(0.0, 20, 65_536, 8, 8, 200, true, Set.of(), Set.of(),
                DetailLevel.STANDARD, QueryFilters.empty(), false, false)
                .withRecallFloor(true).withSubjectSeed(true).withMemberSeed(true);
        Map<Integer, byte[]> perLength = new TreeMap<>();
        for (int target : List.of(500, 20_000, 200_000)) {
            AgentNavigationResponse<RankedResult> response = sweep(repeatTo(FIXED_VOCAB, target), clamped);
            assertAllSitesFire(response, target);
            assertThat(response.data()).as("rows survive at %d cp under the real clamp", target).isNotEmpty();
            perLength.put(target, SearchEnvelopeByteIdentityTest.canonical(response).getBytes(StandardCharsets.UTF_8));
        }
        byte[] first = perLength.get(500);
        perLength.forEach((len, bytes) -> assertThat(bytes)
                .as("whole canonical envelope at %d cp equals the one at 500 cp", len).isEqualTo(first));
    }

    // ------------------------------------------------------------------ (d) maxResults = 1

    @Test
    void fixedVocabularySweepAtMaxResultsOneIsAlsoByteIdentical() {
        RetrievalControls one = controls().withMaxResults(1);
        byte[] at500 = affectedPayloadBytes(sweep(repeatTo(FIXED_VOCAB, 500), one));
        byte[] at200k = affectedPayloadBytes(sweep(repeatTo(FIXED_VOCAB, 200_000), one));
        assertThat(at200k).isEqualTo(at500);
    }

    // ------------------------------------------------------------------ (b) single oversized token

    @Test
    void aSingleTokenOfTwoHundredThousandCodePointsReturnsRowsAndAPlaceholder() {
        // No whitespace at all: the issued list is ONE term whose wire cost exceeds the budget, so a
        // term-count cap would have carried it whole — this is the case the spec gate named.
        String token = "Orchestrator" + "b".repeat(208_007 - "Orchestrator".length());
        AgentNavigationResponse<RankedResult> response = sweep(token, controls());

        assertThat(response.data()).as("rows must survive").isNotEmpty();
        assertSiteFamiliesPresent(response);
        for (RefinementHint hint : affectedHints(response)) {
            Map<String, Object> patch = hint.suggestedPatch();
            assertThat(patch).as(hint.reason()).containsEntry("query", PLACEHOLDER)
                    .doesNotContainKey("queryTerms")
                    .containsEntry("queryTermsOmitted", 1);
        }
        // The second carrier the census missed: subject_seed.no_subject records each subject-shaped
        // token it could not resolve as skips[].tokenSurface. A single giant token must NOT ride
        // along whole -- it is omitted from the list and counted, so the payload stays bounded.
        Map<String, Object> noSubject = hintByReason(response, SearchDiagnosticCodes.SUBJECT_SEED_NO_SUBJECT).suggestedPatch();
        assertThat(noSubject).containsEntry("skips", List.of()).containsEntry("skipsOmitted", 1);
        assertThat(String.valueOf(noSubject).length()).isLessThan(400);
        byte[] at208k = affectedPayloadBytes(response);
        byte[] at1k = affectedPayloadBytes(sweep("Orchestrator" + "b".repeat(1_000), controls()));
        assertThat(at208k).as("fragment bytes are identical at 1,012 and 208,007 code points").isEqualTo(at1k);
    }

    // ------------------------------------------------------------------ (c) growing vocabulary

    @Test
    void growingVocabularySweepIsBoundedNotIdentical() {
        Integer previousOmitted = null;
        byte[] previousRetained = null;
        for (int words : List.of(50, 500, 5_000)) {
            AgentNavigationResponse<RankedResult> response = sweep(distinctWords(words), controls());
            assertAllSitesFire(response, words);
            RefinementHint hint = hintByReason(response, SearchDiagnosticCodes.SUBJECT_SEED_APPLIED);
            Map<String, Object> patch = hint.suggestedPatch();
            assertThat(patch).doesNotContainKey("query");
            @SuppressWarnings("unchecked")
            List<String> terms = (List<String>) patch.get("queryTerms");
            int omitted = (Integer) patch.get("queryTermsOmitted");
            byte[] retained = String.join(",", terms).getBytes(StandardCharsets.UTF_8);
            assertThat(retained.length).as("retained-term bytes stay under the budget").isLessThanOrEqualTo(HINT_TERM_BUDGET);
            assertThat(omitted).as("omitted count reconciles exactly (FR-004)")
                    .isEqualTo(issuedCount(distinctWords(words)) - terms.size());
            if (previousRetained != null) {
                assertThat(retained).as("the retained prefix does not change as the vocabulary grows").isEqualTo(previousRetained);
                assertThat(omitted).isGreaterThan(previousOmitted);
            }
            // Fresh-Opus I1: search.query_expanded's two-key payload was a Map.of, whose iteration order is
            // salted per JVM; the wire contract is insertion order, so pin it where the two keys coexist.
            response.refinementHints().stream()
                    .filter(h -> SearchDiagnosticCodes.QUERY_EXPANDED.equals(h.reason()))
                    .map(RefinementHint::suggestedPatch)
                    .filter(patch2 -> patch2.containsKey("omittedCount"))
                    .findFirst()
                    .ifPresent(patch2 -> assertThat(new ArrayList<>(patch2.keySet()))
                            .containsExactly("querySearched", "omittedCount"));

            previousRetained = retained;
            previousOmitted = omitted;
        }
    }

    // ------------------------------------------------------------------ (e) empty issued list

    @Test
    void anEmptyIssuedListYieldsExactlyThePlaceholderAndNothingElse() {
        SweepCallbacks callbacks = callbacks();
        callbacks.emptyIssued = true;
        AgentNavigationResponse<RankedResult> response = composer(callbacks)
                .search("Orchestrator zzz", null, null, controls(), null, false, false, false);
        assertSiteFamiliesPresent(response);
        for (RefinementHint hint : affectedHints(response)) {
            Map<String, Object> patch = hint.suggestedPatch();
            assertThat(patch).as(hint.reason()).containsEntry("query", PLACEHOLDER)
                    .doesNotContainKey("queryTerms")
                    .doesNotContainKey("queryTermsOmitted");
            assertThat(patch).as("FR-014: never empty").isNotEmpty();
        }
    }

    // ------------------------------------------------------------------ (h) all terms over budget

    @Test
    void everyTermOverBudgetYieldsPlaceholderWithTheWholeListCounted() {
        // Two tokens each larger than the budget FIRST, so the prefix fit retains nothing; the subject
        // token last keeps subject_seed.applied firing (the resolver reads every token, not a prefix).
        String giantsFirst = "x".repeat(300) + " " + "y".repeat(300) + " Orchestrator";
        AgentNavigationResponse<RankedResult> response = sweep(giantsFirst, controls());
        assertSiteFamiliesPresent(response);
        for (RefinementHint hint : affectedHints(response)) {
            Map<String, Object> patch = hint.suggestedPatch();
            assertThat(patch).as(hint.reason()).containsEntry("query", PLACEHOLDER)
                    .doesNotContainKey("queryTerms")
                    .containsEntry("queryTermsOmitted", issuedCount(giantsFirst));
        }
    }

    // ------------------------------------------------------------------ (i) many subject-shaped tokens

    @Test
    void thousandsOfSmallUnresolvedSubjectTokensDoNotRebuildTheQueryInsideSkips() {
        // The carrier the per-entry bound missed: a real report yields thousands of capitalised,
        // identifier-shaped words; each skip entry is tiny, the LIST is a second copy of the query.
        for (int n : List.of(50, 2_000, 20_000)) {
            StringBuilder q = new StringBuilder("Orchestrator");
            for (int i = 0; i < n; i++) {
                q.append(" Tok").append(String.format(Locale.ROOT, "%05d", i)).append("Xyz");
            }
            AgentNavigationResponse<RankedResult> response = sweep(q.toString(), controls());
            assertAllSitesFire(response, n);
            Map<String, Object> patch = hintByReason(response, SearchDiagnosticCodes.SUBJECT_SEED_APPLIED).suggestedPatch();
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> skips = (List<Map<String, Object>>) patch.get("skips");
            int omitted = patch.containsKey("skipsOmitted") ? (Integer) patch.get("skipsOmitted") : 0;
            String skipsText = new TreeMap<>(Map.of("skips", skips)).toString();
            assertThat(skipsText.getBytes(StandardCharsets.UTF_8).length)
                    .as("skips bytes at n=%d stay under budget + framing", n).isLessThan(HINT_TERM_BUDGET + 64);
            assertThat(skips.size() + omitted).as("listed + omitted = every unresolved token").isEqualTo(n);
            assertThat(String.valueOf(patch).length()).as("whole payload bounded at n=%d", n).isLessThan(1_200);
        }
    }

    // ------------------------------------------------------------------ (k) empty page

    @Test
    void anEmptyPageStillNamesTheIssuedTermsRatherThanClaimingTheQueryWasTooLong() {
        // Fresh-Opus optional: 386 skips the issued-term derivation on an empty page, so a naive hoist
        // would emit the placeholder for a two-word query -- a small informativeness regression.
        SweepCallbacks callbacks = callbacks();
        callbacks.candidateCount = 0;
        AgentNavigationResponse<RankedResult> response = composer(callbacks)
                .search("Orchestrator zzz", null, null, controls(), null, false, false, false);
        assertThat(response.data()).isEmpty();
        Map<String, Object> patch = hintByReason(response, SearchDiagnosticCodes.SUBJECT_SEED_APPLIED).suggestedPatch();
        assertThat(patch).containsEntry("queryTerms", List.of("orchestrator", "zzz")).doesNotContainKey("query");
        assertThat(callbacks.issuedCalls).as("still exactly one derivation").isEqualTo(1);
    }

    // ------------------------------------------------------------------ (l) clipped expansion key order

    @Test
    void aClippedExpansionPayloadKeepsInsertionOrderOnTheWire() {
        // Fresh-Opus I1: search.query_expanded's two-key payload was a Map.of (salted per JVM). The hint
        // fires only when the issued set differs from the whitespace split, so this fake adds one
        // constituent per word; 2,000 words then clip against 386's 1,024-byte budget.
        SweepCallbacks callbacks = callbacks();
        callbacks.extraConstituents = true;
        AgentNavigationResponse<RankedResult> response = composer(callbacks)
                .search(distinctWords(2_000), null, null, controls(), null, false, false, false);
        Map<String, Object> expanded = hintByReason(response, SearchDiagnosticCodes.QUERY_EXPANDED).suggestedPatch();
        assertThat(expanded).containsKey("omittedCount");
        assertThat(new ArrayList<>(expanded.keySet())).containsExactly("querySearched", "omittedCount");
    }

    // ------------------------------------------------------------------ (f) one derivation per search

    @Test
    void theIssuedTermListIsDerivedExactlyOncePerSearch() {
        SweepCallbacks callbacks = callbacks();
        composer(callbacks).search(repeatTo(FIXED_VOCAB, 2_000), null, null, controls(), null, false, false, false);
        assertThat(callbacks.issuedCalls).as("386's ONE-list principle: no second analyzer pass").isEqualTo(1);
    }

    // ------------------------------------------------------------------ FR-005 non-regression (T021)

    @Test
    void theFollowUpEchoStaysAllOrNothingAfterTheHoist() {
        // hasMore must be true: 40 candidates, maxResults 5. A 4,000-cp query exceeds the echo budget, so
        // followupQuery falls back to the placeholder as a whole, never to a prefix of the query.
        SweepCallbacks callbacks = callbacks();
        callbacks.candidateCount = 40;
        String query = repeatTo(FIXED_VOCAB, 4_000);
        AgentNavigationResponse<RankedResult> response = composer(callbacks)
                .search(query, null, null, controls().withMaxResults(5), null, false, false, false);
        assertThat(response.continuation()).isNotNull();
        assertThat(response.continuation().hasMore()).isTrue();
        assertThat(response.continuation().followupQuery()).contains("'" + PLACEHOLDER + "'")
                .doesNotContain("noclassdeffounderror");
        assertThat(response.continuation().omittedQueryCharacters()).isEqualTo(query.codePointCount(0, query.length()));
    }

    // ------------------------------------------------------------------ helpers

    private static AgentNavigationResponse<RankedResult> sweep(String query, RetrievalControls controls) {
        AgentNavigationResponse<RankedResult> response = composer(callbacks())
                .search(query, null, null, controls, null, false, false, false);
        assertThatCode(() -> affectedPayloadBytes(response)).doesNotThrowAnyException();
        return response;
    }

    private static void assertAllSitesFire(AgentNavigationResponse<RankedResult> response, int at) {
        List<String> reasons = response.refinementHints().stream().map(RefinementHint::reason).toList();
        assertThat(reasons).as("non-vacuity at %d: recall floor site", at)
                .contains(SearchDiagnosticCodes.BM25_RECALL_FLOOR_APPLIED);
        assertThat(reasons).as("non-vacuity at %d: subject seed site (applied)", at)
                .contains(SearchDiagnosticCodes.SUBJECT_SEED_APPLIED);
        assertThat(reasons).as("non-vacuity at %d: member seed site", at)
                .containsAnyOf(SearchDiagnosticCodes.MEMBER_SEED_APPLIED, SearchDiagnosticCodes.MEMBER_SEED_NOT_APPLIED);
    }

    /** Weaker form for queries whose subject token cannot resolve (single giant token, no-subject). */
    private static void assertSiteFamiliesPresent(AgentNavigationResponse<RankedResult> response) {
        List<String> reasons = response.refinementHints().stream().map(RefinementHint::reason).toList();
        assertThat(reasons).contains(SearchDiagnosticCodes.BM25_RECALL_FLOOR_APPLIED);
        assertThat(reasons).containsAnyOf(SearchDiagnosticCodes.SUBJECT_SEED_APPLIED, SearchDiagnosticCodes.SUBJECT_SEED_NO_SUBJECT);
        assertThat(reasons).containsAnyOf(SearchDiagnosticCodes.MEMBER_SEED_APPLIED, SearchDiagnosticCodes.MEMBER_SEED_NOT_APPLIED);
    }

    private static List<RefinementHint> affectedHints(AgentNavigationResponse<RankedResult> response) {
        return response.refinementHints().stream().filter(h -> AFFECTED.contains(h.reason())).toList();
    }

    private static RefinementHint hintByReason(AgentNavigationResponse<RankedResult> response, String reason) {
        return response.refinementHints().stream().filter(h -> reason.equals(h.reason())).findFirst()
                .orElseThrow(() -> new AssertionError("hint " + reason + " did not fire"));
    }

    /** The bytes the three affected sites contribute: reason + key-sorted payload, in hint order. */
    private static byte[] affectedPayloadBytes(AgentNavigationResponse<RankedResult> response) {
        StringBuilder sb = new StringBuilder();
        for (RefinementHint hint : affectedHints(response)) {
            sb.append(hint.reason()).append('=').append(new TreeMap<>(hint.suggestedPatch())).append('\n');
        }
        return sb.toString().getBytes(StandardCharsets.UTF_8);
    }

    /** Repeats WHOLE vocabulary blocks until at least {@code codePoints} — never cuts inside a word,
     *  so every length issues exactly the same de-duplicated term list (the sweep's premise). */
    private static String repeatTo(String vocab, int codePoints) {
        StringBuilder sb = new StringBuilder(codePoints + vocab.length());
        while (sb.length() < codePoints) {
            sb.append(vocab).append(' ');
        }
        return sb.toString().trim();
    }

    private static String distinctWords(int n) {
        StringBuilder sb = new StringBuilder("Orchestrator");
        for (int i = 0; i < n; i++) {
            sb.append(" w").append(String.format(Locale.ROOT, "%05d", i));
        }
        return sb.toString();
    }

    private static int issuedCount(String query) {
        return callbacks().issuedQueryTokens(query).size();
    }

    private static AgentSearchReadModel composer(SweepCallbacks callbacks) {
        return new AgentSearchReadModel(null, AppendixPlacements.shipped(), TieBreakRules.shipped(),
                AppendixWindows.shipped(), callbacks);
    }

    /** Recall floor, subject seed and member seed ON; fuzzy OFF so unsupported BM25 rows are dropped. */
    private static RetrievalControls controls() {
        return new RetrievalControls(0.0, 20, 1 << 20, 8, 8, 200, true, Set.of(), Set.of(),
                DetailLevel.STANDARD, QueryFilters.empty(), false, false)
                .withRecallFloor(true).withSubjectSeed(true).withMemberSeed(true);
    }

    private static SweepCallbacks callbacks() {
        return new SweepCallbacks();
    }

    /**
     * BM25-only rows of a suppressible kind whose names share no token with the query: dropped by the
     * suppression policy, then floored back because recallFloor is on — which is what makes
     * {@code bm25.recall_floor.applied} fire at the read-model level.
     */
    private static List<RankedResult> unsupportedBm25Rows(int count) {
        List<RankedResult> rows = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            String id = "java.method:com.acme.security.AccessGuard#authorizeUser" + i + "()";
            rows.add(new RankedResult(id, id, "authorizeUser" + i, "com.acme.security.AccessGuard#authorizeUser" + i,
                    MatchPhase.BM25, i + 1, 0.5, List.of("text"), "src/main/java/AccessGuard.java", false,
                    "bm25 match", Confidence.INFERRED, List.of(), "java.method", null, null, null, null, null));
        }
        return rows;
    }

    private static final class SweepCallbacks implements AgentSearchReadModel.ServiceCallbacks {
        boolean emptyIssued = false;
        boolean extraConstituents = false;
        int candidateCount = 3;
        int issuedCalls = 0;

        @Override
        public QueryFilters mergeKindFilter(String positionalKindFilter, QueryFilters filters) {
            return filters;
        }

        @Override
        public GraphSnapshot resolveActiveSnapshot() {
            return null; // member_seed.not_applied (snapshot_unavailable) — the SITE still fires
        }

        @Override
        public List<RankedResult> searchArtifactCandidates(String query, String kindFilter, String moduleFilter,
                RetrievalControls controls) {
            return unsupportedBm25Rows(candidateCount);
        }

        @Override
        public java.util.Map<String, String> literalTexts(java.util.Collection<String> artifactIds) {
            return java.util.Map.of(); // feature 472: no index behind this double
        }

        @Override
        public RetrievalStatus status() {
            return new RetrievalStatus(GEN, GEN, "CURRENT", List.of());
        }

        @Override
        public ResolveSymbolOutcome resolveSymbol(ResolveSymbolRequest request) {
            if ("Orchestrator".equals(request.name())) {
                return ResolveSymbolOutcome.unique(new ResolvedRef(SUBJECT_ID, "java.class", "Orchestrator",
                        "com.example.Orchestrator", Confidence.EXACT, List.of(), "src/Orchestrator.java", 1),
                        GEN, GenerationFreshnessState.CURRENT, List.of());
            }
            return ResolveSymbolOutcome.none(GEN, GenerationFreshnessState.CURRENT, List.of());
        }

        @Override
        public int serializedBytes(List<RankedResult> ranked) {
            return ranked.size() * 200;
        }

        @Override
        public Optional<AgentNavigationResponse<RankedResult>> legacyTableFastPath(String query, String kindFilter,
                String moduleFilter, RetrievalControls effective, String responseGeneration) {
            return Optional.empty();
        }

        @Override
        public String freshness() {
            return "CURRENT";
        }

        @Override
        public String responseGeneration() {
            return GEN;
        }

        @Override
        public boolean indexUnusable() {
            return false;
        }

        @Override
        public Diagnostic diagnostic(String code, DiagnosticSeverity severity, String message, String generationId) {
            return new Diagnostic(code, severity, message, List.of(), null, List.of(), "remediation",
                    generationId, "core-runtime");
        }

        /** Whitespace split, lowercased, de-duplicated — so a repeated vocabulary issues an IDENTICAL list. */
        @Override
        public List<String> issuedQueryTokens(String query) {
            issuedCalls++;
            if (emptyIssued || query == null || query.isBlank()) {
                return List.of();
            }
            LinkedHashSet<String> issued = new LinkedHashSet<>();
            for (String word : query.trim().split("\\s+")) {
                if (word.length() >= 2) {
                    issued.add(word.toLowerCase(Locale.ROOT));
                    if (extraConstituents) {
                        issued.add(word.toLowerCase(Locale.ROOT) + "_c");
                    }
                }
            }
            return List.copyOf(issued);
        }

        @Override
        public boolean sourceFilePresent(String name) {
            return false; // feature 507: no files behind this double
        }

        @Override
        public boolean identifierPresent(String token) {
            return false;
        }
    }
}
