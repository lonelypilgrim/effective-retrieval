package io.effective.retrieval.core.runtime.service.search;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.ImpactHop;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.MatchPhase;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.api.model.SourceLocation;
import io.effective.retrieval.core.api.model.TestScope;
import io.effective.retrieval.core.api.model.TestScopePredicate;
import io.effective.retrieval.core.api.model.SourceLocationDeriver;
import io.effective.retrieval.graph.snapshot.CallsFacetPolicy;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import io.effective.retrieval.graph.snapshot.ImpactTraversalResult;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * Feature 280 — the graph-aware retrieval appendix.
 *
 * <p>A STATELESS pure function: given the PRE-kindFilter lexical seed rows (FR-002c), the user-visible
 * post-kindFilter lexical rows (the dedup target), the active kind/module filters (FR-002b), a graph
 * snapshot, and the per-call controls, it produces a bounded, confidence-ranked, proof-carrying,
 * de-duplicated GRAPH appendix that the {@code RetrievalService} seam appends AFTER the lexical block
 * (the {@link MatchPhase#GRAPH} phase sorts last, so it trails — no comparator change). This is the
 * first time ER's typed framework graph + 4-level confidence model is load-bearing in retrieval.
 *
 * <p><b>Mechanism correction (2026-06-21, after the US2 gate miss).</b> The first implementation
 * seeded from the POST-kindFilter rows, so a kind-excluded named seed (e.g. a {@code java.class} under
 * {@code kindFilter=test.junit.method}) never drove expansion (zero recall lift), and precise-symbol
 * controls had their wrong-kind neighbours appended (precision regression). The fix is two coupled
 * changes: (FR-002c) seed from {@code seedRows} = the PRE-kindFilter candidate set so a kind-excluded
 * seed is still eligible; (FR-002b) drop every injected neighbour whose kind is not in the active kind
 * set or whose module does not match the active module filter, BEFORE the per-seed quota — so exactly
 * the requested-kind neighbours surface (recall) and a precise control injects nothing (precision).
 *
 * <p>Canonical stage order (binding, contracts/appendix-determinism.md D0):
 * {@code floor → drop-dangling → active-filter guard → score → per-seed quota → multi-seed dedup →
 * lexical dedup → GLOBAL CAP (last)}. The active-filter guard runs before the per-seed quota so a
 * wrong-kind neighbour never consumes a quota slot. The global cap runs AFTER both de-dup stages so
 * lexical / multi-seed duplicates never consume cap slots.
 *
 * <p>Determinism (D10): a pure function of (seedRows, lexicalRows, activeKinds, activeModule, snapshot,
 * controls). The single total order {@code (score desc, artifactId asc)} governs every bounded
 * selection, so the output is byte-identical regardless of seed iteration order.
 */
public final class GraphExpansionReranker {

    /**
     * Top-N PRE-kindFilter lexical seeds expanded. Slice-1 tuning constant (FR-011 "top-N seed count").
     * Set to 15 (not 5): the recall-critical moat queries are MULTI-WORD ("PatientServiceImpl test
     * coverage", "HibernatePatientDAO tests") where the intent token ("tests"/"coverage"/"callers")
     * dominates BM25 and pushes the NAMED subject class down the candidate list (measured: the
     * PatientServiceImpl seed ranks 11th, not top-5, on "PatientServiceImpl test coverage"). A top-5
     * window misses those seeds and yields zero lift; 15 captures them. This is bounded — the per-seed
     * quota + the active-filter guard (FR-002b) + the MAX_INJECTED global cap keep the appendix bounded
     * regardless of seed count, and the OpenMRS control-precision A/B is byte-identical to baseline at 15
     * (the guard drops precise controls' mismatched-kind neighbours, so a wider seed window does not
     * dilute precise lookups). Promotable to YAML in Phase 2.
     */
    public static final int MAX_SEEDS = 15;
    /** Reverse, depth-1. */
    public static final int MAX_HOPS = 1;
    /** Per-seed quota (hub-volume guard). */
    public static final int MAX_PER_SEED = 5;
    /** Global cap = the 279 max(K) fetch depth (FR-002a). */
    public static final int MAX_INJECTED = 25;
    /** Default confidence-weight floor (strictly-below excluded). Admits all four real levels at depth 1. */
    public static final double DEFAULT_MIN_EDGE_CONFIDENCE = 0.55;

    /**
     * The high-value framework reverse edge types the appendix walks (research.md R5). Existing edges
     * only — no new link types (RC-001/FR-020). {@code injects}/{@code calls}/{@code tests} drive the
     * OpenMRS gate; the route/handles-request family is for corpus-generality (alfresco/OFBiz).
     */
    /**
     * Feature 371 — the graph appendix's frozen pre-371 followed set, now read from
     * {@code link-scope-baseline-ranking.json} instead of being a closed {@code Set.of} of plugin
     * vocabulary held in core.
     *
     * <p>Five of these eight are namespaced plugin-defined link types — {@code bean.backs_action}
     * (Struts), {@code spring.endpoint.handled_by} (Spring),
     * {@code entrypoint.profile.service_route.invokes_service} (OFBiz/entrypoint-xml),
     * {@code entrypoint.annotated.handled_by}, {@code web.handled_by}. Constitution Principle II forbids
     * core from holding a closed enum of those, and Principle I requires core's default implementations
     * to remain unaware of plugin-specific link types.
     *
     * <p>{@link #effectiveScope} adds the plugins' accepted appendix follows (feature 526) whenever
     * {@code graphExpand} is on, and tier-declared types only when {@code semanticGroupExpand} is on.
     */
    public static final Set<String> SCOPED_LINK_TYPES =
            io.effective.retrieval.core.runtime.schema.RankingScopeBaseline.frozen().appendixScope();

    /**
     * Feature 293 — the inheritance reverse edge types the appendix walks when {@code implExpand} is on.
     * Existing feature-273 identifiers only — no new link types (RC-001/FR-020).
     */
    public static final Set<String> IMPL_SCOPED_LINK_TYPES = Set.of("implements", "overrides", "extends");

    /**
     * Feature 371 — the FOLLOWED-TIER SET, pre-registered in the spec and not re-chooseable after
     * seeing results (308's no-free-K; 318's refusal of post-hoc construction by the interested party).
     *
     * <p>{@code CONFIG} and {@code WEAK} are excluded deliberately: the appendix is a bounded
     * subject-relevance walk, and the two lowest tiers are where a high-fan-out, low-signal edge —
     * {@code doc.references}, {@code javadoc.references} — would flood it.
     */
    public static final Set<io.effective.retrieval.core.api.model.LinkTypeTier> FOLLOWED_TIERS = Set.of(
            io.effective.retrieval.core.api.model.LinkTypeTier.STRUCTURAL_STRONG,
            io.effective.retrieval.core.api.model.LinkTypeTier.STRUCTURAL_MEDIUM,
            io.effective.retrieval.core.api.model.LinkTypeTier.CROSS_STACK,
            io.effective.retrieval.core.api.model.LinkTypeTier.DATA_ACCESS,
            io.effective.retrieval.core.api.model.LinkTypeTier.TEST);

    /**
     * Every link type a plugin declared into a followed tier.
     *
     * <p>Static because the projection is built once per process from the ServiceLoader; the appendix is
     * on the hot search path and must not rebuild it per request.
     */
    public static Set<String> semanticGroupScope() {
        return SemanticGroupScopeHolder.SCOPE;
    }

    private static final class SemanticGroupScopeHolder {
        private static final Set<String> SCOPE = build();

        private static Set<String> build() {
            io.effective.retrieval.core.runtime.schema.LinkTypeGroupRegistry registry =
                    io.effective.retrieval.core.runtime.schema.LinkTypeGroupRegistry.fromServiceLoader(
                            Thread.currentThread().getContextClassLoader());
            Set<String> scope = new LinkedHashSet<>();
            for (io.effective.retrieval.core.api.model.LinkTypeTier tier : FOLLOWED_TIERS) {
                scope.addAll(registry.typesInTier(tier));
            }
            return Set.copyOf(scope);
        }
    }

    /**
     * The rule used when a caller does not supply one — feature 280's original
     * {@code (score desc, artifactId asc)}, which now lives in {@link AlphabeticalTieBreak} rather
     * than as a private comparator here.
     *
     * <p>Feature 311 replaced the single hard-coded order with a selectable {@link TieBreakRule}
     * because on a score plateau the score component is constant and the order degenerated to
     * ALPHABETICAL — see {@link SubjectCouplingTieBreak}. This constant keeps the pre-311 behaviour
     * as the default of the legacy signatures, so every existing call site is byte-identical until it
     * opts in.
     */
    private static final TieBreakRule DEFAULT_RULE = new AlphabeticalTieBreak();

    /**
     * Separator for the FR-002 {@code (seed, linkType, candidate)} coupling key.
     *
     * <p>{@code NUL} rather than a printable character. An earlier version used {@code '|'} and
     * justified it with "a vertical bar cannot appear in an artifact id or a link type" — which is
     * true of link types ({@code NamespacedName}-validated) and <b>false</b> of artifact ids, whose
     * local part is unvalidated; this repository already uses {@code '|'} as a separator inside
     * composite {@code Link} ids. A collision would silently under-count a candidate's degree, which
     * is invisible in the output. {@code NUL} cannot occur in either.
     */
    private static final String TRIPLE_SEPARATOR = "\u0000";

    private final GraphTraversalService graphTraversal;
    private final double minEdgeConfidence;
    /** Feature 526: the plugin-declared link types the walk follows beside the frozen scope when graphExpand is on. */
    private final Set<String> appendixFollows;

    public GraphExpansionReranker(GraphTraversalService graphTraversal) {
        this(graphTraversal, Set.of());
    }

    /**
     * Feature 526 (FR-003): a reranker whose walk also follows {@code appendixFollows}, the link types the plugins
     * declared and the registry accepted. Only the scope changes; the seeds, quota, fill, cap and placement do not.
     */
    public GraphExpansionReranker(GraphTraversalService graphTraversal, Set<String> appendixFollows) {
        this.graphTraversal = Objects.requireNonNull(graphTraversal, "graphTraversal");
        this.minEdgeConfidence = DEFAULT_MIN_EDGE_CONFIDENCE;
        this.appendixFollows = appendixFollows == null ? Set.of() : Set.copyOf(appendixFollows);
    }

    /**
     * Package/injection seam (T012): the confidence-weight floor is injectable so a test can raise it to
     * exercise the exclusion arm WITHOUT inventing an out-of-contract {@link Confidence} value (FR-004
     * forbids new values). Production always uses {@link #DEFAULT_MIN_EDGE_CONFIDENCE}.
     */
    GraphExpansionReranker(GraphTraversalService graphTraversal, double minEdgeConfidence) {
        this.graphTraversal = Objects.requireNonNull(graphTraversal, "graphTraversal");
        this.minEdgeConfidence = minEdgeConfidence;
        this.appendixFollows = Set.of();
    }

    /**
     * Produce the GRAPH appendix.
     *
     * @param seedRows     the PRE-kindFilter lexical candidate set (FR-002c) the top-{@link #MAX_SEEDS}
     *                     of which seed expansion. When no kind narrowing is active this equals the
     *                     user-visible rows; when a kind narrowing IS active it includes the
     *                     kind-excluded named seed so it still drives expansion.
     * @param lexicalRows  the user-visible post-kindFilter / post-suppression rows — the lexical dedup
     *                     target (FR-010): a neighbour already present here is NEVER re-appended.
     * @param activeKinds  the active kind set (positional {@code kindFilter} ∪ structured
     *                     {@code queryFilters.kindFilter()}). When non-empty, an injected neighbour MUST
     *                     have a kind in this set, else it is dropped (FR-002b). Empty ⇒ all kinds pass.
     * @param activeModuleFilter the active module filter (FR-002b); when non-null/non-blank, an injected
     *                     neighbour MUST match it, else it is dropped. Null/blank ⇒ all modules pass.
     * @param prioritySeeds Feature 299 (D1/FR-006a): resolved subject seeds retained UNCONDITIONALLY ahead
     *                     of the {@code seedRows.subList(0, MAX_SEEDS)} lexical slice, so a lexically buried
     *                     subject still drives the walk. Priority seeds are exempt from the 15-slot lexical
     *                     window (NOT folded into it). Empty/null ⇒ byte-identical to the pre-299 method
     *                     (280/293 parity). An injected neighbour whose winning provenance is a priority
     *                     seed carries {@code seedSubjectId} = that seed's artifactId (FR-010).
     * @return the appendix rows in canonical order (score desc, artifactId asc), with sequential ranks
     *         assigned AFTER the lexical block length (so a row's rank is globally consistent). Returns an
     *         EMPTY list when both {@code graphExpand} and {@code implExpand} are off, the snapshot is null,
     *         or no neighbour qualifies.
     */
    public List<RankedResult> expand(List<RankedResult> seedRows, List<RankedResult> lexicalRows,
            Set<String> activeKinds, String activeModuleFilter, GraphSnapshot snapshot,
            RetrievalControls controls) {
        // Feature 299: back-compatible 6-arg overload (the pre-299 signature) — no priority seeds ⇒
        // byte-identical to the 280/293 appendix.
        return expand(seedRows, lexicalRows, activeKinds, activeModuleFilter, snapshot, controls, List.of());
    }

    public List<RankedResult> expand(List<RankedResult> seedRows, List<RankedResult> lexicalRows,
            Set<String> activeKinds, String activeModuleFilter, GraphSnapshot snapshot,
            RetrievalControls controls, List<RankedResult> prioritySeeds) {
        return expandWithProvenance(seedRows, lexicalRows, activeKinds, activeModuleFilter, snapshot,
                controls, prioritySeeds).rows();
    }

    /**
     * Feature 309: the appendix PLUS, per injected artifactId, the seed whose provenance won the merge.
     *
     * <p>Needed because {@code seedSubjectId} deliberately carries the resolved TYPE for both type-seeded
     * and member-seeded rows (FR-013), so the served row cannot say which of the two produced it — and
     * FR-015's "member seeding had effect" is exactly that question. Recovering it by parsing the
     * explanation string would make a prose template load-bearing; returning it is one map.
     *
     * @param rows the appendix, identical to what {@link #expand} returns
     * @param winningSeedByArtifactId injected artifactId → the seed artifactId its winning hop came from
     * @param consideredCount Feature 311 (FR-022): the number of DISTINCT candidates that qualified
     *                     before either bounded selection truncated — post-floor, post-dangling-drop,
     *                     post-kind/module guard, post-lexical-dedup. Deliberately NOT the global
     *                     cap's input, which the per-seed quota has already thinned: reporting that
     *                     would say "25 of 50" where the honest answer is "25 of 295". Zero when no
     *                     appendix was produced.
     */
    public record Appendix(List<RankedResult> rows, Map<String, String> winningSeedByArtifactId,
            int consideredCount) {
        public Appendix {
            rows = List.copyOf(rows == null ? List.of() : rows);
            winningSeedByArtifactId =
                    Map.copyOf(winningSeedByArtifactId == null ? Map.of() : winningSeedByArtifactId);
        }

        static Appendix empty() {
            return new Appendix(List.of(), Map.of(), 0);
        }
    }

    /**
     * Feature 473 (plan D1): one walk, two bounded selections.
     *
     * @param control  the selection WITHOUT deferred candidates: exactly the appendix
     *                 {@link #expandWithProvenance} returns for the same input, {@code consideredCount}
     *                 included. The served path falls back to it whenever nothing is promoted, which is
     *                 what keeps a no-effect request byte-identical (US3-3).
     * @param windowed the same selection WITH the deferred candidates (neighbours whose lexical copy lies
     *                 outside the protected window). The same object as {@code control} when nothing was
     *                 deferred.
     */
    public record Windowed(Appendix control, Appendix windowed) {
        public Windowed {
            Objects.requireNonNull(control, "control");
            Objects.requireNonNull(windowed, "windowed");
        }

        static Windowed of(Appendix only) {
            return new Windowed(only, only);
        }
    }

    /**
     * Feature 311: the pre-311 entry point, retained so every call site that has not opted into a
     * rule keeps feature 280's ordering exactly. Byte-identical to the pre-feature behaviour.
     */
    public Appendix expandWithProvenance(List<RankedResult> seedRows, List<RankedResult> lexicalRows,
            Set<String> activeKinds, String activeModuleFilter, GraphSnapshot snapshot,
            RetrievalControls controls, List<RankedResult> prioritySeeds) {
        return expandWithProvenance(seedRows, lexicalRows, activeKinds, activeModuleFilter, snapshot,
                controls, prioritySeeds, DEFAULT_RULE);
    }

    /**
     * Feature 311: the rule-carrying entry point. {@code rule} governs BOTH bounded selections — the
     * per-seed quota and the global cap — over the same request-wide coupling degrees (contract S1).
     * A null rule falls back to {@link #DEFAULT_RULE} rather than failing.
     */
    public Appendix expandWithProvenance(List<RankedResult> seedRows, List<RankedResult> lexicalRows,
            Set<String> activeKinds, String activeModuleFilter, GraphSnapshot snapshot,
            RetrievalControls controls, List<RankedResult> prioritySeeds, TieBreakRule tieBreakRule) {
        // Feature 473: a null protected set protects every lexical row, so nothing is deferred and the
        // second selection never runs. This is the pre-473 appendix by construction.
        return expandCore(seedRows, lexicalRows, null, activeKinds, activeModuleFilter, snapshot, controls,
                prioritySeeds, tieBreakRule).control();
    }

    /**
     * Feature 473 (plan D1, contract D6′): the windowed entry point. Only {@code protectedLexicalIds}
     * (the lexical rows the first page serves) are excluded as candidates. A neighbour that is in
     * {@code lexicalRows} but not protected is DEFERRED: walked, scored and coupled like any candidate,
     * and visible only to {@link Windowed#windowed()}. Every other D0 stage keeps its place.
     *
     * @param protectedLexicalIds the dedup target under {@code reserved-budget}; must not be null
     */
    public Windowed expandWindowed(List<RankedResult> seedRows, List<RankedResult> lexicalRows,
            Set<String> protectedLexicalIds, Set<String> activeKinds, String activeModuleFilter,
            GraphSnapshot snapshot, RetrievalControls controls, List<RankedResult> prioritySeeds,
            TieBreakRule tieBreakRule) {
        Objects.requireNonNull(protectedLexicalIds, "protectedLexicalIds");
        return expandCore(seedRows, lexicalRows, protectedLexicalIds, activeKinds, activeModuleFilter,
                snapshot, controls, prioritySeeds, tieBreakRule);
    }

    private Windowed expandCore(List<RankedResult> seedRows, List<RankedResult> lexicalRows,
            Set<String> protectedLexicalIds, Set<String> activeKinds, String activeModuleFilter,
            GraphSnapshot snapshot, RetrievalControls controls, List<RankedResult> prioritySeeds,
            TieBreakRule tieBreakRule) {
        TieBreakRule rule = tieBreakRule == null ? DEFAULT_RULE : tieBreakRule;
        List<RankedResult> priority = prioritySeeds == null ? List.of() : prioritySeeds;
        boolean lexicalSeedsEmpty = seedRows == null || seedRows.isEmpty();
        if (controls == null || (!controls.graphExpand() && !controls.implExpand()) || snapshot == null
                || (lexicalSeedsEmpty && priority.isEmpty())) {
            return Windowed.of(Appendix.empty());
        }
        List<RankedResult> lexicalSeedRows = seedRows == null ? List.of() : seedRows;
        List<RankedResult> lexical = lexicalRows == null ? List.of() : lexicalRows;
        Set<String> kinds = activeKinds == null ? Set.of() : activeKinds;
        boolean kindActive = !kinds.isEmpty();
        boolean moduleActive = activeModuleFilter != null && !activeModuleFilter.isBlank();
        // The request's --test-scope. Read from the controls the reranker ALREADY receives, so this
        // needs no signature change. ANY (the default) is a strict no-op.
        TestScope testScope = controls == null || controls.queryFilters() == null
                ? TestScope.ANY : controls.queryFilters().testScope();

        // The lexical artifactIds already present in the USER-VISIBLE block — never re-append one
        // (lexical dedup, D6). The PRE-filter seed set is NOT the dedup target (FR-010).
        Set<String> lexicalIds = new LinkedHashSet<>();
        for (RankedResult row : lexical) {
            lexicalIds.add(row.artifactId());
        }


        // Feature 299 (D1/FR-006a): retain the priority (subject) seeds AHEAD of the truncated lexical
        // slice — they are exempt from the MAX_SEEDS window so a lexically buried subject still expands.
        // Empty priority ⇒ `seeds` is exactly the pre-299 `seedRows.subList(0, MAX_SEEDS)` (byte-identity).
        List<RankedResult> lexicalSlice = lexicalSeedRows.size() > MAX_SEEDS
                ? lexicalSeedRows.subList(0, MAX_SEEDS) : lexicalSeedRows;
        Set<String> prioritySeedIds = new LinkedHashSet<>();
        // Feature 309 (D4/FR-013): a priority seed may itself carry an ATTRIBUTION — a member seed's
        // `seedSubjectId` is the declaring type the user actually named. Stamping the walk's start node
        // would answer "which node did we walk from", not "which subject brought this row in", and would
        // make the field mean two different things depending on a flag. Attribution therefore rides the
        // seed row; type-seeded rows carry null here and behave exactly as they did in feature 299.
        Map<String, String> prioritySeedAttribution = new LinkedHashMap<>();
        for (RankedResult p : priority) {
            prioritySeedIds.add(p.artifactId());
            prioritySeedAttribution.put(p.artifactId(),
                    p.seedSubjectId() == null ? p.artifactId() : p.seedSubjectId());
        }
        List<RankedResult> seeds;
        if (priority.isEmpty()) {
            seeds = lexicalSlice;
        } else {
            List<RankedResult> combined = new ArrayList<>(priority.size() + lexicalSlice.size());
            combined.addAll(priority);
            for (RankedResult s : lexicalSlice) {
                if (!prioritySeedIds.contains(s.artifactId())) {
                    combined.add(s); // a lexical seed already carried as a priority seed is not walked twice
                }
            }
            seeds = combined;
        }
        Set<String> scope = effectiveScope(controls, appendixFollows);

        // ---------------------------------------------------------------------------------------
        // Feature 311, PASS 1 — collect every qualifying candidate WITHOUT truncating, and count the
        // coupling degree over that whole population.
        //
        // Why a separate pass (research R1). FR-003 requires the coupling degree be EXACT over all
        // qualifying candidates. The per-seed quota runs inside this loop, so counting as we go would
        // make a candidate's degree depend on how many seeds had already been processed and on what
        // each of those had already discarded — the candidate would rank low BECAUSE it was already
        // cut, which is self-confirming and invisible from the output.
        //
        // D0 is unchanged (contract S3/S3a). Every predicate below is where it is today, in the order
        // it is today, including the inline lexical dedup that D0 explicitly permits ("the guard and
        // lexical-dedup are membership predicates and MAY be applied inline in the per-seed loop").
        // The only thing inserted is a non-mutating OBSERVATION point between the last predicate and
        // the quota.
        // ---------------------------------------------------------------------------------------
        List<List<Candidate>> perSeedLists = new ArrayList<>(seeds.size());
        // FR-002: coupling is keyed on distinct (seedId, linkType, candidateId) TRIPLES, so parallel
        // same-type edges from one seed collapse to one while a different link type counts again.
        //
        // MEASURED CONSTRAINT, found by the O2 oracle failing RED (evidence §2): the degree CANNOT be
        // counted from `traversal.hops()`. `findImpactedScoped` keys its `visited` set on the source
        // artifact id alone, so a caller reached from one seed by both `calls` and `injects` yields a
        // single hop carrying whichever link type sorted first — the second is discarded as a cycle.
        // Counting hops would therefore silently make FR-004's different-link-type clause unreachable
        // while appearing to work. The fix is local: count the triples from the snapshot's own reverse
        // edges, which the reranker already holds. The walk itself stays untouched (FR-013/R10) — this
        // reads the same edges the walk read, it does not re-walk.
        Set<String> couplingTriples = new LinkedHashSet<>();
        Map<String, Integer> couplingDegree = new LinkedHashMap<>();
        // Reused across seeds and cleared at the end of each — membership is only ever asked within
        // the seed currently being walked.
        Set<String> qualifyingForSeed = new LinkedHashSet<>();
        // Feature 343 (FR-005/FR-006): graph expansion is the second flagship `calls` walk, so it passes a
        // NON-NULL policy. The SAME instance also gates the coupling loop below — see the comment there.
        CallsFacetPolicy callsFacetPolicy =
                new CallsFacetPolicy(controls.includeMentions(), controls.includeMay());
        boolean anyDeferred = false;
        for (RankedResult seed : seeds) {
            ImpactTraversalResult traversal =
                    graphTraversal.findImpacted(snapshot, seed.artifactId(), MAX_HOPS, scope,
                            callsFacetPolicy);
            List<Candidate> perSeed = new ArrayList<>();
            for (ImpactHop hop : traversal.hops()) {
                Confidence hopConfidence = hop.confidence();
                if (hopConfidence.weight() < minEdgeConfidence) {
                    continue; // floor (D3, strictly-below)
                }
                Optional<Artifact> neighbourOpt = snapshot.artifact(hop.artifactId());
                if (neighbourOpt.isEmpty()) {
                    continue; // drop dangling (D7) — neighbour absent from snapshot
                }
                Artifact neighbour = neighbourOpt.get();
                // Active-filter guard (FR-002b / D2b) — BEFORE the per-seed quota so a wrong-kind/module
                // neighbour never consumes a quota slot. A kind-excluded seed's REQUESTED-kind neighbours
                // pass; a precise control's different-kind neighbours are dropped (no dilution).
                if (kindActive && !kinds.contains(neighbour.kind())) {
                    continue;
                }
                if (moduleActive && !activeModuleFilter.equals(neighbour.module())) {
                    continue;
                }
                // --test-scope, applied to the appendix for the same reason the kind/module guards
                // are here: a rejected neighbour must not consume a quota slot. Before this, the
                // filter was applied to the lexical phase and silently ignored by the whole GRAPH
                // class — `--test-scope PROD` returned a byte-identical ranking with a
                // graph-injected test row still at rank 1. It matters because ER's expansion is
                // covering-test discovery (seed a class, walk reverse `tests`), so on the 43 Java
                // tasks of SWE-bench Multilingual 72 of 94 appendix rows were test files competing
                // for rank with production code. Filtering BEFORE the quota means a PROD-scoped
                // query buys production neighbours with the slots those rows would have taken.
                if (!TestScopePredicate.admits(testScope, neighbour.sourceLocation())) {
                    continue;
                }
                // Lexical dedup (D6), and feature 473's windowed form of it (D6′). With no protected set
                // every lexical row is protected: exactly the pre-473 rule. With one, only the rows the
                // first page serves are skipped; a deeper lexical copy makes the neighbour DEFERRED.
                boolean inLexical = lexicalIds.contains(hop.artifactId());
                if (protectedLexicalIds == null ? inLexical : protectedLexicalIds.contains(hop.artifactId())) {
                    continue; // never crowd out / duplicate a lexical row the page serves
                }
                boolean deferred = protectedLexicalIds != null && inLexical;
                anyDeferred |= deferred;
                double score = clampScore(seed.score() * hopConfidence.weight()); // D2
                ExpansionProvenance provenance = new ExpansionProvenance(seed.artifactId(), seed.score(),
                        hop.linkType(), hopConfidence, hop.hopDistance());
                // Feature 528 (FR-002): the candidate's own link, against the accepted declarations; stamped here only.
                perSeed.add(new Candidate(neighbour, score, provenance, deferred,
                        appendixFollows.contains(hop.linkType())));
                qualifyingForSeed.add(hop.artifactId());
            }
            perSeedLists.add(perSeed);
            // ● D0a OBSERVE — non-mutating. Nothing is reordered or removed here. This reads the
            // same in-scope, above-floor reverse edges the walk just crossed and counts the distinct
            // (seed, linkType, candidate) triples among them, restricted to the candidates that
            // actually qualified for THIS seed — so a guard-dropped or dangling neighbour contributes
            // no coupling, and the count matches the population the quota is about to order.
            for (Link reverseEdge : snapshot.linksTo(seed.artifactId())) {
                if (!scope.contains(reverseEdge.type())) {
                    continue; // out of this request's scope — the walk did not cross it either
                }
                if (reverseEdge.confidence().weight() < minEdgeConfidence) {
                    continue; // the same floor (D3) the walk applied — a dropped edge is not coupling
                }
                // Feature 343: the same calls-facet gate the walk applied, for the same reason as the two
                // gates above — this loop's contract is that it "reads the same edges the walk read". A
                // walk-side edge gate that is not mirrored here lets a filtered `may` calls edge contribute
                // coupling degree for a candidate that qualified through `injects`, which is the silent
                // divergence the honesty block below was written to prevent. Note the fail-open branches
                // live in CallsFacetPolicy, NOT here: an unlabelled or one-key-only calls triple must still
                // increment couplingDegree at default, exactly as the walk still crosses it.
                if (!CallsFacetPolicy.keep(callsFacetPolicy, reverseEdge)) {
                    continue;
                }
                String candidateId = reverseEdge.sourceId();
                if (!qualifyingForSeed.contains(candidateId)) {
                    continue;
                }
                if (couplingTriples.add(
                        seed.artifactId() + TRIPLE_SEPARATOR + reverseEdge.type() + TRIPLE_SEPARATOR
                                + candidateId)) {
                    couplingDegree.merge(candidateId, 1, Integer::sum);
                }
            }
            qualifyingForSeed.clear();
        }
        // Stamp the exact degree onto every candidate before ANY bounded selection reads it, so both
        // selections see the same request-wide number (contract S1/S2, research R1a).
        for (List<Candidate> perSeed : perSeedLists) {
            for (Candidate candidate : perSeed) {
                candidate.couplingDegree = couplingDegree.getOrDefault(candidate.neighbour.id(), 1);
            }
        }

        // Feature 473 (plan D1): the bounded selection runs over freshly allocated per-seed lists, because
        // PASS 2 sorts them in place. `control` never sees a deferred candidate, so it is the pre-473
        // appendix. Candidates are shared read-only: their one mutable field was stamped above.
        //
        // `windowed` is control's winners PLUS the deferred offers, never a second quota/fill/cap over a
        // mixed population. A deferred candidate in the quota could push out a pure-graph row control
        // served, and with the fill skipped that row would leave the response entirely (diff gate r1,
        // Opus). Here no control row is ever displaced: a promotion only moves an artifact from the
        // lexical block into the appendix, and every deferred row that does not fit is dropped later
        // (AppendixLexicalPromotion), which also requires the lexical copy to survive the filters, so the
        // served artifact set is control's. The appendix may hold up to MAX_INJECTED + effectiveBudget
        // rows, because each promotion moves a row out of the lexical block into it.
        int baseRank = lexical.size();
        Comparator<TieBreakCandidate> order = rule.comparator();
        List<List<Candidate>> controlLists = copyOf(perSeedLists, false);
        List<Candidate> controlWinners = choose(controlLists, order);
        Appendix control = materialize(controlWinners, baseRank, distinctCount(controlLists), prioritySeedIds,
                prioritySeedAttribution);
        if (!anyDeferred) {
            return Windowed.of(control);
        }
        List<Candidate> union = new ArrayList<>(controlWinners);
        union.addAll(deferredOffers(perSeedLists, order));
        union.sort(order);
        Appendix windowed = materialize(union, baseRank, distinctCount(perSeedLists), prioritySeedIds,
                prioritySeedAttribution);
        return new Windowed(control, windowed);
    }

    /**
     * Feature 473: the deferred candidates offered to the windowed appendix. Per seed, the top
     * {@link #MAX_PER_SEED} deferred candidates by the rule (the same fairness bound the quota applies),
     * then the multi-seed merge (D6). Deferred and pure candidates never compete for a slot here.
     */
    private static List<Candidate> deferredOffers(List<List<Candidate>> perSeedLists,
            Comparator<TieBreakCandidate> order) {
        Map<String, Candidate> offers = new LinkedHashMap<>();
        for (List<Candidate> perSeed : perSeedLists) {
            List<Candidate> deferred = new ArrayList<>();
            for (Candidate candidate : perSeed) {
                if (candidate.deferred) {
                    deferred.add(candidate);
                }
            }
            deferred.sort(order);
            for (int i = 0; i < Math.min(MAX_PER_SEED, deferred.size()); i++) {
                mergeWinner(offers, deferred.get(i));
            }
        }
        return new ArrayList<>(offers.values());
    }

    /** Per-seed lists for one selection: fresh lists, deferred candidates included only on request. */
    private static List<List<Candidate>> copyOf(List<List<Candidate>> perSeedLists, boolean withDeferred) {
        List<List<Candidate>> copies = new ArrayList<>(perSeedLists.size());
        for (List<Candidate> perSeed : perSeedLists) {
            List<Candidate> copy = new ArrayList<>(perSeed.size());
            for (Candidate candidate : perSeed) {
                if (withDeferred || !candidate.deferred) {
                    copy.add(candidate);
                }
            }
            copies.add(copy);
        }
        return copies;
    }

    /**
     * FR-022's {@code considered} for one candidate population. See {@link #choose} for why it is counted
     * from the candidates themselves.
     */
    private static int distinctCount(List<List<Candidate>> perSeedLists) {
        Set<String> distinctCandidates = new LinkedHashSet<>();
        for (List<Candidate> perSeed : perSeedLists) {
            for (Candidate candidate : perSeed) {
                distinctCandidates.add(candidate.neighbour.id());
            }
        }
        return distinctCandidates.size();
    }

    /**
     * The bounded selection: per-seed quota (D4), budget fill (319), global cap (D5). Unchanged by
     * feature 473 except that it is now a method returning the capped winners in order, so the windowed
     * appendix can be built on top of the control selection (see {@code expandCore}).
     */
    private static List<Candidate> choose(List<List<Candidate>> perSeedLists, Comparator<TieBreakCandidate> order) {
        // FR-022's `considered`: DISTINCT candidates at the observation point — post-guard,
        // post-lexical-dedup, pre-truncation. Deliberately NOT the global cap's input, which the
        // per-seed quota has already thinned and which would understate the sample ("25 of 50" where
        // the honest answer is "25 of 295").
        //
        // Counted from the candidates themselves, NOT from `couplingDegree.size()`. The two agree
        // whenever every qualifying hop has a matching in-scope, above-floor reverse edge — which it
        // does, since the hop came from exactly such an edge — but deriving the honesty number from
        // the coupling map would make a silent divergence report "all N returned" for a page that had
        // in fact been truncated. An honesty signal must not depend on an invariant holding.

        // ---------------------------------------------------------------------------------------
        // PASS 2 — the existing selection, unchanged except for which comparator it sorts with.
        // ---------------------------------------------------------------------------------------
        // Per-neighbour winner across all seeds (multi-seed dedup, D6): keep the highest-score row; on a
        // score tie keep the one whose seed artifactId sorts first (deterministic winning provenance).
        Map<String, Candidate> winners = new LinkedHashMap<>();
        for (List<Candidate> perSeed : perSeedLists) {
            // per-seed quota (D4) — top MAX_PER_SEED by the rule, BEFORE the cross-seed dedup/cap.
            perSeed.sort(order);
            int kept = Math.min(MAX_PER_SEED, perSeed.size());
            for (int i = 0; i < kept; i++) {
                mergeWinner(winners, perSeed.get(i));
            }
        }

        // ---------------------------------------------------------------------------------------
        // PASS 2b (feature 319 / ROADMAP #85) — the budget fill.
        //
        // The per-seed quota above is a FAIRNESS rule: the response is bounded by MAX_INJECTED either
        // way, so the quota's only real job is to stop one seed monopolising the budget WHEN OTHER
        // SEEDS WANT IT. The measured defect was that it went on enforcing fairness when nobody else
        // was asking — on every covers query in the OpenMRS roster the appendix returned exactly five
        // known-correct, EXACT-confidence test methods against ground truth of ten to twenty-four,
        // while up to twenty response slots sat empty. That is not a bounded response; it is a
        // withheld one.
        //
        // So: allocate by the quota first, then hand whatever the global cap still has spare to the
        // seeds that still have admissible neighbours. On a single-dominant-seed query this fills the
        // page; on a crowded one the quota has already had its say and there is nothing spare to give.
        //
        // Two deliberate restraints, both about not changing more than the defect requires:
        //
        //   1. Leftovers are sorted with the SAME comparator as pass 2, so the fill is a continuation
        //      of the existing order rather than a second, differently-ranked block.
        //   2. A leftover whose artifact is ALREADY a winner is skipped rather than merged. Merging
        //      could replace the winning provenance of a row the quota already admitted, which would
        //      silently move that row's `seedSubjectId` attribution — a change to what the response
        //      CLAIMS about a row, made as a side effect of filling spare capacity. The fill is
        //      strictly additive; it never re-decides a row that pass 2 settled.
        // ---------------------------------------------------------------------------------------
        if (winners.size() < MAX_INJECTED) {
            List<Candidate> leftovers = new ArrayList<>();
            for (List<Candidate> perSeed : perSeedLists) {
                for (int i = Math.min(MAX_PER_SEED, perSeed.size()); i < perSeed.size(); i++) {
                    leftovers.add(perSeed.get(i));
                }
            }
            // Duplicate leftovers for the SAME neighbour are resolved by `mergeWinner` — the rule this
            // class documents at the top of the merge section — and not by whichever copy the sort
            // happened to place first. WHEN their scores are equal, two leftovers for one neighbour tie
            // on score, coupling and candidate id, which is the same id (since 528 they may differ on
            // the declared-follow bit, which `mergeWinner` ignores) — so a bare `put` let stable-sort
            // order, i.e. seed iteration order, pick the winning provenance. At UNEQUAL scores
            // sort-then-first-wins already agreed with `mergeWinner`; the score tie is the only place the
            // two diverged. That would make `winningSeedByArtifactId`
            // and `seedSubjectId` name a seed the stated rule does not choose. Found by the final
            // reviewer; the fill was deterministic but inconsistent with pass 2.
            Map<String, Candidate> fillWinners = new LinkedHashMap<>();
            for (Candidate leftover : leftovers) {
                if (!winners.containsKey(leftover.neighbour.id())) {
                    mergeWinner(fillWinners, leftover);
                }
            }
            List<Candidate> fillable = new ArrayList<>(fillWinners.values());
            fillable.sort(order);
            for (Candidate leftover : fillable) {
                if (winners.size() >= MAX_INJECTED) {
                    break;
                }
                winners.put(leftover.neighbour.id(), leftover);
            }
        }

        // Global cap (D5, LAST) — top MAX_INJECTED of the post-quota, post-fill, post-dedup union by
        // the rule. Still LAST, and still authoritative: the fill above never exceeds it, so the cap
        // remains the single place the response size is decided.
        List<Candidate> union = new ArrayList<>(winners.values());
        union.sort(order);
        return new ArrayList<>(union.subList(0, Math.min(MAX_INJECTED, union.size())));
    }

    /** Materialization of selected candidates, in the given order, with subject-seed provenance. */
    private static Appendix materialize(List<Candidate> selected, int baseRank, int consideredCount,
            Set<String> prioritySeedIds, Map<String, String> prioritySeedAttribution) {
        List<RankedResult> appendix = new ArrayList<>(selected.size());
        Map<String, String> winningSeedByArtifactId = new LinkedHashMap<>();
        for (int i = 0; i < selected.size(); i++) {
            Candidate winner = selected.get(i);
            RankedResult row = winner.toRankedResult(baseRank + i + 1);
            // Feature 299 (FR-010): stamp machine-readable subject-seed provenance when this neighbour's
            // WINNING hop originated from a priority (subject) seed. A neighbour reachable from both a
            // lexical and a priority seed is stamped only if the priority provenance won the merge.
            String winningSeedId = winner.provenance.seedArtifactId();
            if (prioritySeedIds.contains(winningSeedId)) {
                row = row.withSeedSubjectId(prioritySeedAttribution.get(winningSeedId));
            }
            appendix.add(row);
            winningSeedByArtifactId.put(row.artifactId(), winningSeedId);
        }
        return new Appendix(appendix, winningSeedByArtifactId, consideredCount);
    }

    /**
     * Feature 293: the effective reverse-scope union — call-family edges when {@code graphExpand} is on,
     * inheritance edges when {@code implExpand} is on. One walk per seed over the union (FR-023).
     *
     * <p>Feature 309 (D3): widened from private to <b>public</b> so {@link SubjectMemberSeedExpander}
     * ranks candidate members by their degree over the SAME scope this walk will cross, and so
     * {@code RetrievalService} — which lives in the parent package — can pass it. Duplicating the union
     * in a second class is how the two drift, and 293's FR-023 ("one walk per seed over the union") is a
     * single-source-of-truth statement. Public rather than package-private only because of that package
     * boundary; the two scope sets it unions are already public constants, so this exposes nothing new.
     *
     * <p>Feature 526: {@code appendixFollows} is the set the plugins declared and the registry accepted. There is no
     * one-argument form, so no reader can compute a scope that silently omits it; a reader with no declarations
     * passes {@code Set.of()} and says so.
     */
    public static Set<String> effectiveScope(RetrievalControls controls, Set<String> appendixFollows) {
        if (controls == null) {
            return Set.of();
        }
        // Feature 371 — the tier scope is resolved ONLY when the control asks for it. Passing
        // semanticGroupScope() as an argument would evaluate it on EVERY search including the shipped
        // default, which the final review caught: it forces two ServiceLoader scans and a
        // descriptor() call per plugin onto a path that previously did none, and turns a
        // ServiceConfigurationError from any provider into an ExceptionInInitializerError — and then
        // a NoClassDefFoundError for the rest of the JVM — on the default path. The whole premise of
        // this feature is that OFF costs nothing observable.
        Set<String> semanticScope = controls.semanticGroupExpand() ? semanticGroupScope() : Set.of();
        return effectiveScope(controls, appendixFollows, semanticScope);
    }

    /**
     * Feature 371 — the same computation with the tier-declared scope supplied explicitly.
     *
     * <p>The seam exists because {@code retrieval-core-runtime} cannot see the plugin modules: plugins
     * depend on core-api, never the reverse, so a {@code ServiceLoader} scan inside this module's own
     * tests legitimately finds nothing. Production is unaffected — the distribution jar carries every
     * plugin and the context classloader sees them — but a unit test asserting the ON path would
     * otherwise pass against an empty scope, which is a false green rather than a real one.
     * {@code retrieval-tests} covers the real-classpath wiring; this covers the merge rule.
     */
    static Set<String> effectiveScope(RetrievalControls controls, Set<String> appendixFollows,
            Set<String> semanticScope) {
        Set<String> scope = new LinkedHashSet<>();
        if (controls.graphExpand()) {
            scope.addAll(SCOPED_LINK_TYPES);
            // Feature 526: the plugin-declared follows ride on graphExpand alone. They are not a tier widening, so
            // semanticGroupExpand does not gate them; with no declaration this adds nothing.
            if (appendixFollows != null) {
                scope.addAll(appendixFollows);
            }
            // Feature 371: tier-driven widening rides on graphExpand, because it widens the SAME reverse
            // walk. With semanticGroupExpand off — the shipped default — it adds nothing beyond the frozen
            // eight and the accepted follows above.
            if (controls.semanticGroupExpand()) {
                scope.addAll(semanticScope);
            }
        }
        if (controls.implExpand()) {
            scope.addAll(IMPL_SCOPED_LINK_TYPES);
        }
        return Set.copyOf(scope);
    }

    /**
     * Multi-seed dedup merge (D6): keep the higher-score row; on a score tie keep the one whose seed
     * artifactId sorts first (deterministic winning provenance, FR-010/FR-017).
     */
    private static void mergeWinner(Map<String, Candidate> winners, Candidate incoming) {
        String id = incoming.neighbour.id();
        Candidate existing = winners.get(id);
        if (existing == null) {
            winners.put(id, incoming);
            return;
        }
        if (incoming.score > existing.score) {
            winners.put(id, incoming);
        } else if (incoming.score == existing.score
                && incoming.provenance.seedArtifactId().compareTo(existing.provenance.seedArtifactId()) < 0) {
            winners.put(id, incoming);
        }
        // else keep existing (higher score, or equal score with a lower-or-equal seed artifactId).
    }

    private static double clampScore(double score) {
        if (score < 0.0) {
            return 0.0;
        }
        return Math.min(score, 1.0);
    }

    /** A qualifying neighbour with its score and proof trace, pre-row-materialization. */
    private static final class Candidate implements TieBreakCandidate {
        private final Artifact neighbour;
        private final double score;
        private final ExpansionProvenance provenance;
        /**
         * Feature 311 (FR-002/FR-003): the request-wide coupling degree, written exactly once between
         * pass 1 and pass 2 and never read before it is written.
         *
         * <p>Not final because it is a property of the whole candidate population, which does not
         * exist when an individual candidate is constructed. The alternative — a parallel
         * {@code Map<String,Integer>} threaded into both comparators — is two things that must stay in
         * sync with nothing forcing them to, which is exactly the shape that let feature 302's line
         * data drift. Defaults to 1 so a candidate is never ordered as though it had no edge at all.
         */
        private int couplingDegree = 1;

        /** Feature 473: a neighbour whose lexical copy lies outside the protected window (D6′). */
        private final boolean deferred;

        /** Feature 528: reached through an accepted appendix follow (the link {@code provenance} names). */
        private final boolean declaredFollow;

        private Candidate(Artifact neighbour, double score, ExpansionProvenance provenance,
                boolean deferred, boolean declaredFollow) {
            this.neighbour = neighbour;
            this.score = score;
            this.provenance = provenance;
            this.deferred = deferred;
            this.declaredFollow = declaredFollow;
        }

        @Override
        public double score() {
            return score;
        }

        @Override
        public int couplingDegree() {
            return couplingDegree;
        }

        @Override
        public String artifactId() {
            return neighbour.id();
        }

        @Override
        public boolean declaredFollow() {
            return declaredFollow;
        }

        /** Materialize the GRAPH RankedResult (data-model §3): band = weakest hop, honest location. */
        private RankedResult toRankedResult(int rank) {
            String sourceLocation = neighbour.sourceLocation();
            boolean evidenceAvailable = sourceLocation != null && !sourceLocation.isBlank();
            // The STRUCTURED location is what every renderer reads: ArtifactRefFactory.compactRef
            // builds its `location` object from RankedResult.location() and ignores the flat string.
            // Leaving it null published {"rangePrecision":"UNKNOWN","coordinateSource":"NONE"} — no
            // path — on a row that simultaneously asserted evidenceAvailable: true. Measured on the
            // 43 Java tasks of SWE-bench Multilingual, ALL 94 graph-expansion hits carried no path,
            // so graph expansion contributed zero file-level results. The deriver keeps the
            // precision labels honest (FILE_ONLY for a bare path) and returns UNKNOWN/NONE for a
            // blank string, so a neighbour with no location still gains none.
            SourceLocation structuredLocation =
                    SourceLocationDeriver.deriveFromSourceLocation(sourceLocation);
            return new RankedResult(
                    neighbour.id(),
                    neighbour.id(),
                    neighbour.name(),
                    neighbour.qualifiedName() == null ? "" : neighbour.qualifiedName(),
                    MatchPhase.GRAPH,
                    rank,
                    score,
                    List.of(),
                    sourceLocation,
                    evidenceAvailable,
                    provenance.explanation(),
                    provenance.hopConfidence(),
                    List.of(),
                    neighbour.kind(),
                    neighbour.module(),
                    null,
                    structuredLocation,
                    null,
                    roleFromFields(neighbour));
        }
    }

    private static String roleFromFields(Artifact neighbour) {
        Object roleField = neighbour.fields().get("role");
        return roleField instanceof String s ? s : null;
    }
}
