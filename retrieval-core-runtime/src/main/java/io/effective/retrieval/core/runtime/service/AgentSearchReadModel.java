package io.effective.retrieval.core.runtime.service;

import io.effective.retrieval.core.api.model.AgentNavigationResponse;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.ContinuationMetadata;
import io.effective.retrieval.core.api.model.DetailLevel;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.MatchPhase;
import io.effective.retrieval.core.api.model.PageInfo;
import io.effective.retrieval.core.api.model.QueryFilters;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.QueryGrounding;
import io.effective.retrieval.core.api.model.QueryGuardBounds;
import io.effective.retrieval.core.api.model.RefinementHint;
import io.effective.retrieval.core.api.model.ResponseConfidenceCalculator;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.api.model.RetrievalStatus;
import io.effective.retrieval.core.api.model.SearchCursor;
import io.effective.retrieval.core.api.model.SearchCursorCodec;
import io.effective.retrieval.core.api.model.SearchDiagnosticCodes;
import io.effective.retrieval.core.runtime.index.CoverageVerdictEvaluator;
import io.effective.retrieval.core.runtime.service.search.AdditiveWindow;
import io.effective.retrieval.core.runtime.service.search.AppendixLexicalPromotion;
import io.effective.retrieval.core.runtime.service.search.AppendixPlacementStrategy;
import io.effective.retrieval.core.runtime.service.search.AppendixPlacements;
import io.effective.retrieval.core.runtime.service.search.AppendixWindow;
import io.effective.retrieval.core.runtime.service.search.AppendixWindows;
import io.effective.retrieval.core.runtime.service.search.ReservedWindow;
import io.effective.retrieval.core.runtime.service.search.GraphExpansionReranker;
import io.effective.retrieval.core.runtime.service.search.ReservedBudgetPlacement;
import io.effective.retrieval.core.runtime.service.search.SubjectMemberSeedExpander;
import io.effective.retrieval.core.runtime.service.search.DocSinkPartition;
import io.effective.retrieval.core.runtime.service.search.SubjectAnchorPromotion;
import io.effective.retrieval.core.runtime.service.search.SubjectSeedResolver;
import io.effective.retrieval.core.runtime.service.search.TieBreakRule;
import io.effective.retrieval.core.runtime.service.search.TieBreakRules;
import io.effective.retrieval.core.runtime.service.search.TrailingPlacement;
import io.effective.retrieval.core.runtime.service.resolve.ResolveSymbolOutcome;
import io.effective.retrieval.core.runtime.service.resolve.ResolveSymbolRequest;
import io.effective.retrieval.core.runtime.shaping.EnvelopeEchoBounds;
import io.effective.retrieval.core.runtime.shaping.ResponseEstimator;
import io.effective.retrieval.core.runtime.workflow.RecoveryHintBuilder;
import io.effective.retrieval.core.runtime.workflow.RetrievalFailureDiagnosticService;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import io.effective.retrieval.index.lucene.SearchFilterComplexityException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Feature 325 (ROADMAP #144, stage (b) first slice) — the {@code search_artifacts} composer, moved
 * out of {@code RetrievalService} verbatim.
 *
 * <p><b>This type is NOT public API, and as of feature 326 the language now says so.</b> It used to
 * be {@code public} only because Java has no modifier expressing "visible inside this module" — it
 * sat in a subpackage, so a package-private composer could not have been named by the facade at
 * all. Feature 326 moved it here, beside {@code RetrievalService}, and package-private is now
 * simply the truth. Reach it exclusively through the
 * {@code RetrievalService.searchArtifactsForAgent(...)} overloads.
 *
 * <p>The move is behaviour-preserving by construction: every statement below is the one that ran on
 * {@code RetrievalService} before this feature, with calls to state that stayed behind routed
 * through {@link ServiceCallbacks}. Byte-identity of the served envelope is gated by
 * {@code SearchEnvelopeByteIdentityTest} against the frozen {@code golden196/} corpus.
 */
final class AgentSearchReadModel {

    /**
     * The narrow seam back to the state that stayed on {@code RetrievalService}.
     *
     * <p>Deliberately NOT {@code RetrievalService} itself: passing the service would make this type
     * depend on the god object being decomposed, keep every field reachable, and decouple nothing.
     * The facade implements this by delegating each operation to the private member it already had.
     *
     * <p>Package-private since feature 326, for the same reason the enclosing type is: the facade
     * that implements it now lives in this very package, so nothing wider was ever needed.
     */
    /**
     * Feature 385: candidates and the query-shape bounds applied while building the query. Feature 508 adds the
     * BM25-tail outcome the Lucene lane decided ({@code null} when the lane was not reached).
     */
    public record BoundedCandidates(List<RankedResult> results,
            List<io.effective.retrieval.core.api.model.QueryBound> bounds,
            io.effective.retrieval.core.api.model.Bm25TailOutcome bm25Tail) {
        public BoundedCandidates {
            results = List.copyOf(results == null ? List.of() : results);
            bounds = List.copyOf(bounds == null ? List.of() : bounds);
        }

        public BoundedCandidates(List<RankedResult> results,
                List<io.effective.retrieval.core.api.model.QueryBound> bounds) {
            this(results, bounds, null);
        }
    }

    interface ServiceCallbacks {

        /** Unions the positional kindFilter into the structured kind set (feature 091a I2). */
        QueryFilters mergeKindFilter(String positionalKindFilter, QueryFilters filters);

        /** The active on-disk graph snapshot, or {@code null} when absent/unreadable. */
        GraphSnapshot resolveActiveSnapshot();

        /** The Lucene-or-in-memory candidate route (feature 317's usability predicate mirrors it). */
        List<RankedResult> searchArtifactCandidates(String query, String kindFilter, String moduleFilter,
                RetrievalControls controls);

        /**
         * Feature 385: the same route, returning the query-shape bounds alongside the candidates.
         *
         * <p>Used by the MAIN search only. The probe and seed re-searches below keep the plain
         * overload: their bounds would describe a query the caller did not issue, and reporting those
         * on the caller's envelope would be a report about the wrong query.
         *
         * <p>Defaulted so an implementation that has no bounds to report — the in-memory fallback,
         * and every test double — needs no change and reports none, rather than reporting an empty
         * list it never computed.
         */
        default BoundedCandidates searchArtifactCandidatesWithBounds(String query, String kindFilter,
                String moduleFilter, RetrievalControls controls) {
            return new BoundedCandidates(
                    searchArtifactCandidates(query, kindFilter, moduleFilter, controls), List.of());
        }

        /** The manifest-backed status; {@code freshness()} here is the FRESH/STALE vocabulary. */
        RetrievalStatus status();

        /**
         * Feature 472 (FR-005/FR-005a, plan D7): the stored literal content of each artifact id, read in one
         * batch for {@link Bm25SuppressionPolicy}'s verbatim support. Abstract on purpose: a production
         * implementation that forgot it would silently fall back to name-only support.
         */
        java.util.Map<String, String> literalTexts(java.util.Collection<String> artifactIds);

        /** Feature 292 — symbol resolution, the subject-seed resolver's input (feature 299). */
        ResolveSymbolOutcome resolveSymbol(ResolveSymbolRequest request);

        /**
         * The size-bounding serializer. Stays on the facade because feature 196's package-private
         * {@code serializedBytesProbe} counting seam is set there by
         * {@code SizeBoundingSerializeOnceTest}, and the legacy-table fast path below needs it too.
         */
        int serializedBytes(List<RankedResult> ranked);

        /**
         * Feature 091b (T020, D-1) — the legacy {@code db.table} id fast path, which stays on the
         * facade: it is the only in-span user of {@code DatabaseTableReferenceResolver.Resolution},
         * a PACKAGE-PRIVATE type of the parent package that is not nameable from here. Returns the
         * finished response when the fast path owns the request, else empty to fall through.
         */
        Optional<AgentNavigationResponse<RankedResult>> legacyTableFastPath(String query, String kindFilter,
                String moduleFilter, RetrievalControls effective, String responseGeneration);

        /**
         * The raw {@code freshness} FIELD — the CURRENT/STALE/NOT_INDEXED vocabulary, which is NOT
         * the FRESH/… vocabulary {@link #status()} reports. Both are read by the composed body, at
         * different sites, and substituting one for the other changes behaviour.
         */
        String freshness();

        /** The generation id stamped on the response (Lucene's when wired, else the field). */
        String responseGeneration();

        /** Feature 317 (FR-003/FR-010) — is there a usable corpus on the route search will take? */
        boolean indexUnusable();

        /** The standard {@code Diagnostic} envelope builder used by cursor decoding. */
        Diagnostic diagnostic(String code, DiagnosticSeverity severity, String message, String generationId);

        /**
         * Feature 351 (FR-018): the tokens the BM25 tier ISSUED for {@code query}, under whichever
         * tokenization mode the served index was built with.
         *
         * <p>The {@code search.query_expanded} hint is built from this rather than from a second,
         * independent expansion of the raw query. Those were the same thing while only one derivation
         * existed; under identifier-aware tokenization they diverge, and a hint naming tokens no
         * clause was built for is a statement about the query that is not true of the query.
         */
        List<String> issuedQueryTokens(String query);

        /**
         * Feature 369 (FR-005): does {@code token} occur as an artifact IDENTIFIER in the served
         * index? Exact-term presence on the un-analyzed keyword fields, so it is equality and
         * containment is structurally unreachable — {@code order} must not resolve against
         * {@code OrderService}.
         */
        boolean identifierPresent(String token);

        /**
         * Feature 507 (Amendment A1.1): does some artifact's source file have {@code name} as its path, or end in
         * {@code /name}? The name arm's file guard. Abstract, as {@code literalTexts} is (472), so a new
         * implementation cannot silently drop the guard (final diff gate, Opus r3).
         */
        boolean sourceFilePresent(String name);
    }

    /**
     * Feature 364: the pre-feature cut, used on every path where no window ran and as the comparison
     * point for the extension length. Stateless and immutable, so one instance is correct.
     */
    private static final AppendixWindow RESERVED_WINDOW = new ReservedWindow();

    /**
     * Feature 364 (FR-008): does this window serve a different page from {@link ReservedWindow} at
     * ANY offset over this ordered list?
     *
     * <p><b>Why the whole sequence and not just page one.</b> An earlier version compared the two
     * cuts at offset zero only. That is right for {@code reserved-budget}, where an appendix row
     * inside the first window is what makes the postures diverge — and wrong for {@code trailing},
     * which the spec calls a valid combination. Under {@code trailing} the merged list is
     * {@code lexical ++ appendix}, so page one carries no appendix row and the two cuts agree: the
     * token is suppressed as a no-effect request. Page through to the appendix suffix and they stop
     * agreeing — {@code additive} finds no non-appendix rows left and serves the whole remainder,
     * while {@code reserved} serves its {@code maxResults} slice. Two different pages, one token, and
     * FR-008b's cross-posture rejection could never fire. Found by the diff gate.
     *
     * <p>A fingerprint must be a per-QUERY constant — page one and page two of one query must mint
     * the same one, or the client's own cursor fails to validate against the page it was minted to
     * fetch. So this is deliberately not "did THIS page differ": it is a pure function of the row
     * phases and the requested size, identical on every page of a query.
     *
     * <p><b>Every offset, not every page boundary.</b> An intermediate version compared the two
     * windows' page-BOUNDARY CHAINS from offset zero, which is not the same claim and is weaker than
     * the contract says. On {@code [L, L, A, L]} with {@code maxResults = 2} both chains are
     * {@code [2, 4]} — yet at offset 1 the cuts are 4 and 3, two different pages. Offset 1 is
     * reachable, because the byte trimmer can shorten a page and {@code nextOffset} advances by what
     * was actually served rather than by the boundary. The shipped placements cannot produce such a
     * list, but a third one registered through {@code AppendixPlacements.copyOfDefaults()} could, and
     * the seam exists to be extended, so this removes the caveat rather than documenting it.
     *
     * <p><b>What it costs, stated accurately.</b> One {@code cut} call per offset, and each call is
     * itself a scan — so O(n·maxResults) on {@code ranked}, which is the full post-suppression
     * candidate list and is NOT bounded by the page budget. An earlier version of this note called it
     * "a linear scan on a list bounded by the page budget"; both halves were wrong, and the fresh-Opus
     * review caught it. It stays negligible in practice because {@code cut} returns at the
     * {@code maxResults}-th non-appendix row and only walks further on the exhaustion arm, which
     * requires a list with fewer non-appendix rows than the window — but the justification is the
     * measured smallness, not a linearity that is not there.
     */
    private static boolean windowChangesAnyPage(AppendixWindow window, List<RankedResult> ranked,
            int maxResults) {
        if (window == null) {
            return false;
        }
        for (int offset = 0; offset < ranked.size(); offset++) {
            if (window.cut(ranked, offset, maxResults)
                    != RESERVED_WINDOW.cut(ranked, offset, maxResults)) {
                return true;
            }
        }
        return false;
    }

    private final GraphTraversalService graphTraversal;
    private final AppendixPlacements appendixPlacements;
    private final TieBreakRules tieBreakRules;
    private final AppendixWindows appendixWindows;
    private final ServiceCallbacks callbacks;
    /** Feature 526: the accepted plugin-declared appendix follows; read by the walk and the member-seed ranking. */
    private final Set<String> appendixFollows;

    AgentSearchReadModel(
            GraphTraversalService graphTraversal,
            AppendixPlacements appendixPlacements,
            TieBreakRules tieBreakRules,
            AppendixWindows appendixWindows,
            ServiceCallbacks callbacks
    ) {
        this(graphTraversal, appendixPlacements, tieBreakRules, appendixWindows, callbacks, Set.of());
    }

    AgentSearchReadModel(
            GraphTraversalService graphTraversal,
            AppendixPlacements appendixPlacements,
            TieBreakRules tieBreakRules,
            AppendixWindows appendixWindows,
            ServiceCallbacks callbacks,
            Set<String> appendixFollows
    ) {
        this.graphTraversal = graphTraversal;
        this.appendixPlacements = appendixPlacements;
        this.tieBreakRules = tieBreakRules;
        // Feature 364: injected, not statically resolved. Feature 310's first diff gate found that a
        // statically-resolved registry makes the whole seam decoration — a test-only window could not
        // govern a served cut, so the extension path would be unprovable.
        this.appendixWindows = appendixWindows == null ? AppendixWindows.shipped() : appendixWindows;
        this.callbacks = callbacks;
        this.appendixFollows = appendixFollows == null ? Set.of() : Set.copyOf(appendixFollows);
    }

    /**
     * Feature 091a (C3): the canonical search-for-agent entry point. {@code invalidTestScope} is set by
     * the MCP/CLI parse boundary when the raw {@code testScope} value was unrecognized (the enum already
     * fell back to ANY); when true, the {@code search.invalid_test_scope} WARN code is merged onto the
     * non-legacy response diagnostics so the agent can see its filter was ignored.
     *
     * <p>Feature 289: {@code invalidMinConfidence}/{@code invalidPhase} mirror the same pattern — set by
     * the MCP/CLI parse boundary when the raw {@code minConfidence}/{@code phaseFilter} value carried an
     * unrecognized token (the effective {@link RetrievalControls} already fell back to no-floor / the
     * recognized-tokens-only exclude set); when true, {@code search.invalid_min_confidence} /
     * {@code search.invalid_phase} are merged onto the response diagnostics.
     */
    public AgentNavigationResponse<RankedResult> search(
            String query,
            String kindFilter,
            String moduleFilter,
            RetrievalControls controls,
            String cursor,
            boolean invalidTestScope,
            boolean invalidMinConfidence,
            boolean invalidPhase
    ) {
        RetrievalControls effective = controls == null ? RetrievalControls.defaults() : controls;
        // Feature 091b (T021): detect malformed/leading-slash globs in pathFilter at the service
        // boundary. Leading-slash globs are MALFORMED (C1) — they are dropped with ONE stable WARN.
        // An all-malformed non-empty pathFilter is UNSATISFIABLE (never match-all); we handle it
        // by short-circuiting to bounded-empty immediately after computing the response envelope.
        QueryFilters rawFilters = effective.queryFilters() == null ? QueryFilters.empty() : effective.queryFilters();
        PathFilterPartition pathPartition = partitionPathFilter(rawFilters.pathFilter());
        boolean invalidPathFilter = pathPartition.hasInvalid();
        boolean allPathFiltersInvalid = invalidPathFilter && pathPartition.valid().isEmpty()
                && !rawFilters.pathFilter().isEmpty();
        if (pathPartition.hasInvalid()) {
            // Replace the effective controls with the valid-globs-only pathFilter so Lucene never
            // receives leading-slash patterns that can never match stored no-leading-slash paths.
            QueryFilters sanitizedFilters = new QueryFilters(
                    rawFilters.kindFilter(), rawFilters.producerFilter(),
                    rawFilters.requiredTokens(), rawFilters.prohibitedTokens(),
                    rawFilters.testScope(), pathPartition.valid());
            effective = effective.withQueryFilters(sanitizedFilters);
        }
        String responseGeneration = callbacks.responseGeneration();
        // Feature 091b (T021, C1): all-malformed non-empty pathFilter ⇒ UNSATISFIABLE bounded-empty.
        // The WARN is surfaced even on this early return (never match-all).
        if (allPathFiltersInvalid) {
            String genId = responseGeneration == null ? "not-indexed" : responseGeneration;
            List<String> earlyDiagnostics = new ArrayList<>();
            earlyDiagnostics.add(SearchDiagnosticCodes.INVALID_PATH_FILTER);
            PageInfo emptyPage = new PageInfo(0, 0, false, 0, null, 0, 0);
            return new AgentNavigationResponse<>(genId, List.of(), "0 ranked result(s)", List.of(),
                    false, 0, null, earlyDiagnostics,
                    ResponseConfidenceCalculator.fromRankedResults(List.of()), List.of(), emptyPage);
        }
        // Feature 325: the legacy db.table fast path stays on the facade (see
        // ServiceCallbacks#legacyTableFastPath); a present value IS the finished response.
        Optional<AgentNavigationResponse<RankedResult>> legacyResponse =
                callbacks.legacyTableFastPath(query, kindFilter, moduleFilter, effective, responseGeneration);
        if (legacyResponse.isPresent()) {
            return legacyResponse.get();
        }
        BoundedCandidates candidatesWithBounds;
        try {
            candidatesWithBounds =
                    callbacks.searchArtifactCandidatesWithBounds(query, kindFilter, moduleFilter, effective);
        } catch (SearchFilterComplexityException ex) {
            String control = ex.control();
            return boundedRefusal(responseGeneration, new RefinementHint(
                    SearchDiagnosticCodes.FILTER_TOO_COMPLEX, Map.of("filter", control),
                    "Use a simpler equivalent " + control + " filter and retry."));
        }
        List<RankedResult> rawCandidates = candidatesWithBounds.results();
        List<io.effective.retrieval.core.api.model.QueryBound> appliedQueryBounds =
                candidatesWithBounds.bounds();
        // Feature 508 (FR-004): decided by the Lucene lane over the full candidate list, read once here, never
        // recomputed per page or after the removal filters.
        io.effective.retrieval.core.api.model.Bm25TailOutcome bm25Tail = candidatesWithBounds.bm25Tail();
        // Feature 133: negative-control / wrong-kind precision. When the candidate set is ENTIRELY
        // BM25-only, drop rows lacking genuine query-token support and cap survivors to HEURISTIC,
        // unless the caller opts into fuzzy fallback. Feature 295: the main path passes recallFloor;
        // probe/seed re-searches below keep the 3-arg overload (recallFloor=false, FR-009). Runs on
        // the FULL list before pagination so the 131 cursor offset indexes into the post-suppression
        // ordered list.
        Bm25SuppressionPolicy.SuppressionResult suppression =
                new Bm25SuppressionPolicy(callbacks::literalTexts).apply(rawCandidates, query,
                        effective.includeFuzzyMatches(), effective.recallFloor(), effective.roleDemote());
        List<RankedResult> ranked = suppression.results();
        // Feature 507 (Amendment A1, FR-001b): the name arm's identity scope is the whole suppressed result,
        // before phaseFilter/minConfidence removals, so a caller's filter never removes the guard; the served
        // list is scanned too, for the rows later steps insert.
        List<RankedResult> identityScope = ranked;
        boolean bm25Suppressed = suppression.suppressed();
        boolean recallFloorEngaged = suppression.floored();
        // Feature 280: the graph-aware retrieval appendix. When graphExpand is ON, append a bounded,
        // confidence-ranked, proof-carrying reverse-hop GRAPH block AFTER the suppressed lexical block
        // (the GRAPH match phase sorts last, so it trails — no comparator change), operating on the FULL
        // list before pagination so the 131 cursor offset indexes into the post-expansion ordered list
        // (FR-002/FR-002a). Default OFF ⇒ this is a no-op and `ranked` is byte-identical (FR-001/SC-001).
        // The skip (no/stale snapshot) vs ran-but-empty distinction is surfaced as a FIXED diagnostic
        // code on the envelope (FR-013 / D8); the appended rows flow through pagination AND the response
        // confidence band (FR-012 / D11) because they are part of `ranked` → `bounded`.
        //
        // Feature 299 (C1/FR-011): subject resolution runs INDEPENDENT of the expansion gate below. When
        // subjectSeed is on, resolve identifier-shaped query tokens to concrete subjects by name (BM25-
        // independent) and build priority seeds; the subject_seed.* diagnostic is emitted UNCONDITIONALLY
        // later (even in the no-op case). The resolved subjects are passed as a SEPARATE prioritySeeds
        // argument to expand(...) ONLY inside the (unbroadened) gate — the lexical seedRows list is never
        // modified (FR-006a). expansionActive reflects whether graph/inheritance expansion is enabled.
        SubjectSeedResolver.SubjectSeedResult subjectSeeds = null;
        List<RankedResult> prioritySeeds = List.of();
        boolean subjectExpansionActive = effective.graphExpand() || effective.implExpand();
        int subjectInjectedCount = 0;
        // Feature 319: a BLANK query is excluded here, not merely handled downstream. `SubjectSeedResolver`
        // already returns nothing for it, so the seeds were never the issue — the DIAGNOSTIC was. Feature
        // 257 makes `search.empty_query_no_enumeration` the single root-cause code for a blank query,
        // superseding every request-side explanation, and feature 299's "always report" rule would have
        // appended `subject_seed.no_subject` beside it once the control defaulted ON. That second code is
        // trivially true (a blank query has no identifier-shaped token by construction) and it dilutes a
        // deliberately singular signal, so the honest fix is not to run subject seeding at all here.
        // 299's rule is untouched for every real query: a query with no resolvable subject still reports.
        if (effective.subjectSeed() && query != null && !query.isBlank()) {
            subjectSeeds = new SubjectSeedResolver(callbacks::resolveSymbol).resolve(query);
            prioritySeeds = toPrioritySeeds(subjectSeeds.subjects());
        }
        // Feature 402 (ROADMAP #323): subject-anchor promotion — the step that carries what the resolver
        // resolved INTO the lexical block. Computed here, after resolution and before the expansion block,
        // into a SEPARATE list: `ranked` itself stays un-promoted so the reranker's seed slice (top-15 of
        // `seedRows`) and its dedup set see exactly what control-off sees, which is what makes the appendix
        // byte-identical (FR-008). The promoted list is consumed at exactly two places — appendix placement
        // below, and the `ranked = lexicalToServe` assignment after the expansion block for the paths where
        // placement did not run. A blank query never reaches the step: `search.empty_query_no_enumeration`
        // stays the singular root cause there (feature 319's rule for subject seeding, kept here for the
        // same reason), and the other early returns above never get this far.
        //
        // The outcome is DECIDED LATER, on the served order: a row that moved here may have its move made
        // moot by the removal passes below (the rows ahead of it were removed anyway). `anchorServed`,
        // computed after those passes, is what the diagnostic, the hint and the cursor read.
        // Feature 289's two read-time removal controls, and the per-row predicate they apply. Hoisted
        // (feature 473, plan D3 step 6) so the appendix promotion, the removal pass and 402's served
        // outcome all test rows with ONE predicate object.
        Set<MatchPhase> phaseFilter = effective.phaseFilter();
        Confidence minConfidence = effective.minConfidence();
        java.util.function.Predicate<RankedResult> keep = row ->
                (phaseFilter.isEmpty() || !phaseFilter.contains(row.matchPhase()))
                        && (minConfidence == null || row.confidence().weight() >= minConfidence.weight());
        SubjectAnchorPromotion.Outcome anchorOutcome = null;
        if (effective.subjectAnchor() && query != null && !query.isBlank()) {
            // Feature 481: the step is told the removal predicate, so the leading row it keeps in place
            // is the first row the passes below will serve.
            // Feature 483: the same executed `query` the resolver was given decides which subjects are named.
            anchorOutcome = SubjectAnchorPromotion.apply(ranked, subjectSeeds, effective.subjectSeed(), query, keep);
        }
        List<RankedResult> lexicalToServe = anchorOutcome == null ? ranked : anchorOutcome.promoted();
        // Feature 309: member seeds are resolved INSIDE the snapshot gate (they need the graph), but the
        // FR-014 outcome is decided out here, because two of its five reasons describe requests where
        // that gate never opens. `memberSeedIds` lets the post-filter pass tell a member-derived injected
        // row from a type-derived one — the served row cannot say, since both attribute to the same type
        // by design (FR-013).
        List<RankedResult> memberSeeds = List.of();
        Set<String> memberSeedIds = Set.of();
        Map<String, String> injectedWinningSeed = Map.of();
        boolean memberSeedSnapshotAvailable = false;
        String graphExpansionDiagnostic = null;
        // Feature 310 (FR-017): non-null exactly when placement RAN — i.e. expansion was on, the
        // snapshot was usable, and the appendix was non-empty. Every other path leaves it null, which
        // is what makes FR-008a's byte-identity hold without a special case: the diagnostic and hint
        // below are emitted only when this is set, so the expansion-off, stale-snapshot and
        // empty-appendix responses gain nothing at all.
        AppendixPlacementStrategy placement = null;
        // The lexical block size AT placement time — the input to the FR-010 no-effect predicate used
        // for the cursor fingerprint below. Captured here because `ranked` is reassigned by placement.
        int placementLexicalCount = 0;
        // Feature 473 (FR-008, plan D5): the protected window's size when at least one appendix row was
        // promoted over its off-window lexical copy; 0 otherwise, which keeps the pre-473 cursor.
        int promotionWindow = 0;
        // Feature 311: the EFFECTIVE tie-break — non-null only once a non-empty appendix has actually
        // been produced under it (FR-021). Kept distinct from the rule handed to the reranker so the
        // expansion-off, unusable-snapshot and empty-appendix paths mint the pre-311 cursor and emit
        // no diagnostic, which is what FR-010's full-envelope byte-identity rests on.
        TieBreakRule tieBreakRule = null;
        int tieBreakConsidered = 0;
        int tieBreakReturned = 0;
        // Feature 364 (ROADMAP #90): the appendix WINDOW that ran. Non-null exactly when expansion RAN
        // — not merely when it was requested, and not only when the appendix turned out non-empty.
        //
        // The distinction from `placement`/`tieBreakRule` is deliberate and is the reason this
        // diagnostic's gate is wider than theirs. Those two can only have influenced a response that
        // actually produced appendix rows. The window CUT runs on every request that reached the
        // expansion path, and a caller asking for `additive` deserves to be told which window served
        // its page even when the answer is "nothing to add".
        //
        // But it stays null when expansion was SKIPPED (absent, stale or coverage-invalid snapshot),
        // for the same reason it stays null when expansion is off: no appendix row can exist on that
        // path, so `additive` and `reserved` cut identically and the response must stay byte-identical
        // to the pre-feature build, as features 310 and 311 already require of it.
        AppendixWindow appendixWindow = null;
        // FR-017: the default applies when graph OR INHERITANCE expansion is on. Reading this as
        // graphExpand-only would silently leave every implExpand-only caller under the old ceiling.
        if (effective.graphExpand() || effective.implExpand()) {
            // FR-013: skip (not run) when the snapshot is absent/unreadable OR STALE/NOT_INDEXED. A stale
            // snapshot loads as a non-null object, so the null check alone is insufficient — gate on the
            // honest per-call freshness verdict (the SAME source tracePath/impact use) so expansion never
            // runs against a graph that does not match the served generation. Both arms surface
            // graph_expansion_skipped (did-not-run), byte-identical lexical pass-through to OFF.
            // Feature 345 (final review round 3, C2): the gate used to be the bare literal
            // `"FRESH".equals(...)`, which made the coverage demotion switch expansion OFF for a
            // generation whose snapshot matches the served generation exactly — measured at 34 -> 14
            // results on one karaf query, signalled only by graph_expansion_skipped, a pre-existing code
            // that never meant "the index is incomplete" (FR-029). The rationale above is unchanged and
            // is why the predicate is freshButForCoverage rather than loadedSuccessfully: a generation
            // that is ALSO stale, drifted or implausible still publishes INVALID (it outranks them all in
            // FR-035's order), and those are real mismatches that must keep skipping.
            RetrievalStatus expansionStatus = callbacks.status();
            GraphSnapshot graphSnapshot = CoverageVerdictEvaluator.freshButForCoverage(
                    expansionStatus.freshness(), expansionStatus.diagnostics())
                            ? callbacks.resolveActiveSnapshot() : null;
            if (graphSnapshot == null) {
                graphExpansionDiagnostic = SearchDiagnosticCodes.GRAPH_EXPANSION_SKIPPED;
            } else {
                // FR-002c: seed expansion from the PRE-kindFilter candidate set so a named symbol whose
                // kind the active kindFilter excludes (e.g. a java.class seed under
                // kindFilter=test.junit.method) is STILL an eligible seed even though it is — correctly —
                // absent from `ranked`. When a kind narrowing is active, re-run the SAME candidate path
                // with ONLY the kind narrowing removed (positional kindFilter dropped AND structured
                // queryFilters.kindFilter() stripped), through the SAME Bm25SuppressionPolicy — mirroring
                // the pathExcludedAllProbe strip-and-re-search precedent. When no kind narrowing is active
                // the pre-filter set equals `ranked`, so reuse it (no extra search — no-op cost).
                QueryFilters activeQueryFilters = callbacks.mergeKindFilter(kindFilter, effective.queryFilters());
                Set<String> activeKinds = activeQueryFilters.kindFilter();
                List<RankedResult> seedRows = ranked;
                if (!activeKinds.isEmpty()) {
                    QueryFilters current =
                            effective.queryFilters() == null ? QueryFilters.empty() : effective.queryFilters();
                    QueryFilters kindStripped = new QueryFilters(Set.of(), current.producerFilter(),
                            current.requiredTokens(), current.prohibitedTokens(), current.testScope(),
                            current.pathFilter());
                    // Feature 513: the seed search carries bm25Tail only when the primary search applied it. A
                    // not-applied tail must leave the reply control-off's (508 FR-005/FR-006); the unfiltered
                    // probe could otherwise apply it here, and its rows would seed GRAPH rows.
                    RetrievalControls seedControls = effective.withQueryFilters(kindStripped)
                            .withBm25Tail(bm25Tail != null && bm25Tail.applied());
                    List<RankedResult> seedCandidates = callbacks.searchArtifactCandidates(
                            query, null, moduleFilter, seedControls);
                    seedRows = new Bm25SuppressionPolicy(callbacks::literalTexts)
                            .apply(seedCandidates, query, effective.includeFuzzyMatches(), false,
                                    effective.roleDemote()).results();
                }
                // Feature 309 (FR-002/FR-007): a resolved TYPE subject additionally seeds the members it
                // declares, admitted through the SAME priority lane — `seedRows` is never modified. The
                // walk itself is untouched: same depth, same scope (FR-005).
                memberSeedSnapshotAvailable = true;
                if (effective.memberSeed() && effective.subjectSeed() && subjectSeeds != null) {
                    memberSeeds = new SubjectMemberSeedExpander().expand(graphSnapshot,
                            subjectSeeds.subjects(), prioritySeeds,
                            GraphExpansionReranker.effectiveScope(effective, appendixFollows));
                }
                List<RankedResult> allPrioritySeeds = prioritySeeds;
                if (!memberSeeds.isEmpty()) {
                    List<RankedResult> combinedSeeds =
                            new ArrayList<>(prioritySeeds.size() + memberSeeds.size());
                    combinedSeeds.addAll(prioritySeeds);
                    combinedSeeds.addAll(memberSeeds);
                    allPrioritySeeds = combinedSeeds;
                    Set<String> ids = new LinkedHashSet<>();
                    for (RankedResult seed : memberSeeds) {
                        ids.add(seed.artifactId());
                    }
                    memberSeedIds = ids;
                }
                // Feature 311 (FR-007/FR-011): resolve the tie-break ONCE per request, here, so both
                // bounded selections inside the reranker use the same rule over the same coupling
                // degrees (contract S1). An unrecognised name resolved to the default, so `tieBreak`
                // from here on is always the rule that RAN, never the one requested.
                TieBreakRule resolvedRule = tieBreakRules.get(effective.tieBreak());
                // Feature 364: expansion is RUNNING, so the cut below can differ between windows even
                // if this particular query yields no appendix row. Resolved once per request; an
                // unrecognised name resolved to the default here, so everything reported downstream is
                // the window that RAN, never the one requested.
                appendixWindow = appendixWindows.get(effective.appendixWindow());
                // Feature 473 (plan D3, contract D6′): under reserved-budget, only the lexical rows the
                // first page serves are the dedup target. A neighbour whose lexical copy lies deeper is
                // served once, as its GRAPH row, when it lands in the reserved block and survives the
                // post-filters. Nothing promoted ⇒ the control appendix, exactly the pre-473 one.
                AppendixPlacementStrategy planned = appendixPlacements.get(effective.appendixPlacement());
                GraphExpansionReranker reranker = new GraphExpansionReranker(graphTraversal, appendixFollows);
                GraphExpansionReranker.Appendix expansion;
                List<RankedResult> graphAppendix;
                // Feature 481 (diff gate r2): at most two passes. The second runs only when the anchor move
                // was withdrawn below, with the un-promoted block, so it is control-off's computation.
                while (true) {
                int protectedCount = Math.min(effective.maxResults(), lexicalToServe.size());
                if (planned instanceof ReservedBudgetPlacement reservedBudget
                        && lexicalToServe.size() > protectedCount) {
                    Set<String> protectedIds = new LinkedHashSet<>();
                    for (RankedResult row : lexicalToServe.subList(0, protectedCount)) {
                        protectedIds.add(row.artifactId());
                    }
                    GraphExpansionReranker.Windowed windowed = reranker.expandWindowed(seedRows, ranked,
                            protectedIds, activeKinds, moduleFilter, graphSnapshot, effective,
                            allPrioritySeeds, resolvedRule);
                    Map<String, RankedResult> lexicalById = new LinkedHashMap<>();
                    for (RankedResult row : ranked) {
                        lexicalById.put(row.artifactId(), row);
                    }
                    // A promotion is a MOVE: `resolve` requires both copies to survive `keep`, so the set of
                    // served artifacts equals control's (diff r2).
                    AppendixLexicalPromotion.Result promotion = AppendixLexicalPromotion.resolve(
                            windowed.windowed().rows(), lexicalById,
                            reservedBudget.effectiveBudget(effective.maxResults()), keep);
                    if (promotion.promotedIds().isEmpty()) {
                        expansion = windowed.control();
                        graphAppendix = expansion.rows();
                        injectedWinningSeed = expansion.winningSeedByArtifactId();
                    } else {
                        expansion = windowed.windowed();
                        graphAppendix = promotion.appendix();
                        Set<String> promotedIds = promotion.promotedIds();
                        // `ranked` needs no strip: a promotion means a non-empty appendix, so placement
                        // below rebuilds `ranked` from `lexicalToServe`.
                        // Feature 481: with the anchor step on, the arrangement is re-derived over
                        // what remains (the leading-row rule does not commute with a strip).
                        if (anchorOutcome != null) {
                            SubjectAnchorPromotion.Outcome remaining = anchorOutcome.withoutArtifacts(promotedIds);
                            if (anchorOutcome.movedAtStep() && !remaining.movedAtStep()) {
                                // The protected window above came from the MOVED block, and the appendix it
                                // produced took the rows between the leading row and the anchors. The
                                // lexical order now looks unmoved, but control-off protects a different
                                // window and serves a different appendix. Reporting no_served_change with
                                // control-off's cursor would let that cursor page the other list. Take the
                                // move back and compute the appendix again as control-off does.
                                anchorOutcome = anchorOutcome.withdrawn();
                                lexicalToServe = anchorOutcome.promoted();
                                continue;
                            }
                            anchorOutcome = remaining;
                            lexicalToServe = anchorOutcome.promoted();
                        } else {
                            lexicalToServe = withoutArtifacts(lexicalToServe, promotedIds);
                        }
                        // A dropped deferred row's provenance must not follow its LEXICAL copy into the
                        // member-seed count below.
                        Map<String, String> kept = new LinkedHashMap<>();
                        for (RankedResult row : graphAppendix) {
                            String seed = expansion.winningSeedByArtifactId().get(row.artifactId());
                            if (seed != null) {
                                kept.put(row.artifactId(), seed);
                            }
                        }
                        injectedWinningSeed = kept;
                        promotionWindow = protectedCount;
                    }
                } else {
                    expansion = reranker.expandWithProvenance(seedRows, ranked, activeKinds, moduleFilter,
                            graphSnapshot, effective, allPrioritySeeds, resolvedRule);
                    graphAppendix = expansion.rows();
                    injectedWinningSeed = expansion.winningSeedByArtifactId();
                }
                break;
                }
                // Feature 299: rows injected by subject seeding carry a non-null seedSubjectId (stamped by
                // the reranker). injectedCount is computed from the SURVIVING `ranked` rows AFTER the
                // phaseFilter/minConfidence removal pass below (not here), so it counts rows the agent
                // actually sees and subjectSeededEffective correctly falls to false when a filter removes
                // every injected row (FR-002a — the cursor then stays control-off in that no-effect case).
                if (!graphAppendix.isEmpty()) {
                    // Feature 311 (FR-021): only NOW is the rule effective — an appendix exists and this
                    // rule ordered it. Assigning before this point would put the rule into the cursor
                    // fingerprint and the diagnostic on paths where it changed nothing.
                    tieBreakRule = resolvedRule;
                    tieBreakConsidered = expansion.consideredCount();
                    tieBreakReturned = graphAppendix.size();
                    // Feature 310 (FR-001/FR-015b): the appendix's position is now a NAMED RULE, not the
                    // implicit consequence of a concatenation. Pre-310 this was
                    // `combined.addAll(ranked); combined.addAll(graphAppendix);` — which, against the
                    // default 20-row window, put moat-07's correct EXACT-confidence callers at ranks
                    // 175-179 and left 23 of 55 moat rows unable to show an appendix improvement at K=25
                    // at all (ROADMAP #89). The strategy merges the two blocks and re-anchors ranks;
                    // under `trailing` that reproduces the pre-feature integers exactly, because the
                    // reranker's own baseRank IS the row's position in `lexical ++ appendix` (SC-008).
                    placement = planned;
                    // FR-018: an unrecognised name resolved to the default above, so what is reported
                    // below is always the strategy that actually ran, never what was asked for.
                    placementLexicalCount = lexicalToServe.size();
                    // Feature 402: the PROMOTED lexical block is what the appendix is merged into; the
                    // reranker above was handed the un-promoted `ranked`, so the appendix it produced is the
                    // control-off appendix and placement puts it in the same slots.
                    ranked = placement.place(lexicalToServe, graphAppendix, effective.maxResults());
                } else if (!seedRows.isEmpty()) {
                    // ran-but-empty: there WERE seeds (in the PRE-kindFilter candidate set) to expand from,
                    // but zero qualifying reverse neighbours (FR-002c). Keyed on `seedRows`, not `ranked`,
                    // so a kind-excluded-seed query with a healthy-but-neighbourless seed still reports
                    // ran-but-empty rather than the no-seeds silence. Distinct from the no-seeds case (empty
                    // seed set) — which emits NO code (nothing to expand from).
                    graphExpansionDiagnostic = SearchDiagnosticCodes.GRAPH_EXPANSION_EMPTY;
                }
            }
        }
        // Feature 402: on every path where placement did not run (expansion off, snapshot unusable, empty
        // appendix) the served lexical block is the promoted one. When placement ran, `ranked` is already the
        // merged list built from `lexicalToServe`.
        if (placement == null) {
            ranked = lexicalToServe;
        }
        // Feature 289 (FR-007/FR-008/FR-010/FR-011): apply the two additive read-time controls —
        // phaseFilter (a MatchPhase exclude set) then minConfidence (a weight-band floor, NOT ordinal,
        // so EXACT==MANUAL ties) — over the FULL ranked list AFTER the suppression cap AND AFTER the
        // graph-expansion append, BEFORE pagination. This is deliberate: the cap MUTATES a BM25 row's
        // read-time band and graph-expansion ADDS GRAPH rows, so the floor/exclude must see the
        // effective post-cap band and the appended rows (Principle I read-time correctness). Both
        // passes are pure removals (order between them does not affect final membership); a fixed order
        // is specified for determinism. Default (empty phaseFilter, null minConfidence) is a no-op —
        // `ranked` is left untouched, so the envelope stays byte-identical (FR-017/INV-3).
        if (!phaseFilter.isEmpty() || minConfidence != null) {
            List<RankedResult> filtered = new ArrayList<>(ranked.size());
            for (RankedResult row : ranked) {
                if (keep.test(row)) {
                    filtered.add(row);
                }
            }
            if (filtered.size() != ranked.size()) {
                // FR-011 (INV-5): re-assign contiguous 1-based ranks to the survivors so cursor offsets
                // and pageInfo counts stay dense. A no-op when nothing was removed (skipped above).
                List<RankedResult> reRanked = new ArrayList<>(filtered.size());
                for (int i = 0; i < filtered.size(); i++) {
                    reRanked.add(filtered.get(i).withRank(i + 1));
                }
                filtered = reRanked;
            }
            ranked = filtered;
        }
        // Feature 295 (FR-008): surface the recall-floor diagnostic only when floored rows survive
        // post-filters — avoids claiming keptCount when minConfidence re-emptied the set honestly.
        // Feature 402 (FR-011, D1a): "applied" means the SERVED order changed. Project the served list to its
        // non-appendix rows (after placement `ranked` interleaves GRAPH rows at the reserve offset) and let the
        // step compare that projection with what the same removal passes would have left of the un-promoted
        // block. Both passes preserve relative order, so this is one extra pass over the un-promoted list and
        // never a re-search. The predicate is the SAME two per-row tests the passes above applied.
        SubjectAnchorPromotion.Served anchorServed = null;
        if (anchorOutcome != null) {
            List<RankedResult> servedLexical = new ArrayList<>(ranked.size());
            for (RankedResult row : ranked) {
                if (!AppendixWindow.isAppendix(row)) {
                    servedLexical.add(row);
                }
            }
            anchorServed = anchorOutcome.servedOutcome(servedLexical, keep);
        }
        // Feature 506 (FR-004/FR-005): the doc sink is the LAST step that orders the list. Seeding, the anchor
        // and its served outcome just above, the appendix, its window and placement, and the removal passes
        // all ran on control-off's order; the sink only re-pours lexical rows among lexical slots. A blank
        // query never reaches it, so search.empty_query_no_enumeration stays the single root cause (319 rule).
        DocSinkPartition.Outcome docSink = null;
        if (effective.docSink() && query != null && !query.isBlank()) {
            docSink = DocSinkPartition.apply(ranked);
            ranked = docSink.ordered();
        }
        int recallFloorKeptCount = recallFloorEngaged && !ranked.isEmpty() ? ranked.size() : 0;
        // Feature 299 (D4/FR-002a): a subject actually SEEDED only when subjectSeed is on AND >=1 row was
        // injected by a subject seed. In every no-effect case (control off, no distinctive subject,
        // expansion disabled, or zero neighbours injected) the response is byte-identical to control-off,
        // so the cursor MUST equal the control-off cursor — feed the codec withSubjectSeed(false). This is
        // deterministic on a fixed snapshot, so page N and N+1 compute the same effective state (no false
        // CURSOR_PARAMETER_MISMATCH). When a subject seeded, the appendix changed the ordered list ⇒ diverge.
        // Feature 299: count injected rows that SURVIVED the post-cap phaseFilter/minConfidence pass, so
        // injectedCount reflects served rows and a filter that strips every injected row makes seeding a
        // no-op (subjectSeededEffective=false ⇒ cursor stays control-off).
        if (effective.subjectSeed()) {
            subjectInjectedCount = (int) ranked.stream().filter(r -> r.seedSubjectId() != null).count();
        }
        boolean subjectSeededEffective = effective.subjectSeed() && subjectInjectedCount > 0;
        // Feature 309 (FR-015): member seeding is "effective" only when at least one MEMBER-derived row
        // survived every filter — same no-effect suppression rule as 299, so an inert request paginates
        // identically to control-off. Counted from the winning provenance, not from `seedSubjectId`,
        // which by design carries the resolved type for member- and type-derived rows alike.
        int memberInjectedCount = 0;
        if (effective.memberSeed() && !memberSeedIds.isEmpty()) {
            for (RankedResult row : ranked) {
                if (memberSeedIds.contains(injectedWinningSeed.get(row.artifactId()))) {
                    memberInjectedCount++;
                }
            }
        }
        boolean memberSeededEffective = effective.memberSeed() && memberInjectedCount > 0;
        // Feature 311 (FR-021/FR-022): the tie-break is "effective" only when at least one GRAPH row
        // SURVIVED every post-cap filter — the same no-effect suppression rule as 299/subjectSeed and
        // 309/memberSeed immediately above, and for the same two reasons.
        //
        // HONESTY: `returned` is defined as "the number of rows in the SERVED appendix". Assigning it
        // at expansion time (where `tieBreakRule` is first resolved) counts rows the filter may then
        // remove. `search_artifacts` documents `phaseFilter: ["GRAPH"]` as the way to remove the
        // appendix, so `graphExpand=true` + that filter would otherwise serve ZERO graph rows while
        // the diagnostic claimed "returned 25 of 295" — a false statement in the one payload whose
        // whole purpose is telling a reader what they actually got.
        //
        // CURSOR: a request whose served rows are byte-identical to the pre-311 build must mint the
        // pre-311 cursor. Leaving the rule set here would fingerprint `tieBreak=` onto a page the rule
        // did not influence, raising a spurious CURSOR_PARAMETER_MISMATCH on replay.
        if (tieBreakRule != null) {
            int survivingGraphRows = 0;
            for (RankedResult row : ranked) {
                if (row.matchPhase() == MatchPhase.GRAPH) {
                    survivingGraphRows++;
                }
            }
            if (survivingGraphRows == 0) {
                tieBreakRule = null; // no diagnostic, no cursor token, no claim
                tieBreakConsidered = 0;
                tieBreakReturned = 0;
            } else {
                tieBreakReturned = survivingGraphRows;
            }
        }
        RetrievalControls cursorControls =
                subjectSeededEffective ? effective : effective.withSubjectSeed(false);
        if (!memberSeededEffective) {
            cursorControls = cursorControls.withMemberSeed(false);
        }
        // Feature 310 (contracts/search-controls.md): placement participates in the cursor
        // fingerprint on the SAME no-effect terms as 299/subjectSeed and 309/memberSeed — when the
        // served order equals what the default strategy would have produced, the fingerprint must
        // equal the unset encoding so paging does not raise a spurious CURSOR_PARAMETER_MISMATCH.
        //
        // The predicate is STRUCTURAL, computable identically on every page without re-deriving the
        // other strategy's output (the determinism requirement — page N and N+1 must agree). When the
        // lexical block is no longer than the default's effective offset, EVERY shipped strategy
        // yields `L ++ A` (FR-010's degeneracy), so which one ran cannot matter. A strategy that is
        // neither shipped one may reorder anywhere, so it always diverges.
        //
        // The token is `null`, not the default's NAME: on the expansion-off path appendixPlacement is
        // unset, and the cursor must match the pre-feature encoding byte for byte (FR-008).
        cursorControls = cursorControls.withAppendixPlacement(
                effectivePlacementForCursor(placement, placementLexicalCount, effective.maxResults(),
                        promotionWindow));
        // Feature 311 (FR-019/contract C1): the same no-effect rule. `tieBreakRule` is non-null only
        // when a NON-EMPTY appendix was actually produced under it — expansion off, an unusable
        // snapshot and an empty appendix all leave it null — so every no-effect request mints the
        // pre-311 cursor byte-identically. The token is the RESOLVED rule's name, never the requested
        // string, because under FR-011 an unrecognised name runs as the default and the fingerprint
        // must describe the ordering that actually produced the page.
        cursorControls = cursorControls.withTieBreak(
                tieBreakRule == null ? null : tieBreakRule.name());
        // Feature 364 (FR-008): the window token, under the SAME no-effect rule, and computed from the
        // CUT rather than from the request. `appendixWindow` being non-null means expansion ran; it
        // does NOT mean the window changed anything. Only a query whose additive cut actually extends
        // indexes differently from a reserved one, so only that query may diverge from the pre-feature
        // cursor — otherwise FR-009's byte-identical-token requirement and FR-008's must-differ
        // requirement could not both hold.
        //
        // Evaluated at offset ZERO over the whole ordered list, deliberately, and NOT on the page this
        // request happens to serve. Two reasons, and either alone would settle it:
        //
        //   1. A fingerprint must be STABLE ACROSS PAGES of one query. A page-local predicate would
        //      mint `additive` for page 1 (which carries the appendix) and null for page 2 (which does
        //      not), so the client's own cursor would fail to validate against the page it was minted
        //      to fetch — a self-inflicted CURSOR_PARAMETER_MISMATCH on every second page.
        //   2. The page cannot be known here anyway: the cut needs the offset, the offset comes from
        //      the decoded cursor, and the cursor needs this fingerprint. Deriving it from the full
        //      list breaks that cycle instead of hiding it.
        boolean windowChangesTheOrderedList = windowChangesAnyPage(appendixWindow, ranked,
                effective.maxResults());
        cursorControls = cursorControls.withAppendixWindow(
                windowChangesTheOrderedList ? appendixWindow.name() : null);
        // Feature 402 (FR-012, D2a): the same no-effect rule, CHAINED onto the adjustments above — never
        // re-derived from `effective`, which would drop them. Not applied ⇒ withSubjectAnchor(false) ⇒ the
        // control-off cursor byte for byte; applied ⇒ the token rides the fingerprint.
        // A control that never reached the step (blank query) had no effect either, so it is stripped too:
        // the token rides the fingerprint only when the served order changed (diff-gate reviewer).
        cursorControls = anchorServed != null ? anchorServed.cursorControls(cursorControls)
                : cursorControls.withSubjectAnchor(false);
        // Feature 506 (FR-008): the same no-effect rule, chained — the token rides only when the sink moved a row.
        cursorControls = docSink != null ? docSink.cursorControls(cursorControls) : cursorControls.withDocSink(false);
        // Feature 508 (FR-005): the token rides only when the tail added a row.
        cursorControls = bm25Tail != null ? bm25Tail.cursorControls(cursorControls) : cursorControls.withBm25Tail(false);
        String generationId = responseGeneration == null ? "not-indexed" : responseGeneration;
        // Feature 483 (FR-007): an applied anchor's token carries a digest of the exact executed query and
        // the anchored ids, because the query above is lower-cased in the fingerprint and the named rule is not.
        String anchorDigest = anchorServed == null ? null : anchorServed.cursorAnchorDigest(query);
        String fingerprint = SearchCursorCodec.fingerprint(query, kindFilter, moduleFilter, cursorControls,
                anchorDigest);
        CursorState cursorState = decodeSearchCursor(cursor, generationId, fingerprint);
        int safeOffset = Math.min(cursorState.offset(), ranked.size());
        // Feature 364 (ROADMAP #90): the page cut is now a NAMED WINDOW, not the implicit consequence
        // of `safeOffset + maxResults`. Pre-364 that expression carved the GRAPH appendix OUT of the
        // caller's requested size, so turning expansion on cost the caller rows the expansion-off
        // posture would have served — measured at 6 lost ground-truth labels on the committed roster,
        // 5 of them invisible to every count-based metric because the hit count ROSE while gold was
        // evicted.
        //
        // When no window ran (expansion off or skipped) the reserved cut is used directly, which is
        // the pre-feature expression byte for byte.
        AppendixWindow cutWindow = appendixWindow == null ? RESERVED_WINDOW : appendixWindow;
        int end = cutWindow.cut(ranked, safeOffset, effective.maxResults());
        List<RankedResult> bounded = new ArrayList<>(ranked.subList(safeOffset, end));
        // Feature 196 (L4/FR-007, plan D7): the common not-oversized path computes
        // serializedBytes(bounded) exactly ONCE (pre-196: three times — truncation check, loop
        // condition, boundedBytes). The oversized path re-serializes the MUTATED list on each
        // remove-last iteration — a memo held across iterations is FORBIDDEN (the list changes).
        // Trace-equivalent to the previous loop on every input including the empty-page and
        // single-oversized-item boundaries (byte-identity gated by SearchEnvelopeByteIdentityTest).
        int bytes = callbacks.serializedBytes(bounded);
        boolean responseSizeTruncated = bytes > effective.maxResponseSize();
        while (!bounded.isEmpty() && bytes > effective.maxResponseSize()) {
            bounded.remove(bounded.size() - 1);
            bytes = callbacks.serializedBytes(bounded);
        }
        int boundedBytes = bytes;
        // Feature 364: the disclosure, computed on the POST-TRIM page.
        //
        // The tail trimmer above already does exactly what FR-006 requires and had to be told nothing:
        // the additive extension IS the tail of the page (the rows beyond the reserved cut), so rows
        // are withheld from the extension before they are ever withheld from the first maxResults.
        //
        // `withheldCount` is a difference between two observed page lengths, never a trimmer callback.
        // `monotonicityAffirmed` is likewise derived from the rows actually served: a flag that reports
        // its own INPUT rather than its own OUTPUT is a failure mode this project has recorded
        // repeatedly, and here it would be the exact defect the measured arm exists to detect.
        int windowCutLength = end - safeOffset;
        int withheldCount = Math.max(0, windowCutLength - bounded.size());
        int rowsBeyondRequested = Math.max(0, bounded.size() - effective.maxResults());
        // Both conjuncts are load-bearing, and each closes a hole the other leaves open.
        //
        // The `min` closes the EXHAUSTION hole: a merged list that ends before maxResults non-appendix
        // rows is an honest full page, and calling it a failed guarantee would be a false alarm on the
        // commonest short-result query there is.
        //
        // The `withheldCount == 0` conjunct closes the INTERLEAVED-TRIM hole: under an ordering posture
        // that interleaves the blocks, the trimmer can remove only APPENDIX rows from the extension and
        // still leave maxResults non-appendix rows on the page. A count-only predicate would affirm
        // `true` while rows were withheld. That cannot happen under `reserved-budget`, where the
        // extension is entirely lexical — which is precisely why a count-only predicate would pass every
        // test written against today's orderings and be wrong for a future one.
        long nonAppendixServed = bounded.stream().filter(row -> !AppendixWindow.isAppendix(row)).count();
        long nonAppendixAvailable = ranked.subList(safeOffset, ranked.size()).stream()
                .filter(row -> !AppendixWindow.isAppendix(row)).count();
        boolean monotonicityAffirmed = withheldCount == 0
                && nonAppendixServed == Math.min(effective.maxResults(), nonAppendixAvailable);
        // Whether this response has anything to SAY about the window. Served rows can be described;
        // withheld rows must be disclosed. Neither ⇒ silence.
        //
        // "Page is non-empty" alone is the wrong predicate in both directions. It would emit on a
        // blank or over-constrained query — where the page is empty for reasons that have nothing to
        // do with the window, `withheldCount` is 0, and two existing suites rightly pin that such a
        // response answers with its own root cause AND NOTHING ELSE. And it would go SILENT on the
        // FR-006a oversize path, where the ceiling emptied the page after withholding real rows and
        // the caller most needs to be told that raising the budget would return them.
        boolean appendixRowOnThePage = bounded.stream().anyMatch(AppendixWindow::isAppendix);
        boolean windowHasSomethingToReport = appendixWindow != null
                && (!bounded.isEmpty() || withheldCount > 0)
                // The window could only have MATTERED where an appendix row occupies a slot or the
                // ceiling withheld one. Everywhere else `reserved` and `additive` cut identically, and
                // a hint there describes the POSTURE rather than the page — a standing advertisement
                // on a response it had no effect on.
                //
                // `graphExpand`'s served default is true, so without this clause the hint would ride
                // essentially EVERY search response this project serves, including the many that carry
                // no appendix row at all. That is an unreviewed change to the default-path envelope for
                // every existing consumer, and the fresh-Opus final review was right to say it should
                // not be made silently.
                //
                // An EXPLICIT request still always gets an answer: a caller who named a window is
                // asking whether it was honoured, and "nothing to add" is a real answer to that.
                // A caller who named nothing is not asking.
                && (appendixRowOnThePage || withheldCount > 0 || effective.appendixWindow() != null);
        boolean skippedOversizedItem = responseSizeTruncated && bounded.isEmpty() && safeOffset < ranked.size();
        int nextOffset = safeOffset + bounded.size() + (skippedOversizedItem ? 1 : 0);
        boolean hasMore = nextOffset < ranked.size();

        // Feature 386 (ROADMAP #279, FR-001/FR-002b): ONE budget for every field that echoes the
        // query, computed here because both carriers that spend it are built below and they must not
        // each be handed the whole remainder. Measured before this feature, a 4,000-character query
        // spent 8,348 bytes echoing itself back -- 4,180 in followupQuery and 4,168 in the expansion
        // hint -- and the response ran 2,111 bytes past a 40,000-byte cap while reporting itself
        // under it.
        // Feature 390 (FR-011, 386's ONE-list principle): the issued terms are derived exactly once per
        // search and shared by the expansion hint, its echo budget, and the three hint sites below that
        // used to embed the raw query. A second issuedQueryTokens(...) call would be a second analyzer
        // pass over caller text on the path that exists to avoid one, and two derivations can disagree.
        List<String> issued = bounded.isEmpty() ? List.of() : issuedExpansion(query);
        List<String> issuedExpansion = emittedExpansion(issued, query);
        // On an EMPTY page 386 skips the derivation (no expansion hint, nothing to budget), but the
        // seed hints still fire and must name the query's terms rather than claim it was too long to
        // carry -- so derive it here instead; either way it is exactly one derivation per search.
        List<String> issuedForHints = bounded.isEmpty() ? issuedExpansion(query) : issued;
        String echoSource = query == null ? "" : query;
        // Both CARRIERS are charged only when they will be emitted -- the follow-up on `hasMore`,
        // the expansion hint on the issued tokens differing from the plain whitespace split. Charging
        // a carrier that never appears clipped responses whose real echo was inside the budget all
        // along; both halves of that were found by the final review.
        //
        // The omission RESERVE is not conditioned this finely: it is charged on every clipped path,
        // including one where `hasMore` is false and omittedQueryCharacters will not be written. That
        // over-charges by about thirty bytes in that case. Left as is deliberately -- it errs toward
        // a smaller response, and conditioning a reserve on the outcome it is reserving for is the
        // circularity that made the earlier no-clip check wrong.
        int expansionOverhead = issuedExpansion.isEmpty() ? 0 : EXPANSION_FIXED_BYTES;
        int followupOverhead = hasMore ? FOLLOWUP_FIXED_BYTES : 0;
        int followupNeed = hasMore ? EnvelopeEchoBounds.wireBytes(echoSource) : 0;
        EnvelopeEchoBounds.EchoAllowance echoAllowance = EnvelopeEchoBounds.allowance(
                effective.maxResponseSize(), boundedBytes,
                followupOverhead, followupNeed, EnvelopeEchoBounds.wireBytes(EnvelopeEchoBounds.QUERY_PLACEHOLDER),
                expansionOverhead, issuedExpansion.isEmpty() ? 0 : EXPANSION_CLIP_SURCHARGE,
                expansionWireBytes(issuedExpansion));

        // ALL OR NOTHING, and this is a correctness rule rather than a simplification.
        //
        // followupQuery is formatted as a command: search '<query>' --cursor <pageInfo.cursor>. A
        // TRUNCATED query in that string is not a shorter command, it is a WRONG one --
        // SearchCursorCodec.fingerprint folds the query into the cursor fingerprint, and on a
        // mismatch decodeSearchCursor silently returns offset 0 with a warning. An agent that did
        // what the field says would get page one, forever. The final review found this; the earlier
        // argument that the field is "symbolic" covered only the cursor half of the string.
        //
        // So when the echo does not fit, the query half becomes a placeholder too -- exactly how the
        // field already treats the cursor, whose value it names rather than embeds. The caller still
        // has its own query and pageInfo.cursor still carries the real cursor, so paging is intact.
        String followupEcho = echoAllowance.followupEchoFits() ? echoSource : EnvelopeEchoBounds.QUERY_PLACEHOLDER;
        // null, never 0: the response serializer strips null but preserves 0 as a number, so a zero
        // here would append a key to every unclipped response and change bytes this feature must not.
        Integer omittedQueryCharacters = hasMore && !echoAllowance.followupEchoFits()
                ? echoSource.codePointCount(0, echoSource.length())
                : null;

        ContinuationMetadata continuation = hasMore || responseSizeTruncated
                ? new ContinuationMetadata(SearchCursorCodec.encode(new SearchCursor(SearchCursor.CURRENT_VERSION,
                generationId, fingerprint, nextOffset)), nextOffset, hasMore
                // Feature 131 (FR-007): name the canonical cursor field explicitly. pageInfo.cursor is the
                // single canonical continuation cursor (130 FR-020 dropped the duplicate from continuation);
                // this symbolic pointer tells the agent where to read it WITHOUT re-embedding the value.
                ? "search '" + followupEcho + "' --cursor <pageInfo.cursor>"
                : null,
                List.of("raise min_score", "filter artifact kind", "lower max_results"), hasMore,
                responseSizeTruncated ? List.of("RESPONSE_TRUNCATED_AT_ITEM_BOUNDARY") : List.of(),
                omittedQueryCharacters)
                : null;
        List<String> handles = bounded.stream().map(RankedResult::artifactId).toList();
        List<String> responseDiagnostics = new ArrayList<>(cursorState.diagnostics().stream()
                .map(Diagnostic::code).toList());
        // Feature 385: one code per applied bound, so an agent reading only the code list learns WHICH
        // expansion was cut. The counts ride the response's queryBounds component.
        for (io.effective.retrieval.core.api.model.QueryBound bound : appliedQueryBounds) {
            if (!responseDiagnostics.contains(bound.reason())) {
                responseDiagnostics.add(bound.reason());
            }
        }
        // Feature 091a (C3): surface the invalid-testScope warning (detected at the MCP/CLI boundary)
        // ahead of the heuristic diagnostics, so the agent sees that its scope filter was ignored.
        if (invalidTestScope && !responseDiagnostics.contains(SearchDiagnosticCodes.INVALID_TEST_SCOPE)) {
            responseDiagnostics.add(SearchDiagnosticCodes.INVALID_TEST_SCOPE);
        }
        // Feature 289 (FR-013/FR-016): surface the invalid-minConfidence warning (an unrecognized
        // minConfidence value detected at the MCP/CLI parse boundary; the effective controls already
        // fell back to no floor). Mirrors the invalidTestScope precedent immediately above.
        if (invalidMinConfidence && !responseDiagnostics.contains(SearchDiagnosticCodes.INVALID_MIN_CONFIDENCE)) {
            responseDiagnostics.add(SearchDiagnosticCodes.INVALID_MIN_CONFIDENCE);
        }
        // Feature 289 (FR-014/FR-016): surface the invalid-phase warning (at least one unrecognized
        // phaseFilter/--phase token dropped at the parse boundary; recognized tokens still apply). ONE
        // stable code regardless of how many tokens were unknown.
        if (invalidPhase && !responseDiagnostics.contains(SearchDiagnosticCodes.INVALID_PHASE)) {
            responseDiagnostics.add(SearchDiagnosticCodes.INVALID_PHASE);
        }
        // Feature 091b (T021, C1): surface the invalid-pathFilter warning (malformed/leading-slash globs
        // dropped at the service boundary). ONE stable code regardless of how many globs were malformed.
        if (invalidPathFilter && !responseDiagnostics.contains(SearchDiagnosticCodes.INVALID_PATH_FILTER)) {
            responseDiagnostics.add(SearchDiagnosticCodes.INVALID_PATH_FILTER);
        }
        // Feature 280 (FR-013 / D8): surface the graph-expansion skip (no/stale snapshot) vs ran-but-empty
        // (healthy snapshot, zero qualifying neighbours) distinction as a FIXED diagnostic code. Only set
        // when graphExpand=true; when GRAPH rows were appended, neither code is emitted (the rows ARE the
        // signal). Never emitted when graphExpand=false (SC-001 byte-identity).
        if (graphExpansionDiagnostic != null && !responseDiagnostics.contains(graphExpansionDiagnostic)) {
            responseDiagnostics.add(graphExpansionDiagnostic);
        }
        // Feature 310 (FR-015d): report the placement that ACTUALLY ran, so an agent can account for
        // the order it received. Gated on `placement != null` — which is set only when placement ran
        // — so the expansion-off, stale-snapshot and empty-appendix paths add nothing and stay
        // byte-identical to the pre-feature build (FR-008a). Same carrier as 280/295/299/309: a fixed
        // diagnostic code plus a structured refinement hint, never a new envelope field.
        if (placement != null
                && !responseDiagnostics.contains(SearchDiagnosticCodes.APPENDIX_PLACEMENT_APPLIED)) {
            responseDiagnostics.add(SearchDiagnosticCodes.APPENDIX_PLACEMENT_APPLIED);
        }
        // Feature 311 (FR-021): same carrier, same gate shape. `tieBreakRule != null` exactly when a
        // NON-EMPTY appendix was produced under it, so the expansion-off, unusable-snapshot and
        // empty-appendix paths add nothing and stay byte-identical to the pre-feature build (FR-010).
        if (tieBreakRule != null
                && !responseDiagnostics.contains(SearchDiagnosticCodes.TIE_BREAK_APPLIED)) {
            responseDiagnostics.add(SearchDiagnosticCodes.TIE_BREAK_APPLIED);
        }
        // Feature 364 (FR-004): report the WINDOW that actually ran. Gated on `appendixWindow != null`
        // — set exactly when expansion RAN — which is deliberately WIDER than the two gates above:
        // those two can only have influenced a response that produced appendix rows, whereas the cut
        // runs on every expansion-on request, so a caller who asked for `additive` is told which window
        // served its page even when the answer is "nothing to add". The expansion-off and
        // expansion-skipped paths add nothing and stay byte-identical to the pre-feature build.
        //
        // AND on a response with something to report — see `windowHasSomethingToReport` above. On an
        // empty page with nothing withheld there is no page to describe and no loss to disclose:
        // `rowsBeyondRequested` would be 0 and the affirmation vacuously true, so the diagnostic would
        // assert a monotonicity guarantee about nothing. Two existing suites pin that shape — a blank
        // query and an over-constrained one must answer with their own root cause AND NOTHING ELSE.
        if (windowHasSomethingToReport
                && !responseDiagnostics.contains(SearchDiagnosticCodes.APPENDIX_WINDOW_APPLIED)) {
            responseDiagnostics.add(SearchDiagnosticCodes.APPENDIX_WINDOW_APPLIED);
        }
        // Feature 295 (FR-008/RC-004): the recall floor re-banded lexical hits — one bounded code when
        // floored rows survive post-filters. Gated on suppression.floored(), not the request flag (US3).
        if (recallFloorKeptCount > 0
                && !responseDiagnostics.contains(SearchDiagnosticCodes.BM25_RECALL_FLOOR_APPLIED)) {
            responseDiagnostics.add(SearchDiagnosticCodes.BM25_RECALL_FLOOR_APPLIED);
        }
        // Feature 299 (FR-011/C1): whenever subjectSeed is on, emit EXACTLY ONE subject_seed code —
        // INDEPENDENT of the expansion gate (a subjectSeed-only no-op still reports). applied when >=1
        // subject resolved distinctively (even if expansion is off ⇒ expansionActive=false,injectedCount=0);
        // no_subject when none resolved. Never emitted when the control is off (byte-identity).
        if (effective.subjectSeed() && subjectSeeds != null) {
            String subjectSeedCode = subjectSeeds.hasSubjects()
                    ? SearchDiagnosticCodes.SUBJECT_SEED_APPLIED
                    : SearchDiagnosticCodes.SUBJECT_SEED_NO_SUBJECT;
            if (!responseDiagnostics.contains(subjectSeedCode)) {
                responseDiagnostics.add(subjectSeedCode);
            }
        }
        // Feature 309 (FR-014): whenever memberSeed is on, emit EXACTLY ONE member_seed code — never
        // zero, never two — INDEPENDENT of the expansion gate, so `expansion_off` and
        // `snapshot_unavailable` can be reported at all. Never emitted when the control is off, so the
        // default path stays byte-identical.
        SubjectMemberSeedExpander.Outcome memberSeedOutcome = null;
        if (effective.memberSeed()) {
            memberSeedOutcome = SubjectMemberSeedExpander.outcome(effective, memberSeedSnapshotAvailable,
                    subjectSeeds == null ? List.of() : subjectSeeds.subjects(), memberSeeds);
            String memberSeedCode = memberSeedOutcome.applied()
                    ? SearchDiagnosticCodes.MEMBER_SEED_APPLIED
                    : SearchDiagnosticCodes.MEMBER_SEED_NOT_APPLIED;
            if (!responseDiagnostics.contains(memberSeedCode)) {
                responseDiagnostics.add(memberSeedCode);
            }
        }
        // Feature 402 (FR-013): exactly one subject_anchor.* code whenever the control is on and the lexical
        // block was reached — decided on the served order, never on the step alone.
        if (anchorServed != null && !responseDiagnostics.contains(anchorServed.diagnosticCode())) {
            responseDiagnostics.add(anchorServed.diagnosticCode());
        }
        // Feature 506 (FR-006): exactly one doc_sink.* code whenever the control is on and the block was reached.
        if (docSink != null && !responseDiagnostics.contains(docSink.diagnosticCode())) {
            responseDiagnostics.add(docSink.diagnosticCode());
        }
        // Feature 508 (FR-003): exactly one bm25_tail.* code whenever the control is on and the lane was reached.
        if (bm25Tail != null && !responseDiagnostics.contains(bm25Tail.diagnosticCode())) {
            responseDiagnostics.add(bm25Tail.diagnosticCode());
        }
        // Feature 226 (T011, D-REV3): boolean path-exclusion probe. When the primary result is empty,
        // generation is FRESH, and a satisfiable pathFilter is present, re-run the candidate search with
        // ONLY pathFilter stripped (kind/module/structured filters retained) through the SAME
        // Bm25SuppressionPolicy; the signal fires iff the post-suppression probe result is non-empty.
        // Gated so the probe NEVER runs on the results-returned hot path (AC7) or when an authoritative
        // branch (truncated/stale/bm25-suppressed) already owns the empty result (FR-011/FR-012).
        boolean pathExcludedAll = pathExcludedAllProbe(query, kindFilter, moduleFilter, effective,
                pathPartition.valid(), ranked, bm25Suppressed, responseSizeTruncated);
        // Feature 407 (FR-014): the resolver's outcome is an input to the BM25 advisory — the same
        // condition the subject_seed.applied hint above is emitted under.
        boolean subjectResolved = effective.subjectSeed() && subjectSeeds != null && subjectSeeds.hasSubjects();
        responseDiagnostics.addAll(responseDiagnostics(query, kindFilter, moduleFilter, effective, ranked, bounded,
                responseSizeTruncated, bm25Suppressed, pathExcludedAll, subjectResolved));
        List<RefinementHint> refinementHints = refinementHints(query, bounded, continuation, effective, kindFilter,
                responseSizeTruncated, issuedExpansion, echoAllowance.expansionEntryBytes());
        // Feature 226 (T012): the path-exclusion hint rides the second carrier. The refinementHints(...)
        // assembly early-returns on an empty visible page (the triggering path is always empty), so the
        // hint is appended HERE under the SAME probe predicate, keeping both carriers consistent.
        if (pathExcludedAll) {
            List<String> sortedValidGlobs = pathPartition.valid().stream().sorted().toList();
            List<RefinementHint> withPathHint = new ArrayList<>(refinementHints);
            withPathHint.add(new RefinementHint(SearchDiagnosticCodes.PATH_EXCLUDED_ALL,
                    Map.of("pathFilter", List.of()),
                    new RetrievalFailureDiagnosticService().pathExcludedAll(sortedValidGlobs).message()));
            refinementHints = withPathHint;
        }
        // Feature 295 (FR-008): refinement hint carries {query, keptCount} for agent inspectability.
        if (recallFloorKeptCount > 0) {
            List<RefinementHint> withRecallFloorHint = new ArrayList<>(refinementHints);
            // Feature 390 (FR-011a): the issued-term reference replaces the raw query embed.
            Map<String, Object> recallFloorData = new LinkedHashMap<>(hintQueryReference(issuedForHints));
            recallFloorData.put("keptCount", recallFloorKeptCount);
            withRecallFloorHint.add(new RefinementHint(SearchDiagnosticCodes.BM25_RECALL_FLOOR_APPLIED,
                    recallFloorData,
                    new RetrievalFailureDiagnosticService().bm25RecallFloorApplied(query, recallFloorKeptCount)
                            .message()));
            refinementHints = withRecallFloorHint;
        }
        // Feature 299 (FR-011/SC-003): the subject_seed hint carries the structured payload so the agent
        // can audit which subjects seeded and which shape-gated tokens were skipped and why. applied =>
        // {query, subjectIds, injectedCount, expansionActive, skips}; no_subject => {query, skips}.
        if (effective.subjectSeed() && subjectSeeds != null) {
            // Feature 390: a skip's tokenSurface is caller text too, and the LIST is the carrier -- a
            // 208,007-code-point report yields thousands of small subject-shaped tokens, each under
            // any per-entry cap, together a second copy of the query (measured: 12 KB of a 10,000-cp
            // query survived a per-entry bound). So the list is fitted whole-entries-first under the
            // same byte budget the term reference uses, and the rest is counted, never carried.
            List<Map<String, Object>> allSkips = new ArrayList<>();
            for (SubjectSeedResolver.SubjectSeedSkip skip : subjectSeeds.skips()) {
                Map<String, Object> entry = new LinkedHashMap<>();
                entry.put("tokenSurface", skip.tokenSurface());
                entry.put("reason", skip.reason().name());
                allSkips.add(entry);
            }
            List<Map<String, Object>> skipPayload = EnvelopeEchoBounds.fitEntries(allSkips,
                    AgentSearchReadModel::skipWireCost,
                    io.effective.retrieval.core.runtime.shaping.HintQueryTerms.HINT_TERM_BUDGET);
            int skipsOmitted = allSkips.size() - skipPayload.size();
            Map<String, Object> data = new LinkedHashMap<>(hintQueryReference(issuedForHints));
            List<RefinementHint> withSubjectSeedHint = new ArrayList<>(refinementHints);
            if (subjectSeeds.hasSubjects()) {
                data.put("subjectIds", subjectSeeds.subjects().stream()
                        .map(SubjectSeedResolver.ResolvedSubject::artifactId).toList());
                data.put("injectedCount", subjectInjectedCount);
                data.put("expansionActive", subjectExpansionActive);
                data.put("skips", skipPayload);
                if (skipsOmitted > 0) {
                    data.put("skipsOmitted", skipsOmitted);
                }
                withSubjectSeedHint.add(new RefinementHint(SearchDiagnosticCodes.SUBJECT_SEED_APPLIED, data,
                        "Subject-seeded graph expansion resolved " + subjectSeeds.subjects().size()
                                + " subject(s); injected " + subjectInjectedCount + " neighbour row(s)."
                                + (subjectExpansionActive ? "" : " Enable graphExpand/implExpand to seed.")));
            } else {
                data.put("skips", skipPayload);
                if (skipsOmitted > 0) {
                    data.put("skipsOmitted", skipsOmitted);
                }
                withSubjectSeedHint.add(new RefinementHint(SearchDiagnosticCodes.SUBJECT_SEED_NO_SUBJECT, data,
                        "No identifier-shaped query token resolved distinctively to a subject."));
            }
            refinementHints = withSubjectSeedHint;
        }
        // Feature 309 (FR-014): the member_seed hint carries the structured payload — applied =>
        // {query, subjectIds, memberSeedCount, injectedCount}; not_applied => {query, reason} plus
        // subjectIds when a subject set exists. The reason names the ONE flag worth changing.
        if (memberSeedOutcome != null) {
            Map<String, Object> data = new LinkedHashMap<>(hintQueryReference(issuedForHints));
            if (subjectSeeds != null && subjectSeeds.hasSubjects()) {
                data.put("subjectIds", subjectSeeds.subjects().stream()
                        .map(SubjectSeedResolver.ResolvedSubject::artifactId).toList());
            }
            List<RefinementHint> withMemberSeedHint = new ArrayList<>(refinementHints);
            if (memberSeedOutcome.applied()) {
                data.put("memberSeedCount", memberSeeds.size());
                data.put("injectedCount", memberInjectedCount);
                withMemberSeedHint.add(new RefinementHint(SearchDiagnosticCodes.MEMBER_SEED_APPLIED, data,
                        "Member-aware subject seeding seeded " + memberSeeds.size()
                                + " declared member(s); injected " + memberInjectedCount
                                + " neighbour row(s)."));
            } else {
                data.put("reason", memberSeedOutcome.reason());
                withMemberSeedHint.add(new RefinementHint(SearchDiagnosticCodes.MEMBER_SEED_NOT_APPLIED,
                        data, "Member-aware subject seeding did not apply: " + memberSeedOutcome.reason()
                                + "."));
            }
            refinementHints = withMemberSeedHint;
        }
        // Feature 402 (FR-014): the hint names what moved (ids, resolution variant, from/to ranks in the
        // post-filter lexical frame) or why nothing did; the payload is fitted to the same echo budget the
        // subject-seed skip list uses, and the step owns every decision so the wiring here is one line each.
        if (anchorServed != null) {
            List<RefinementHint> withAnchorHint = new ArrayList<>(refinementHints);
            withAnchorHint.add(new RefinementHint(anchorServed.diagnosticCode(),
                    anchorServed.hintPayload(hintQueryReference(issuedForHints),
                            io.effective.retrieval.core.runtime.shaping.HintQueryTerms.HINT_TERM_BUDGET),
                    anchorServed.message()));
            refinementHints = withAnchorHint;
        }
        // Feature 506 (FR-006): what the sink moved, or the one reason it did not.
        if (docSink != null) {
            List<RefinementHint> withDocSinkHint = new ArrayList<>(refinementHints);
            withDocSinkHint.add(new RefinementHint(docSink.diagnosticCode(),
                    docSink.hintPayload(hintQueryReference(issuedForHints)), docSink.message()));
            refinementHints = withDocSinkHint;
        }
        // Feature 508 (FR-003): how many rows the tail added, or the one reason it added none.
        if (bm25Tail != null) {
            List<RefinementHint> withTailHint = new ArrayList<>(refinementHints);
            withTailHint.add(new RefinementHint(bm25Tail.diagnosticCode(),
                    bm25Tail.hintPayload(hintQueryReference(issuedForHints)), bm25Tail.message()));
            refinementHints = withTailHint;
        }
        // Feature 310 (FR-015d): the placement hint carries {strategy}, plus the EFFECTIVE offset and
        // budget when reserved-budget is active. Under `trailing` those two keys are ABSENT rather
        // than null — that strategy has no such parameters, and emitting placeholders would invite a
        // golden to assert them.
        if (placement != null) {
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("strategy", placement.name());
            // FR-015d: parameters come from the STRATEGY, not from an instanceof ladder here. A new
            // strategy with its own parameters reports them by overriding reportedParameters — the
            // service is not a place that has to learn about it.
            data.putAll(placement.reportedParameters(effective.maxResults()));
            String message = placement.describePlacement(effective.maxResults());
            List<RefinementHint> withPlacementHint = new ArrayList<>(refinementHints);
            withPlacementHint.add(new RefinementHint(
                    SearchDiagnosticCodes.APPENDIX_PLACEMENT_APPLIED, data, message));
            refinementHints = withPlacementHint;
        }
        // Feature 311 (FR-021/FR-022): the tie-break hint carries {rule, considered, returned}.
        //
        // Emitted whenever a NON-EMPTY appendix was produced — not only when a bounded selection
        // truncated, and not only on a score plateau. A diagnostic that appeared only when the rule
        // happened to bind would leave a reader unable to tell "not truncated" from "not implemented".
        //
        // `rule` is the rule that RAN. Under FR-011 an unrecognised name resolves to the default, so
        // the requested and effective names can differ and the agent must be told which ordering
        // produced the rows it is reading.
        //
        // `considered` vs `returned` is the honesty pair: it is the first signal in this response that
        // says a bounded appendix IS bounded. Twenty-five rows drawn from 295 equally-scoring
        // candidates is a materially different situation from 25 drawn from 25, and nothing said so
        // before this feature.
        if (tieBreakRule != null) {
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("rule", tieBreakRule.name());
            data.put("considered", tieBreakConsidered);
            data.put("returned", tieBreakReturned);
            List<RefinementHint> withTieBreakHint = new ArrayList<>(refinementHints);
            withTieBreakHint.add(new RefinementHint(SearchDiagnosticCodes.TIE_BREAK_APPLIED, data,
                    tieBreakConsidered > tieBreakReturned
                            ? "Graph appendix ordered by '" + tieBreakRule.name() + "': returned "
                                    + tieBreakReturned + " of " + tieBreakConsidered
                                    + " qualifying candidates."
                            : "Graph appendix ordered by '" + tieBreakRule.name() + "': all "
                                    + tieBreakReturned + " qualifying candidate(s) returned."));
            refinementHints = withTieBreakHint;
        }
        // Feature 364 (FR-005/FR-007/FR-007a): the window hint carries {window, rowsBeyondRequested},
        // plus {monotonicityAffirmed} under `additive` only — and, when that affirmation is false,
        // {withheldCount} and an actionable {recovery}.
        //
        // `monotonicityAffirmed` is ABSENT under `reserved` rather than guessed. A `true` there would
        // be a false claim — that window evicts base-arm rows by design, which is the whole defect this
        // feature exists to fix — and a `false` would violate the contract that only a response-size
        // ceiling may set it false. There is no honest value to put in the field, so it is not put.
        //
        // `rowsBeyondRequested` is reported as 0 rather than omitted when nothing was added: a reader
        // must be able to distinguish "no rows beyond the request" from "this response does not say".
        // The SAME gate as the diagnostic code above, deliberately: a hint whose code is absent from
        // the diagnostics list is an inconsistent envelope, and the first version of this feature had
        // exactly that split until a test caught it.
        if (windowHasSomethingToReport) {
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("window", appendixWindow.name());
            data.put("rowsBeyondRequested", rowsBeyondRequested);
            String message;
            if (AdditiveWindow.NAME.equals(appendixWindow.name())) {
                data.put("monotonicityAffirmed", monotonicityAffirmed);
                if (!monotonicityAffirmed) {
                    data.put("withheldCount", withheldCount);
                    data.put("recovery", "raise maxResponseSize, follow the continuation cursor, "
                            + "or set appendixWindow=reserved");
                    message = "Appendix window 'additive': the response-size limit withheld "
                            + withheldCount + " row(s), so rows the expansion-off posture would have "
                            + "served may be missing from this page.";
                } else {
                    message = "Appendix window 'additive': " + rowsBeyondRequested
                            + " row(s) served beyond the requested " + effective.maxResults()
                            + "; no row the expansion-off posture would have served was evicted.";
                }
            } else {
                message = "Appendix window '" + appendixWindow.name()
                        + "': graph appendix rows are taken from the requested " + effective.maxResults()
                        + " result(s). Set appendixWindow=additive to have them added instead.";
            }
            List<RefinementHint> withWindowHint = new ArrayList<>(refinementHints);
            withWindowHint.add(new RefinementHint(
                    SearchDiagnosticCodes.APPENDIX_WINDOW_APPLIED, data, message));
            refinementHints = withWindowHint;
        }
        // Feature 257 (T013, B; FR-004): the get_architecture hint rides the second carrier, COUPLED to
        // attach point A's ownership decision — appended IFF the assembled responseDiagnostics actually
        // CONTAINS the new code (true exactly when A's full precedence gate let it through). Re-deriving
        // the blank+empty predicate here would leak the hint when a higher-precedence branch (notably
        // stale generation) already owns the empty result. responseDiagnostics is fully populated above,
        // so contains(...) is the single source of truth, making "hint present IFF code present" structural.
        // Feature 317 (FR-007): the not-indexed code travels with its remediation, so an agent that
        // learns its project is unindexed also learns the command. Keyed off responseDiagnostics
        // membership — the same "hint present IFF code present" structure feature 257 established,
        // rather than re-deriving the gate here where it could drift.
        if (responseDiagnostics.contains(SearchDiagnosticCodes.NOT_INDEXED)) {
            List<RefinementHint> withIndexHint = new ArrayList<>(refinementHints);
            withIndexHint.add(new RefinementHint(SearchDiagnosticCodes.NOT_INDEXED,
                    Map.of("tool", "index_project"),
                    new RecoveryHintBuilder().indexProject().reason()));
            refinementHints = withIndexHint;
        }
        if (responseDiagnostics.contains(SearchDiagnosticCodes.EMPTY_QUERY_NO_ENUMERATION)) {
            List<RefinementHint> withEnumerationHint = new ArrayList<>(refinementHints);
            withEnumerationHint.add(new RefinementHint(SearchDiagnosticCodes.EMPTY_QUERY_NO_ENUMERATION,
                    Map.of("tool", "get_architecture"),
                    new RetrievalFailureDiagnosticService().emptyQueryNoEnumeration().message()));
            refinementHints = withEnumerationHint;
        }
        // Feature 507 (FR-006): the grounding is decided once, here, and both the payload's noExactMatch (which
        // keys on this same field) and the resolve pointer below read that one result. The pointer is appended
        // after every merge-base hint, only for a whitespace-free executed query that fits a patch string, so it
        // can never trip RefinementHint's size guard; a longer token keeps the marker and loses only the pointer.
        // Not on an unusable index (retrieval.not_indexed): resolve_symbol answers that with index_unavailable,
        // so the pointer would lead nowhere; the marker, 369's predicate, still stands.
        // Amendment A1 (FR-001b): 369 is token-level, so on a real index (methods and fields named after common
        // words) it is silent on a mistyped class name. The name arm asks the resolver resolve_symbol serves,
        // only for a single ungrounded name on a bound, usable index whose whole ranked result holds no identity
        // row (EXACT/PROBE: the request matched an identifier, in a form the resolver may not parse). The arm
        // always emits the pointer, which is how the payload and the CLI learn it fired. A1.1: only for an
        // identifier-shaped name (a form the resolver reads as typed; a file name, path, id, annotation or
        // `Type.m()` spelling is parsed as something else), never when an indexed source file has that name (asked
        // of the index: on a real index the class's own row is often not ranked), and only when the resolver
        // answered from the generation this page serves.
        QueryGrounding grounding = queryGrounding(query, responseGeneration);
        String pointerName = query == null ? "" : query.strip();
        boolean pointerShaped = !pointerName.isEmpty() && pointerName.chars().noneMatch(Character::isWhitespace)
                && pointerName.getBytes(java.nio.charset.StandardCharsets.UTF_8).length
                        <= RefinementHint.MAX_PATCH_STRING_BYTES;
        boolean usableIndex = !responseDiagnostics.contains(SearchDiagnosticCodes.NOT_INDEXED);
        boolean nameAbsent = grounding == null && pointerShaped && usableIndex && responseGeneration != null
                && identifierShaped(pointerName)
                && java.util.stream.Stream.concat(identityScope.stream(), ranked.stream())
                        .noneMatch(row -> row.matchPhase() == MatchPhase.EXACT
                                || row.matchPhase() == MatchPhase.PROBE)
                && !callbacks.sourceFilePresent(pointerName)
                && resolverSaysNoMatch(pointerName, responseGeneration);
        if ((grounding != null || nameAbsent) && usableIndex) {
            String name = pointerName;
            if (pointerShaped) {
                Map<String, Object> patch = new java.util.LinkedHashMap<>();
                patch.put("tool", "resolve_symbol");
                patch.put("name", name);
                List<RefinementHint> withPointer = new ArrayList<>(refinementHints);
                withPointer.add(new RefinementHint(SearchDiagnosticCodes.NO_EXACT_MATCH, patch,
                        "resolve_symbol on this name returns nearMisses (up to 5 indexed names within edit "
                                + "distance 2, each with its distance) and tokenNearMisses (up to 5 indexed names "
                                + "built from pieces of this name, each with the pieces it adds)."));
                refinementHints = withPointer;
            }
        }
        // Feature 083: tool-class omittedCount for the offset-cursor search tool = total − nextOffset
        // (a single oversized item is permanently SKIPPED, so it is DROPPED via the
        // RESPONSE_TRUNCATED_AT_ITEM_BOUNDARY diagnostic, NOT counted as cursor-retrievable).
        int searchByteEstimate = effective.detailLevel() != DetailLevel.FULL
                ? ResponseEstimator.conciseSearchBytes(bounded)
                : ResponseEstimator.searchBytes(bounded);
        PageInfo pageInfo = new PageInfo(ranked.size(), bounded.size(), hasMore,
                ranked.size() - nextOffset,
                continuation == null ? null : continuation.cursor(),
                searchByteEstimate, ResponseEstimator.tokens(searchByteEstimate));
        // Feature 516 (FR-001, FR-002, FR-005): the same decision that set 507's carriers above (queryGrounding and
        // the pointer, which nameAbsent implies) also sets the summary and the confidence basis, here, once. A
        // marked page counts only the rows the request matched: a GRAPH row's band is its relation's, not a match.
        // The payload's excludedGraphRows is the difference this leaves (ResponseConfidenceCalculator.uncountedRows).
        boolean noExactMatch = grounding != null || nameAbsent;
        String summary = bounded.size() + " ranked result(s)" + (noExactMatch ? NO_EXACT_MATCH_SUMMARY_SUFFIX : "");
        return new AgentNavigationResponse<>(generationId, bounded, summary, handles,
                responseSizeTruncated, boundedBytes, continuation, responseDiagnostics,
                noExactMatch ? ResponseConfidenceCalculator.fromRequestMatchedRows(bounded)
                        : ResponseConfidenceCalculator.fromRankedResults(bounded),
                refinementHints, pageInfo, null, grounding, null, appliedQueryBounds);
    }

    /**
     * Feature 392 (ROADMAP #294, research D2): the refusal page for a query above
     * {@link QueryGuardBounds#CEILING} -- the bounded-empty envelope 091b serves for an unsatisfiable
     * {@code pathFilter} and 257 serves for a blank query, carrying
     * {@link SearchDiagnosticCodes#QUERY_CEILING_EXCEEDED} and exactly one coupled hint.
     *
     * <p>Built here, beside its two precedents, rather than in {@code RetrievalService}, so the page
     * has one author. Nothing about the query enters this method except its length: the hint's
     * {@code suggestedPatch} is two integers, its {@code expectedEffect} is the ONE authored sentence
     * from {@link RetrievalFailureDiagnosticService#queryCeilingExceeded(int, int)} (the same inline
     * factory path 257 uses above, so the wire and the factory cannot drift), and no field carries any
     * part of the query text (390 FR-010). No reduction, grounding or bounds record: a refusal
     * executes nothing and MUST NOT read as a partial application (385's rule; FR-005).
     *
     * <p>A page, not an error, on purpose: the two surfaces render the same page (parity by
     * construction), and the benchmark COUNTS a zero-row page against the arm while it EXCLUDES an
     * error row from every paired comparison -- the exclusion trap recorded on {@code slice-v1-002}.
     */
    AgentNavigationResponse<RankedResult> refuseOverCeiling(int actualCodePoints) {
        String responseGeneration = callbacks.responseGeneration();
        // Insertion-ordered, deliberately, and this IS the wire order. RefinementHint's constructor
        // rewraps the patch as unmodifiableMap(new LinkedHashMap<>(patch)) -- never an order-less map --
        // so MapOrderCanonicalizer copies the handed order verbatim and cannot sort it (386's and 390's
        // reviews both measured exactly this on hint payloads). A `Map.of` here would put a per-JVM salted
        // order on the wire, and MCP/CLI parity could not see it (one JVM, one salt).
        // QueryCeilingRefusalTest pins the serialized key order.
        Map<String, Object> patch = new java.util.LinkedHashMap<>();
        patch.put("queryCeilingCodePoints", QueryGuardBounds.CEILING);
        patch.put("queryCodePoints", actualCodePoints);
        return boundedRefusal(responseGeneration, new RefinementHint(
                SearchDiagnosticCodes.QUERY_CEILING_EXCEEDED, patch,
                new RetrievalFailureDiagnosticService()
                        .queryCeilingExceeded(QueryGuardBounds.CEILING, actualCodePoints).message()));
    }

    private static AgentNavigationResponse<RankedResult> boundedRefusal(String responseGeneration,
            RefinementHint hint) {
        String genId = responseGeneration == null ? "not-indexed" : responseGeneration;
        PageInfo emptyPage = new PageInfo(0, 0, false, 0, null, 0, 0);
        return new AgentNavigationResponse<>(genId, List.of(), "0 ranked result(s)", List.of(),
                false, 0, null, List.of(hint.reason()),
                ResponseConfidenceCalculator.fromRankedResults(List.of()), List.of(hint), emptyPage);
    }

    /**
     * Feature 369 (FR-005/FR-017, branch D1) — the grounding signal, or {@code null}.
     *
     * <p><strong>Computed HERE and not inside {@link #responseDiagnostics}.</strong> Every branch of
     * that method returns early — the {@code truncated} branch, the non-{@code CURRENT} freshness
     * branch, the {@code bm25Suppressed} empty branch, and the whole {@code ranked.isEmpty()} family
     * — and the C-A advisory is the last thing that method can reach, so it is bounded by exactly
     * that chain. Populating this key there would omit it on a zero-row or truncated page <em>even
     * when the signal fires</em>, which is the C-A limitation this feature was built to price,
     * reintroduced by the fix. (Branches are named rather than cited by line: the transcribed
     * {@code :1321-1377} citations that stood here had already drifted, which is the same defect
     * FR-014's {@code predicateVersion} stamp was rebuilt to avoid.)
     *
     * <p><strong>The predicate is EXISTENTIAL: non-empty AND none resolves.</strong> Not "any token
     * unresolved" — that universal form fired on 347 of the same 476 measured queries where this one
     * fired on 0, and it measures presence of an unfamiliar sub-token rather than grounding. The
     * non-emptiness conjunct is load-bearing: "zero of zero resolved" is vacuously true, and a fire
     * there would be the signal asserting a lack while having examined no token at all.
     *
     * <p>The split is the SAME {@link Bm25SuppressionPolicy#distinctiveQueryTokens} call the
     * measurement used — a call into production, never a second implementation of it.
     *
     * <p><strong>A NULL generation is a silence, and the parameter is the raw
     * {@code responseGeneration} rather than the {@code "not-indexed"} placeholder every other key on
     * this path carries.</strong> With no index bound, {@code identifierPresent} returns {@code false}
     * for every token ({@code LuceneArtifactSearch.java:505-507}, the {@code !indexPresent()} arm), so
     * the existential predicate is satisfied by <em>every</em> distinctive query — and the signal would
     * be asserting a grounding absence from the absence of an index, the one state in which it has
     * examined nothing. The measured {@code FA = 0/400} says nothing about it either: D-else refuses
     * any run whose freshness is not {@code CURRENT}, so this state was excluded from the population by
     * construction. {@code "not-indexed"} is also not a named generation, which FR-002's referent
     * requirement demands of every sentence this key licenses.
     */
    /**
     * Amendment A1: the resolver resolve_symbol serves, asked for {@code name} with no kind, says no_match, from
     * the generation this page serves (A1.1: a generation swap between the two reads claims nothing).
     */
    private boolean resolverSaysNoMatch(String name, String responseGeneration) {
        ResolveSymbolOutcome outcome = callbacks.resolveSymbol(new ResolveSymbolRequest(name, null, 1));
        return outcome != null && outcome.variant() == ResolveSymbolOutcome.Variant.NONE
                && responseGeneration.equals(outcome.generationId())
                && outcome.diagnostics().stream().anyMatch(d -> io.effective.retrieval.core.runtime.service.resolve
                        .ResolveDiagnosticCodes.NO_MATCH.equals(d.code()));
    }

    /**
     * Amendment A1.1: a name the resolver reads as typed. Dot-joined Java identifier segments without {@code $},
     * optionally one
     * {@code #member} with an optional {@code (...)} signature tail of identifier, dot, comma, bracket and
     * generic characters. Everything else (paths, ids, {@code ::}, {@code @}, {@code Type.m()}) is parsed by the
     * resolver as some other name, so its NONE would not be about what the caller typed.
     */
    static boolean identifierShaped(String name) {
        int hash = name.indexOf('#');
        if (!dottedIdentifier(hash < 0 ? name : name.substring(0, hash))) {
            return false;
        }
        if (hash < 0) {
            return true;
        }
        String member = name.substring(hash + 1);
        int paren = member.indexOf('(');
        if (paren >= 0) {
            if (!member.endsWith(")") || !member.substring(paren + 1, member.length() - 1).chars()
                    .allMatch(c -> Character.isJavaIdentifierPart(c) || ".,[]<>?".indexOf(c) >= 0)) {
                return false;
            }
            member = member.substring(0, paren);
        }
        return dottedIdentifier(member) && member.indexOf('.') < 0;
    }

    private static boolean dottedIdentifier(String text) {
        if (text.isEmpty()) {
            return false;
        }
        for (String segment : text.split("\\.", -1)) {
            // `$` is excluded: ER stores a nested type as Outer.Inner, so Outer$Inner (a binary name, from a
            // stack trace or a .class file) is a spelling the resolver reads as some other name (A1.1, Opus r2).
            if (segment.isEmpty() || !Character.isJavaIdentifierStart(segment.charAt(0)) || segment.indexOf('$') >= 0
                    || !segment.chars().allMatch(Character::isJavaIdentifierPart)) {
                return false;
            }
        }
        return true;
    }

    /** Feature 516 (FR-005): appended to the summary of a page that carries {@code noExactMatch}. */
    static final String NO_EXACT_MATCH_SUMMARY_SUFFIX = "; none is named by the request (noExactMatch)";

    private QueryGrounding queryGrounding(String query, String responseGeneration) {
        if (responseGeneration == null) {
            return null;
        }
        List<String> tokens = new ArrayList<>(Bm25SuppressionPolicy.distinctiveTokensOf(query));
        if (tokens.isEmpty()) {
            return null;
        }
        for (String token : tokens) {
            if (callbacks.identifierPresent(token)) {
                return null;
            }
        }
        return QueryGrounding.of(responseGeneration, tokens);
    }

    /**
     * Feature 226 (T011, D-REV3): the boolean path-exclusion probe. Returns true IFF (a) the primary
     * post-suppression result is EMPTY, (b) no authoritative branch already owns the empty result
     * (NOT truncated, NOT bm25-suppressed), (c) generation is FRESH (explicit {@code freshness ==
     * "CURRENT"} gate — there is no outer stale early-return), (d) a non-empty SATISFIABLE pathFilter
     * is present, and (e) re-running the candidate search with ONLY pathFilter stripped (kind/module/
     * structured filters retained) through the SAME {@link Bm25SuppressionPolicy} yields a NON-EMPTY
     * post-suppression result. Never runs on the results-returned hot path (guarded by the empty check).
     */
    private boolean pathExcludedAllProbe(
            String query,
            String kindFilter,
            String moduleFilter,
            RetrievalControls effective,
            Set<String> validPathFilter,
            List<RankedResult> ranked,
            boolean bm25Suppressed,
            boolean responseSizeTruncated
    ) {
        if (!ranked.isEmpty() || responseSizeTruncated || bm25Suppressed) {
            return false;
        }
        if (!"CURRENT".equals(callbacks.freshness())) {
            return false;
        }
        if (validPathFilter == null || validPathFilter.isEmpty()) {
            return false;
        }
        QueryFilters current = effective.queryFilters() == null ? QueryFilters.empty() : effective.queryFilters();
        QueryFilters stripped = new QueryFilters(current.kindFilter(), current.producerFilter(),
                current.requiredTokens(), current.prohibitedTokens(), current.testScope(), Set.of());
        RetrievalControls strippedControls = effective.withQueryFilters(stripped);
        List<RankedResult> probeCandidates =
                callbacks.searchArtifactCandidates(query, kindFilter, moduleFilter, strippedControls);
        Bm25SuppressionPolicy.SuppressionResult probeSuppression =
                new Bm25SuppressionPolicy(callbacks::literalTexts).apply(probeCandidates, query,
                        effective.includeFuzzyMatches(), false, effective.roleDemote());
        return !probeSuppression.results().isEmpty();
    }

    /**
     * Feature 091b (T021, C1): partition a pathFilter set into valid and malformed (leading-slash)
     * globs. A leading-slash glob (first char is '/') is MALFORMED — stored paths are root-relative
     * (no leading slash) so the pattern can never match.
     */
    private record PathFilterPartition(Set<String> valid, Set<String> invalid) {
        boolean hasInvalid() {
            return !invalid.isEmpty();
        }
    }

    private static PathFilterPartition partitionPathFilter(Set<String> pathFilter) {
        if (pathFilter == null || pathFilter.isEmpty()) {
            return new PathFilterPartition(Set.of(), Set.of());
        }
        java.util.LinkedHashSet<String> valid = new java.util.LinkedHashSet<>();
        java.util.LinkedHashSet<String> invalid = new java.util.LinkedHashSet<>();
        for (String glob : pathFilter) {
            if (glob.startsWith("/")) {
                invalid.add(glob);
            } else if (!LuceneArtifactSearch.isValidGlobRegex(glob)) {
                // The syntax check classifies malformed regexes for the existing WARN policy.
                // The bounded execution compiler can still refuse a syntax-valid glob.
                invalid.add(glob);
            } else {
                valid.add(glob);
            }
        }
        return new PathFilterPartition(
                java.util.Collections.unmodifiableSet(valid),
                java.util.Collections.unmodifiableSet(invalid));
    }

    /**
     * Feature 299: materialize the resolved subjects as GraphExpansionReranker priority seeds. Each seed's
     * score is its resolution-confidence weight (higher-confidence subjects yield higher neighbour scores);
     * the seed's own band never leaks to its neighbours (the reranker uses the HOP confidence — RC-002).
     * These are passed as a SEPARATE prioritySeeds argument; the lexical seedRows list is never modified.
     */
    private static List<RankedResult> toPrioritySeeds(List<SubjectSeedResolver.ResolvedSubject> subjects) {
        if (subjects == null || subjects.isEmpty()) {
            return List.of();
        }
        List<RankedResult> seeds = new ArrayList<>(subjects.size());
        for (SubjectSeedResolver.ResolvedSubject subject : subjects) {
            io.effective.retrieval.core.api.model.Confidence confidence = subject.confidence();
            seeds.add(new RankedResult(subject.artifactId(), subject.artifactId(), subject.name(), "",
                    MatchPhase.EXACT, 1, confidence.weight(), List.of("name"), "", false, "subject seed",
                    confidence, List.of(), subject.kind(), null, null, null, null, null));
        }
        return seeds;
    }

    /**
     * Feature 310 — the placement token that enters the cursor fingerprint.
     *
     * <p>Returns {@code null} — the unset encoding — whenever placement made NO difference to the
     * served order relative to the default strategy, so those responses paginate exactly as the
     * pre-feature build did (FR-008). Returns the strategy's name only when the order genuinely
     * diverges. This mirrors the no-effect suppression 299 and 309 apply with
     * {@code withSubjectSeed(false)} / {@code withMemberSeed(false)}.
     *
     * <p>The predicate is deliberately STRUCTURAL rather than a comparison of two served lists: page
     * N and page N+1 must compute the same answer without either re-running the walk or materializing
     * the other strategy's output. When the lexical block is no longer than the DEFAULT strategy's
     * effective offset, FR-010's degeneracy means every shipped strategy returns {@code L ++ A}, so
     * which one ran cannot matter. A strategy that is neither shipped one can reorder at any size, so
     * it always diverges.
     */
    private static String effectivePlacementForCursor(AppendixPlacementStrategy placement,
            int lexicalCount, int maxResults, int promotionWindow) {
        if (placement == null) {
            return null; // placement never ran: expansion off, snapshot stale/absent, or empty appendix
        }
        if (promotionWindow > 0) {
            // Feature 473 (FR-008): a promotion made the ORDERED LIST a function of the protected window,
            // i.e. of maxResults, which the fingerprint deliberately excludes (feature 131). Offset and
            // budget alone are equal at every maxResults >= 20, so they cannot tell the two lists apart.
            // Only reached when a promotion happened, so every no-effect request keeps its pre-473 token.
            return placementToken(placement, maxResults) + ":protectedWindow=" + promotionWindow;
        }
        boolean shipped = ReservedBudgetPlacement.NAME.equals(placement.name())
                || TrailingPlacement.NAME.equals(placement.name());
        if (!shipped) {
            return placementToken(placement, maxResults);
        }
        int defaultOffset = new ReservedBudgetPlacement().effectiveOffset(maxResults);
        return lexicalCount > defaultOffset ? placementToken(placement, maxResults) : null;
    }

    /** Feature 473: {@code rows} without {@code artifactIds}, ranks re-anchored 1..n. */
    private static List<RankedResult> withoutArtifacts(List<RankedResult> rows, Set<String> artifactIds) {
        List<RankedResult> kept = new ArrayList<>(rows.size());
        for (RankedResult row : rows) {
            if (!artifactIds.contains(row.artifactId())) {
                kept.add(row.withRank(kept.size() + 1));
            }
        }
        return kept;
    }

    /**
     * The token that identifies an ORDERING, not merely a strategy.
     *
     * <p>It carries the strategy's effective parameters as well as its name, because those are
     * functions of {@code maxResults} — and {@code maxResults} is deliberately excluded from the
     * cursor fingerprint (feature 131 lets a client change page size mid-pagination, since page size
     * used to only slice an unchanged list). Under {@code reserved-budget} the list itself depends on
     * the window, so paging at a different {@code maxResults} would otherwise change the ordering
     * while the fingerprint agreed — the same silent duplicate-and-skip this discriminator prevents.
     */
    private static String placementToken(AppendixPlacementStrategy placement, int maxResults) {
        Map<String, Object> parameters = placement.reportedParameters(maxResults);
        if (parameters.isEmpty()) {
            return placement.name();
        }
        StringBuilder token = new StringBuilder(placement.name());
        new java.util.TreeMap<>(parameters)
                .forEach((key, value) -> token.append(':').append(key).append('=').append(value));
        return token.toString();
    }

    /**
     * The decoded search-cursor outcome.
     *
     * <p>A local carrier, not a duplicate of {@code ImpactReadModel.CursorState}: that one is
     * {@code private} and serves the impact cursor. Feature 327 moved it out of
     * {@code RetrievalService} alongside the impact body, so both holders now live in this package —
     * but sharing one would still mean widening a private nested type for a two-component data
     * holder with no behaviour, a worse trade than declaring each where it is used.
     */
    private record CursorState(int offset, List<Diagnostic> diagnostics) {
    }

    private CursorState decodeSearchCursor(String cursor, String generationId, String parameterFingerprint) {
        if (cursor == null || cursor.isBlank()) {
            return new CursorState(0, List.of());
        }
        Optional<SearchCursor> decoded = SearchCursorCodec.decode(cursor);
        if (decoded.isEmpty()) {
            return new CursorState(0, List.of(callbacks.diagnostic(SearchDiagnosticCodes.INVALID_CURSOR,
                    DiagnosticSeverity.WARN, "Search cursor is invalid; returning the first page.", generationId)));
        }
        SearchCursor value = decoded.get();
        if (!generationId.equals(value.generationId())) {
            return new CursorState(0, List.of(callbacks.diagnostic(SearchDiagnosticCodes.STALE_CURSOR,
                    DiagnosticSeverity.WARN, "Search cursor was created for a different index generation.", generationId)));
        }
        if (!parameterFingerprint.equals(value.parameterFingerprint())) {
            return new CursorState(0, List.of(callbacks.diagnostic(SearchDiagnosticCodes.CURSOR_PARAMETER_MISMATCH,
                    DiagnosticSeverity.WARN, "Search cursor parameters differ from the current request.", generationId)));
        }
        return new CursorState(value.offset(), List.of());
    }

    /**
     * Feature 386: the message the query-expansion hint always carries. Hoisted to a constant so the
     * budget arithmetic can charge for it without the literal drifting from what is emitted.
     */
    private static final String QUERY_EXPANDED_EFFECT =
            "Query was expanded with camelCase/snake_case constituents; "
                    + "re-issue with a single expansion term to narrow results.";

    /**
     * Feature 386: what the expansion hint says when the budget left room for no terms at all.
     *
     * <p>Charged against the budget at the same fixed cost as the standing message, so which one is
     * emitted cannot change whether the entry fits.
     */
    private static final String QUERY_EXPANDED_WITHHELD_EFFECT =
            "Query was expanded with camelCase/snake_case constituents; the expanded terms were "
                    + "withheld to keep the response within its size budget.";

    /**
     * Feature 386: the query-INDEPENDENT bytes {@code followupQuery} costs -- its JSON key, the
     * value's quotes, and the {@code "search '"} / {@code "' --cursor <pageInfo.cursor>"} framing,
     * which is never clipped. Charged before the echo so the carrier's ATTRIBUTED size, which is
     * what SC-002 measures, stays inside the budget rather than the raw value alone.
     */
    private static final int FOLLOWUP_FIXED_BYTES =
            "\"followupQuery\":\"\",".length()
                    + "search '".length() + "' --cursor <pageInfo.cursor>".length();

    /**
     * Feature 386: the query-independent bytes the expansion hint costs -- its reason code, its
     * message, the surrounding keys and punctuation, plus a small margin.
     *
     * <p>Deliberately generous. Under-charging here would let the ATTRIBUTED entry exceed the budget
     * while the token arithmetic still reconciled perfectly, which is a green assertion over a
     * broken bound; over-charging only clips a few tokens earlier than strictly necessary.
     */
    private static final int EXPANSION_FIXED_BYTES =
            // The cost of an UNCLIPPED entry: the standing message, exactly, with no margin. This is
            // what the identity decision is priced against, so it must be what such an entry really
            // costs -- anything more can clip a response that fitted.
            QUERY_EXPANDED_EFFECT.length()
                    + SearchDiagnosticCodes.QUERY_EXPANDED.length()
                    + "{\"reason\":\"\",\"suggestedPatch\":{\"querySearched\":[]},\"expectedEffect\":\"\"},".length();
    // Deliberately NOTHING beyond that: not the omittedCount key (OMISSION_RESERVE covers it, and
    // charging it here billed the same 21 bytes twice), and not the modelling margin, which now
    // lives in EXPANSION_CLIP_SURCHARGE. The gate had to say this three times before it was fully
    // true: every constant in the identity sum must be something an UNCLIPPED entry actually pays,
    // or it becomes the reason a response that fitted gets clipped.

    /**
     * Feature 386: the issued token list, derived ONCE per response.
     *
     * <p>The length filter is retained rather than dropped: the callback already applies it, and
     * keeping it here makes this site independent of that, so the hint can never advertise a
     * single-character token even if the derivation's rule later changed (feature 351, FR-018).
     */
    private List<String> issuedExpansion(String query) {
        if (query == null || query.isBlank()) {
            return List.of();
        }
        return callbacks.issuedQueryTokens(query)
                .stream()
                .filter(token -> token.length() >= 2)
                .toList();
    }

    /**
     * Feature 386: the expansion the hint will actually carry -- empty when the hint will not fire.
     *
     * <p>The firing rule lives here, in ONE place, because the budget and the payload must agree
     * about it. When they disagreed, a query whose expansion equals its whitespace split was charged
     * for an entry that never appeared and had its follow-up echo clipped for nothing.
     *
     * <p>Feature 351 (FR-018): the comparison set is the plain whitespace-split, lowercased,
     * UNANALYZED words -- deliberately not the analyzer's output, which is what makes the firing
     * rule identical under both tokenization modes.
     */
    private List<String> emittedExpansion(List<String> issued, String query) {
        List<String> expansion = issued;
        if (expansion.isEmpty()) {
            return List.of();
        }
        java.util.Set<String> whitespaceLower = new java.util.LinkedHashSet<>();
        for (String word : query.trim().split("\\s+")) {
            if (!word.isEmpty()) {
                whitespaceLower.add(word.toLowerCase(java.util.Locale.ROOT));
            }
        }
        return new java.util.LinkedHashSet<>(expansion).equals(whitespaceLower) ? List.of() : expansion;
    }

    /**
     * Feature 386: the extra bytes an expansion entry costs once something IS withheld.
     *
     * <p>The withheld message is longer than the standing one, and a small margin covers the
     * modelling slack in the skeleton estimate. Both belong ONLY to the clipped path: charging them
     * to the identity decision would let them be the reason a response gets clipped, which is how an
     * earlier version opened an FR-006 hole in the 200-to-400-character band.
     */
    private static final int EXPANSION_CLIP_SURCHARGE =
            QUERY_EXPANDED_WITHHELD_EFFECT.length() - QUERY_EXPANDED_EFFECT.length() + 16;

    /**
     * Feature 386: one token's cost inside a JSON array -- its escaped bytes plus its two quotes and
     * separating comma.
     *
     * <p>Used by BOTH the budget calculation and the fitting pass, deliberately. They are the same
     * quantity, and when they were computed two different ways the entry silently ran over budget.
     */
    private static int tokenWireCost(String token) {
        return EnvelopeEchoBounds.wireBytes(token) + 3;
    }

    /** Wire cost of one {@code {tokenSurface, reason}} skip entry: both values plus its JSON framing. */
    private static int skipWireCost(Map<String, Object> entry) {
        return EnvelopeEchoBounds.wireBytes(String.valueOf(entry.get("tokenSurface")))
                + EnvelopeEchoBounds.wireBytes(String.valueOf(entry.get("reason"))) + 34;
    }

    /**
     * Feature 390 (FR-010/FR-011a): the bounded reference every query-carrying hint embeds instead of
     * the raw query -- the issued terms under a fixed byte budget, or the 386 placeholder. Built from
     * the ONE issued list computed per search, with the same cost function the echo budget uses.
     */
    private static Map<String, Object> hintQueryReference(List<String> issued) {
        return io.effective.retrieval.core.runtime.shaping.HintQueryTerms.reference(
                issued, AgentSearchReadModel::tokenWireCost,
                io.effective.retrieval.core.runtime.shaping.HintQueryTerms.HINT_TERM_BUDGET);
    }

    /** Feature 386: what the unclipped token list would cost on the wire, quotes and commas included. */
    private static int expansionWireBytes(List<String> expansion) {
        int bytes = 0;
        for (String token : expansion) {
            bytes += tokenWireCost(token);
        }
        return bytes;
    }

    private List<RefinementHint> refinementHints(
            String query,
            List<RankedResult> visible,
            ContinuationMetadata continuation,
            RetrievalControls controls,
            String kindFilter,
            boolean responseSizeTruncated,
            List<String> issuedExpansion,
            int expansionBudget
    ) {
        if (visible.isEmpty()) {
            return List.of();
        }
        List<RefinementHint> hints = new ArrayList<>();
        // 052 FR-009: when the issued token set goes beyond the whitespace-split lowercased set,
        // advertise it to agents so they can re-issue with a narrower term if a wrong word drove the
        // match. Single-character constituents are filtered (consistent with the BM25 and probe paths)
        // so trivial acronym tails like "a" don't trigger a hint.
        //
        // Feature 351: the comparison set below stays the plain whitespace-split, lowercased,
        // UNANALYZED words. That is deliberately not the analyzer's output — it is what makes the
        // firing rule identical under both tokenization modes, so a hyphen- or dot-bearing query has
        // one rule rather than one per mode.
        if (query != null && !query.isBlank()) {
            // Feature 351 (FR-018): the tokens the SEARCH PATH issued, not a second expansion of the
            // raw query. Feature 386 moved the derivation to issuedExpansion(...) and passes the
            // result in, so the budget above and the payload here are computed from ONE list -- two
            // derivations could disagree and spend a budget measured against a different set.
            // Feature 386: the firing decision was taken in emittedExpansion(...), on the FULL
            // expansion and before any budget was consulted -- so the bound can never change whether
            // the hint appears, only how much of it is carried. An empty list here means the hint
            // does not fire, which is exactly what the budget was told.
            List<String> expansion = issuedExpansion;
            if (!expansion.isEmpty()) {
                // Feature 386 (FR-005b): whole entries only. A silently shortened identifier is a
                // WRONG identifier -- this hint exists so an agent can re-issue one of these terms,
                // and a trimmed one sends it after a symbol that does not exist.
                // The cost function MUST match expansionWireBytes(...) exactly. An earlier version
                // budgeted each token at wireBytes + 3 (its quotes and comma) but fitted them at
                // wireBytes alone, so every retained token overspent by three bytes and the entry
                // finished 11 bytes over a 1,024-byte budget. Two cost functions for one quantity is
                // the bug; one named function is the fix.
                List<String> retained = EnvelopeEchoBounds.fitEntries(
                        expansion, AgentSearchReadModel::tokenWireCost, expansionBudget);
                int omitted = expansion.size() - retained.size();
                // Feature 390: LinkedHashMap, not Map.of -- Map.of iterates in a per-JVM salted order and
                // the wire contract is insertion order (found by the fresh-Opus final review of 390).
                Map<String, Object> patch = new LinkedHashMap<>();
                patch.put("querySearched", retained);
                if (omitted > 0) {
                    patch.put("omittedCount", omitted);
                }
                // Feature 386: when the budget left room for NO terms, the standing advice to
                // "re-issue with a single expansion term" points at nothing -- the list it refers to
                // is empty, and the serializer drops the empty key entirely. Advice an agent cannot
                // act on is worse than none. Found by the final review.
                hints.add(new RefinementHint(SearchDiagnosticCodes.QUERY_EXPANDED, patch,
                        retained.isEmpty() ? QUERY_EXPANDED_WITHHELD_EFFECT : QUERY_EXPANDED_EFFECT));
            }
        }
        boolean hasMore = continuation != null && continuation.hasMore();
        if (hasMore || responseSizeTruncated) {
            Map<String, Object> patch = continuation != null && continuation.cursor() != null
                    ? Map.of("cursor", continuation.cursor())
                    : Map.of("maxResults", Math.max(1, Math.min(controls.maxResults(), visible.size())));
            hints.add(new RefinementHint(SearchDiagnosticCodes.TOO_MANY_RESULTS, patch,
                    "Continue with the returned cursor or narrow the request before reading more results."));
        }
        if (kindFilter == null || kindFilter.isBlank()) {
            List<String> visibleKinds = visible.stream()
                    .map(this::kindFromResult)
                    .filter(kind -> kind != null && !kind.isBlank())
                    .distinct()
                    .sorted()
                    .toList();
            if (visibleKinds.size() > 1) {
                hints.add(new RefinementHint(SearchDiagnosticCodes.KIND_FILTER_SUGGESTED,
                        Map.of("kind", dominantKind(visible)), "Restrict results to the dominant artifact kind."));
            }
        }
        if ((hasMore || responseSizeTruncated) && controls.minScore() < RetrievalControls.defaults().minScore()) {
            hints.add(new RefinementHint(SearchDiagnosticCodes.MIN_SCORE_SUGGESTED,
                    Map.of("minScore", RetrievalControls.defaults().minScore()),
                    "Raise the relevance threshold to reduce lower-confidence matches."));
        }
        return hints;
    }

    private String dominantKind(List<RankedResult> visible) {
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (RankedResult result : visible) {
            String kind = kindFromResult(result);
            if (kind != null && !kind.isBlank()) {
                counts.put(kind, counts.getOrDefault(kind, 0) + 1);
            }
        }
        return counts.entrySet().stream()
                .sorted(Comparator.<Map.Entry<String, Integer>>comparingInt(Map.Entry::getValue).reversed()
                        .thenComparing(Map.Entry::getKey))
                .map(Map.Entry::getKey)
                .findFirst()
                .orElse("artifact");
    }

    private String kindFromResult(RankedResult result) {
        String artifactId = result.artifactId();
        int separator = artifactId == null ? -1 : artifactId.indexOf(':');
        return separator <= 0 ? "" : artifactId.substring(0, separator);
    }

    private List<String> responseDiagnostics(
            String query,
            String kindFilter,
            String moduleFilter,
            RetrievalControls controls,
            List<RankedResult> ranked,
            List<RankedResult> visible,
            boolean truncated,
            boolean bm25Suppressed,
            boolean pathExcludedAll,
            boolean subjectResolved
    ) {
        if (truncated) {
            return List.of("RESPONSE_TRUNCATED_AT_ITEM_BOUNDARY");
        }
        RetrievalFailureDiagnosticService diagnosticService = new RetrievalFailureDiagnosticService();
        String freshness = callbacks.freshness();
        if (!"CURRENT".equals(freshness) && !"NOT_INDEXED".equals(freshness)) {
            return List.of(diagnosticService.staleGeneration(freshness).code());
        }
        // Feature 133: negative-control suppression emptied the page — distinct from over_constrained /
        // no_results (matches existed but were withheld as untrustworthy). MUST precede the kind/module
        // over_constrained branch: a wrong-kind query always carries a kind filter.
        if (ranked.isEmpty() && bm25Suppressed) {
            return List.of(diagnosticService.bm25Suppressed().code());
        }
        // Feature 226 (T016, D-REV6): deterministic ORDERED UNION for the remaining empty-result region.
        // The POSITIONAL-kind over_constrained code (pre-existing, ~L2188) comes FIRST; the path code is
        // APPENDED after. Falls back to bare no_results only when neither applies (FR-008/FR-004).
        if (ranked.isEmpty()) {
            // Feature 257 (T012, A; FR-001/FR-002): an empty/blank query enumerates nothing — the ROOT
            // cause of this empty page is the query, not the corpus or a filter. Fires as the FIRST
            // empty-branch sub-branch (strictly AFTER the truncation/stale/bm25 early-returns above, so
            // those authoritative signals keep precedence) and SUPERSEDES both over_constrained and bare
            // no_results for the empty query. Fires with OR without a kind/module filter (the empty query
            // is the trigger). Uses the SAME predicate as the Lucene candidate short-circuit.
            if (query == null || query.isBlank()) {
                return List.of(SearchDiagnosticCodes.EMPTY_QUERY_NO_ENUMERATION);
            }
            // Feature 317 (US3 / FR-003 / FR-010): the index-usability GATE. On an unusable index a
            // request-side explanation is not merely lower-priority, it is FALSE — there is no
            // corpus for a filter to have over-constrained, and `retrieval.no_results` invites the
            // agent to read a configuration problem as an absence of code.
            //
            // Placed AFTER feature 257's empty-query branch on purpose, and this ordering is a
            // refinement discovered during implementation rather than the spec's original wording.
            // A blank query enumerates nothing no matter how healthy the index is, so answering it
            // with "your project is not indexed" would send the agent to a remedy that cannot help;
            // feature 257 settled that precedence by clarification and it is not reopened here.
            //
            // Reuses the EXISTING `retrieval.not_indexed` that tracePath and traverse already emit.
            // Minting a search-local variant would be the duplicate vocabulary FR-003 prevents.
            // (Feature 325: the constant is read straight from SearchDiagnosticCodes here — the facade's
            // `NOT_INDEXED_DIAGNOSTIC` alias is package-private and aliases this exact value.)
            if (callbacks.indexUnusable()) {
                return List.of(SearchDiagnosticCodes.NOT_INDEXED);
            }
            List<String> emptyDiagnostics = new ArrayList<>();
            if (kindFilter != null || moduleFilter != null) {
                emptyDiagnostics.add(diagnosticService.overConstrained().code());
            }
            if (pathExcludedAll) {
                emptyDiagnostics.add(SearchDiagnosticCodes.PATH_EXCLUDED_ALL);
            }
            if (emptyDiagnostics.isEmpty()) {
                emptyDiagnostics.add("retrieval.no_results");
            }
            return List.copyOf(emptyDiagnostics);
        }
        // Feature 148: scope this advisory to the returned visible page. Hidden BM25 rows behind an
        // exact CONTENT page are not actionable until the cursor reaches them; pages that actually
        // contain BM25 rows still warn. No-results and broad-query decisions above still use the full
        // ranked set.
        boolean anyBm25 = visible.stream().anyMatch(result -> result.matchPhase() == MatchPhase.BM25);
        boolean hasIdentityAnchor = visible.stream().anyMatch(result ->
                result.matchPhase() == MatchPhase.EXACT || result.matchPhase() == MatchPhase.PROBE);
        // Feature 407 (FR-014, US3): withheld when the subject-seed resolver resolved the query to a
        // subject. On slice-v1-013 the advisory fired on 86% of ER-PROD/A pages and those pages scored
        // hit@10 within 0.026 of the pages it did not fire on — it separated nothing. A resolved
        // subject is the identity evidence a BM25-only page lacks, and the page already says so
        // (subject_seed.applied). Unresolved, resolver off, or a blank query: the pre-407 rule.
        if (anyBm25 && !hasIdentityAnchor && !subjectResolved) {
            return List.of(diagnosticService.bm25FalsePositiveRisk(visible).code());
        }
        String normalized = query == null ? "" : query.trim();
        if (normalized.length() <= 2 && ranked.size() >= controls.maxResults()) {
            return List.of(diagnosticService.broadQuery().code());
        }
        return List.of();
    }
}
