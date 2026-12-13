package io.effective.retrieval.core.api.model;

import java.util.Set;

public record RetrievalControls(
        double minScore,
        int maxResults,
        int maxResponseSize,
        int maxHops,
        int maxDepth,
        int bm25MaxCandidates,
        boolean includeLowConfidence,
        Set<String> allowedLinkTypes,
        Set<String> intermediateKinds,
        DetailLevel detailLevel,
        QueryFilters queryFilters,
        // Feature 133: opt-in to restore BM25-only ("fuzzy") matches that the negative-control
        // suppression policy would otherwise withhold. Default false (suppression ON).
        boolean includeFuzzyMatches,
        // Feature 280: opt-in to the graph-aware retrieval appendix — when true, RetrievalService appends a
        // bounded, confidence-ranked, proof-carrying reverse-hop GRAPH block after the lexical block.
        // Default false (OFF) ⇒ byte-identical to the pre-feature build.
        boolean graphExpand,
        // Feature 287: opt-in to the `lexical.` cross-tier link tier (resolves_config_key/binds_class) at
        // the impact reverse-walk chokepoint. Default false (OFF) ⇒ impact stays byte-identical to the
        // pre-feature build even once the tier is materialized in the graph.
        boolean includeLexical,
        // Feature 289: a nullable confidence-band floor (weight-based, NOT ordinal) applied by
        // RetrievalService AFTER the Bm25SuppressionPolicy cap and AFTER the graph-expansion append.
        // null (default) ⇒ no floor, byte-identical to the pre-feature build. No validation — any
        // enum value (including null) is valid.
        Confidence minConfidence,
        // Feature 289: a MatchPhase exclude set applied by RetrievalService over the same post-cap/
        // post-append list. Empty (default) ⇒ exclude none, byte-identical to the pre-feature build.
        Set<MatchPhase> phaseFilter,
        // Feature 293: opt-in to the interface→implementation inheritance-hop appendix — when true,
        // GraphExpansionReranker also walks reverse implements/overrides/extends edges. Default false
        // (OFF) ⇒ byte-identical to the pre-feature build. Independent of graphExpand (FR-023).
        boolean implExpand,
        // Feature 295: opt-in recall floor — when the no-anchor suppression pass would empty the set,
        // keep dropped rows capped to HEURISTIC instead. Default false (OFF) ⇒ byte-identical.
        boolean recallFloor,
        // Feature 296: default-ON message-bundle i18n demoter in Bm25SuppressionPolicy. When false,
        // the demoter is fully bypassed (byte-identical to pre-feature). Default true (ON).
        boolean roleDemote,
        // Feature 297: opt-in type-rollup — collapse matched member-kind rows under their containing
        // type as bounded child sub-rows in rank(). Default false (OFF) ⇒ byte-identical.
        boolean collapseMembers,
        // Feature 299: opt-in subject-seeded graph expansion — when true, RetrievalService resolves
        // identifier-shaped query tokens to concrete artifacts by name (independent of BM25 rank) and
        // injects them as priority seeds into graph/inheritance expansion. Default false (OFF) ⇒
        // byte-identical to the pre-feature build. Contributes seeds only when graphExpand and/or
        // implExpand is also on (else no-op).
        boolean subjectSeed,
        // Feature 309: opt-in member-aware subject seeding — when true, a resolved subject of a Java
        // TYPE kind additionally seeds the method/constructor artifacts it declares, so the depth-1
        // reverse `calls` walk can reach the callers a type seed structurally cannot (no `calls` edge
        // targets a type). Default false (OFF) ⇒ byte-identical to the pre-feature build. Has effect
        // only when subjectSeed is ALSO on and graph and/or inheritance expansion is on (else no-op).
        boolean memberSeed,
        // Feature 310: the GRAPH appendix placement strategy name — `reserved-budget` (the default
        // whenever graph and/or inheritance expansion is on) or `trailing` (feature 280's order:
        // appendix after the ENTIRE lexical block). A nullable STRING resolved through
        // AppendixPlacements, deliberately not an enum: a closed enum here would make a test-only
        // strategy unselectable without editing production code, and the constitution forbids closed
        // enums in core for this class of extension point. No validation — an unknown name resolves
        // to the default rather than failing the request (310 FR-018). null (default) ⇒ unset; inert
        // when expansion is off, so the shipped default path stays byte-identical.
        String appendixPlacement,
        // Feature 311: the tie-break rule name governing BOTH bounded selections in graph expansion —
        // the per-seed quota and the global cap. `subject-coupling` (the default whenever an appendix
        // is produced) orders `score desc -> coupling degree desc -> declared appendix follow first (528)
        // -> artifactId asc`; `alphabetical`
        // is feature 280's original `score desc -> artifactId asc`, kept selectable as the A/B control
        // arm and the operator escape hatch. Nullable STRING resolved through TieBreakRules for the
        // same reason `appendixPlacement` is: a closed enum would make a test-only rule unselectable,
        // and the constitution forbids closed enums in core for this class of extension point. No
        // validation — an unknown name resolves to the default rather than failing the request
        // (311 FR-011). null (default) => unset; inert when expansion is off, so the shipped default
        // path stays byte-identical.
        String tieBreak,
        // Feature 343 (FR-005): widen the flagship `calls` walks to include hops labelled
        // invocationForm = method-ref. The FILTER is the default (on) and the WIDEN is default false, so
        // this is an affirmative opt-in like includeLexical, not a negation like --no-graph-expand.
        // Applies to `impact` and `search_artifacts` graph expansion only; explain_related echoes the
        // labels and never filters.
        boolean includeMentions,
        // Feature 343 (FR-006): widen the same two walks to include hops labelled targetResolution = may
        // (declaring-class fallback). Default false. Independent of includeMentions — a method-ref that is
        // `must` is still dropped by the form axis, and a `direct` that is `may` is still dropped by this
        // one. It does NOT control `overrides` expansion or PolymorphicCallerUnion membership (FR-012):
        // ROADMAP #170's 53-candidate fan-out comes from `overrides` edges walked at query time, not from
        // `calls` fields, so reading this as a blast-radius control is a misreading the schema description
        // must actively prevent.
        boolean includeMay,
        // Feature 364 (ROADMAP #90): the appendix WINDOW posture name — `reserved` (the shipped
        // default: the GRAPH appendix is taken FROM the requested result size, as it always has been)
        // or `additive` (the appendix is ADDED to it, so turning expansion on cannot evict a row the
        // expansion-off posture would have served). Orthogonal to `appendixPlacement`: placement
        // decides the merged ORDER, this decides where that order is CUT, and every combination is
        // valid — which is why it is a separate control rather than a third placement name. Nullable
        // STRING resolved through AppendixWindows for the same reason the other two are: a closed enum
        // would make a test-only window unselectable without editing production code. No validation —
        // an unknown name resolves to the default rather than failing the request. null (default) =>
        // unset; inert when no appendix row lands on the page, so the shipped default path stays
        // byte-identical.
        String appendixWindow,

        // Feature 371 (ROADMAP #192): follow link types by their plugin-declared SEMANTIC TIER rather
        // than by the closed, core-held name lists the two scope consumers used to carry. false (the
        // shipped default) => both consumers read their FROZEN pre-371 followed-sets from
        // link-scope-baseline-ranking.json, so the served default is byte-identical to the pre-feature
        // build. true => the graph appendix additionally follows every type declared into
        // {STRUCTURAL_STRONG, STRUCTURAL_MEDIUM, CROSS_STACK, DATA_ACCESS, TEST}, and packet expansion
        // additionally follows every declared type that has no explicit weight, at its tier-derived
        // weight. An EXPLICIT weight always wins, so no existing score is retuned.
        //
        // The default flip is deliberately NOT this feature's to make: it is a ranking change whose
        // named risk is harm, and ROADMAP #223 established that the current moat roster can register a
        // loss on only 5 of 55 rows, so nothing here can certify the harm it would risk.
        boolean semanticGroupExpand,

        // Feature 384 (ROADMAP #277, FR-007): how a long query is handled. `auto` (the shipped
        // default) reduces a query longer than QueryGuardBounds.THRESHOLD to its first line plus the
        // identifiers extracted from its body, and reports the rewrite as `queryReduction`.
        // `verbatim` never reduces and reproduces the pre-feature outcome exactly, for ANY query.
        //
        // A nullable STRING, not an enum, for the same reason `tieBreak` and `appendixWindow` are:
        // an unrecognised value resolves to the shipped default rather than failing a public tool
        // input. The PARSE default is the literal null, never the string "auto" — a default read at
        // the parse site is a SECOND default, free to drift from the served one the way graphExpand's
        // did. QueryGuardBounds.resolveMode is the single resolution point.
        String queryMode,

        // Feature 402 (ROADMAP #323, FR-001): subject-anchor promotion. When true (and subjectSeed is
        // on), the lexical rows of the artifacts SubjectSeedResolver resolved from the query's
        // identifier-shaped tokens move directly below the leading row of the lexical block (feature 481;
        // 402 put them first and 419 held that), relative order kept, scores
        // untouched, when they span at most ANCHOR_FILE_CAP distinct files. Positional only: the graph
        // appendix is seeded from the un-promoted block and is byte-identical to control-off. Default
        // false at ALL FOUR defaulting layers (record, schema, MCP parse fallback, CLI no-flag), so
        // there is no ControlDefaultDivergences entry; feature 401's guards observe it by reflection.
        boolean subjectAnchor,

        // Feature 407 (ROADMAP #324, FR-001): the OUTPUT projection of a search_artifacts page —
        // NONE (default) is the flat page, FILE nests the same rows under one header per file. Read
        // only by the renderer, never by the read model, and deliberately NOT part of
        // SearchCursorCodec.fingerprint: a projection changes the page's shape, not which rows it
        // holds, so a cursor minted under one projection resumes the same result set under the other.
        GroupBy groupBy,

        // Feature 490 (FR-013b): impact's widen for links a plugin marked defaultWalk=exclude (today the
        // Java plugin's import-only type-reference links). false at all four defaulting layers, so the
        // shipped default walk never crosses such a link; true admits them, and so does naming the
        // link's type in allowedLinkTypes. Read only through DefaultWalkPolicy, never by link type.
        boolean includeImportOnly,

        // Feature 506 (gap G7, FR-001): the opt-in doc sink. When true, the LAST ordering step of
        // search_artifacts re-pours the lexical rows with code first and `doc.*` rows after, into the
        // positions lexical rows held; GRAPH rows and rank numbers stay put (DocSinkPartition). false at
        // all four defaulting layers, so there is no ControlDefaultDivergences entry. The cursor carries it
        // only when the sink moved a row.
        boolean docSink,

        // Feature 508 (gap G3, FR-001): the opt-in BM25 tail. When true and an eligible multi-token probe
        // would return early, LuceneArtifactSearch also runs the bounded BM25 lane and adds its candidates
        // before ranking, so they sort below every EXACT/PROBE/CONTENT row (phase-first order; no blended
        // score). false at all four defaulting layers, so there is no ControlDefaultDivergences entry. The
        // cursor carries it only when the tail added a row (Bm25TailOutcome#cursorControls).
        boolean bm25Tail
) {
    public RetrievalControls {
        if (minScore < 0.0 || minScore > 1.0) {
            throw new IllegalArgumentException("min_score must be between 0 and 1");
        }
        if (maxResults <= 0 || maxResponseSize <= 0 || maxHops <= 0 || maxDepth <= 0 || bm25MaxCandidates <= 0) {
            throw new IllegalArgumentException("limits must be positive");
        }
        allowedLinkTypes = Set.copyOf(allowedLinkTypes == null ? Set.of() : allowedLinkTypes);
        intermediateKinds = Set.copyOf(intermediateKinds == null ? Set.of() : intermediateKinds);
        detailLevel = detailLevel == null ? DetailLevel.STANDARD : detailLevel;
        queryFilters = queryFilters == null ? QueryFilters.empty() : queryFilters;
        // Feature 289 (FR-009): no validation on minConfidence — null = unset, any enum value valid.
        phaseFilter = Set.copyOf(phaseFilter == null ? Set.of() : phaseFilter);
        groupBy = groupBy == null ? GroupBy.NONE : groupBy;
    }

    /**
     * Feature 508: back-compatible constructor at the prior canonical signature (ending in {@code docSink},
     * feature 506's component). {@code bm25Tail} defaults to false, so every existing positional call site
     * compiles and serves exactly what it did (the 371/384/407/490/506 pattern).
     */
    public RetrievalControls(
            double minScore,
            int maxResults,
            int maxResponseSize,
            int maxHops,
            int maxDepth,
            int bm25MaxCandidates,
            boolean includeLowConfidence,
            Set<String> allowedLinkTypes,
            Set<String> intermediateKinds,
            DetailLevel detailLevel,
            QueryFilters queryFilters,
            boolean includeFuzzyMatches,
            boolean graphExpand,
            boolean includeLexical,
            Confidence minConfidence,
            Set<MatchPhase> phaseFilter,
            boolean implExpand,
            boolean recallFloor,
            boolean roleDemote,
            boolean collapseMembers,
            boolean subjectSeed,
            boolean memberSeed,
            String appendixPlacement,
            String tieBreak,
            boolean includeMentions,
            boolean includeMay,
            String appendixWindow,
            boolean semanticGroupExpand,
            String queryMode,
            boolean subjectAnchor,
            GroupBy groupBy,
            boolean includeImportOnly,
            boolean docSink) {
        this(minScore, maxResults, maxResponseSize, maxHops, maxDepth, bm25MaxCandidates, includeLowConfidence,
                allowedLinkTypes, intermediateKinds, detailLevel, queryFilters, includeFuzzyMatches, graphExpand,
                includeLexical, minConfidence, phaseFilter, implExpand, recallFloor, roleDemote, collapseMembers,
                subjectSeed, memberSeed, appendixPlacement, tieBreak, includeMentions, includeMay, appendixWindow,
                semanticGroupExpand, queryMode, subjectAnchor, groupBy, includeImportOnly, docSink, false);
    }

    /**
     * Feature 506: back-compatible constructor at the prior canonical signature (ending in
     * {@code includeImportOnly}, feature 490's component) — {@code docSink} defaults to false, so every
     * existing positional call site compiles and serves exactly what it did (the 371/384/407/490 pattern).
     */
    public RetrievalControls(
            double minScore,
            int maxResults,
            int maxResponseSize,
            int maxHops,
            int maxDepth,
            int bm25MaxCandidates,
            boolean includeLowConfidence,
            Set<String> allowedLinkTypes,
            Set<String> intermediateKinds,
            DetailLevel detailLevel,
            QueryFilters queryFilters,
            boolean includeFuzzyMatches,
            boolean graphExpand,
            boolean includeLexical,
            Confidence minConfidence,
            Set<MatchPhase> phaseFilter,
            boolean implExpand,
            boolean recallFloor,
            boolean roleDemote,
            boolean collapseMembers,
            boolean subjectSeed,
            boolean memberSeed,
            String appendixPlacement,
            String tieBreak,
            boolean includeMentions,
            boolean includeMay,
            String appendixWindow,
            boolean semanticGroupExpand,
            String queryMode,
            boolean subjectAnchor,
            GroupBy groupBy,
            boolean includeImportOnly) {
        this(minScore, maxResults, maxResponseSize, maxHops, maxDepth, bm25MaxCandidates, includeLowConfidence,
                allowedLinkTypes, intermediateKinds, detailLevel, queryFilters, includeFuzzyMatches, graphExpand,
                includeLexical, minConfidence, phaseFilter, implExpand, recallFloor, roleDemote, collapseMembers,
                subjectSeed, memberSeed, appendixPlacement, tieBreak, includeMentions, includeMay, appendixWindow,
                semanticGroupExpand, queryMode, subjectAnchor, groupBy, includeImportOnly, false);
    }

    /**
     * Feature 490: back-compatible constructor at the prior canonical signature (ending in {@code groupBy},
     * feature 407's component) — {@code includeImportOnly} defaults to false, so every existing positional
     * call site compiles and serves exactly what it did (the 371/384/407 pattern).
     */
    public RetrievalControls(
            double minScore,
            int maxResults,
            int maxResponseSize,
            int maxHops,
            int maxDepth,
            int bm25MaxCandidates,
            boolean includeLowConfidence,
            Set<String> allowedLinkTypes,
            Set<String> intermediateKinds,
            DetailLevel detailLevel,
            QueryFilters queryFilters,
            boolean includeFuzzyMatches,
            boolean graphExpand,
            boolean includeLexical,
            Confidence minConfidence,
            Set<MatchPhase> phaseFilter,
            boolean implExpand,
            boolean recallFloor,
            boolean roleDemote,
            boolean collapseMembers,
            boolean subjectSeed,
            boolean memberSeed,
            String appendixPlacement,
            String tieBreak,
            boolean includeMentions,
            boolean includeMay,
            String appendixWindow,
            boolean semanticGroupExpand,
            String queryMode,
            boolean subjectAnchor,
            GroupBy groupBy
    ) {
        this(minScore, maxResults, maxResponseSize, maxHops, maxDepth, bm25MaxCandidates,
                includeLowConfidence, allowedLinkTypes, intermediateKinds, detailLevel, queryFilters,
                includeFuzzyMatches, graphExpand, includeLexical, minConfidence, phaseFilter, implExpand,
                recallFloor, roleDemote, collapseMembers, subjectSeed, memberSeed, appendixPlacement,
                tieBreak, includeMentions, includeMay, appendixWindow, semanticGroupExpand, queryMode,
                subjectAnchor, groupBy, false);
    }

    /**
     * Feature 407: back-compatible constructor at the prior canonical signature (ending in
     * {@code subjectAnchor}, feature 402's component) — {@code groupBy} defaults to
     * {@link GroupBy#NONE}, the flat page, so every existing positional call site compiles and serves exactly what it did. The 371/384 pattern:
     * feature 330 froze this record's arity, and an overload is how a component is added without
     * reopening that.
     */
    public RetrievalControls(
            double minScore,
            int maxResults,
            int maxResponseSize,
            int maxHops,
            int maxDepth,
            int bm25MaxCandidates,
            boolean includeLowConfidence,
            Set<String> allowedLinkTypes,
            Set<String> intermediateKinds,
            DetailLevel detailLevel,
            QueryFilters queryFilters,
            boolean includeFuzzyMatches,
            boolean graphExpand,
            boolean includeLexical,
            Confidence minConfidence,
            Set<MatchPhase> phaseFilter,
            boolean implExpand,
            boolean recallFloor,
            boolean roleDemote,
            boolean collapseMembers,
            boolean subjectSeed,
            boolean memberSeed,
            String appendixPlacement,
            String tieBreak,
            boolean includeMentions,
            boolean includeMay,
            String appendixWindow,
            boolean semanticGroupExpand,
            String queryMode,
            boolean subjectAnchor
    ) {
        this(minScore, maxResults, maxResponseSize, maxHops, maxDepth, bm25MaxCandidates,
                includeLowConfidence, allowedLinkTypes, intermediateKinds, detailLevel, queryFilters,
                includeFuzzyMatches, graphExpand, includeLexical, minConfidence, phaseFilter, implExpand,
                recallFloor, roleDemote, collapseMembers, subjectSeed, memberSeed, appendixPlacement,
                tieBreak, includeMentions, includeMay, appendixWindow, semanticGroupExpand, queryMode,
                subjectAnchor, GroupBy.NONE);
    }

    /**
     * Feature 402: back-compatible constructor at the prior canonical signature (ending in
     * {@code queryMode}) — {@code subjectAnchor} defaults to {@code false}, the record default at every
     * layer, so every existing positional call site (250 at HEAD, 35 in production) compiles and behaves
     * unchanged. Every wither passes the component through explicitly (asserted by
     * RetrievalControlsBuilderPreservationTest's non-default sample); this constructor exists for the
     * call sites that construct the record positionally, not for the withers.
     */
    public RetrievalControls(
            double minScore,
            int maxResults,
            int maxResponseSize,
            int maxHops,
            int maxDepth,
            int bm25MaxCandidates,
            boolean includeLowConfidence,
            Set<String> allowedLinkTypes,
            Set<String> intermediateKinds,
            DetailLevel detailLevel,
            QueryFilters queryFilters,
            boolean includeFuzzyMatches,
            boolean graphExpand,
            boolean includeLexical,
            Confidence minConfidence,
            Set<MatchPhase> phaseFilter,
            boolean implExpand,
            boolean recallFloor,
            boolean roleDemote,
            boolean collapseMembers,
            boolean subjectSeed,
            boolean memberSeed,
            String appendixPlacement,
            String tieBreak,
            boolean includeMentions,
            boolean includeMay,
            String appendixWindow,
            boolean semanticGroupExpand,
            String queryMode
    ) {
        this(minScore, maxResults, maxResponseSize, maxHops, maxDepth, bm25MaxCandidates,
                includeLowConfidence, allowedLinkTypes, intermediateKinds, detailLevel, queryFilters,
                includeFuzzyMatches, graphExpand, includeLexical, minConfidence, phaseFilter, implExpand,
                recallFloor, roleDemote, collapseMembers, subjectSeed, memberSeed, appendixPlacement,
                tieBreak, includeMentions, includeMay, appendixWindow, semanticGroupExpand, queryMode, false);
    }

    /**
     * Feature 384: back-compatible constructor at the prior canonical signature (ending in
     * {@code semanticGroupExpand}) — {@code queryMode} defaults to the literal {@code null}, which
     * {@link QueryGuardBounds#resolveMode} reads as {@code auto}. There are 236 construction sites
     * for this record (64 production, 172 test) and feature 330 froze its arity after finding that
     * 291 of 293 sites would break; this overload is how a component is added without touching one
     * of them.
     */
    public RetrievalControls(
            double minScore,
            int maxResults,
            int maxResponseSize,
            int maxHops,
            int maxDepth,
            int bm25MaxCandidates,
            boolean includeLowConfidence,
            Set<String> allowedLinkTypes,
            Set<String> intermediateKinds,
            DetailLevel detailLevel,
            QueryFilters queryFilters,
            boolean includeFuzzyMatches,
            boolean graphExpand,
            boolean includeLexical,
            Confidence minConfidence,
            Set<MatchPhase> phaseFilter,
            boolean implExpand,
            boolean recallFloor,
            boolean roleDemote,
            boolean collapseMembers,
            boolean subjectSeed,
            boolean memberSeed,
            String appendixPlacement,
            String tieBreak,
            boolean includeMentions,
            boolean includeMay,
            String appendixWindow,
            boolean semanticGroupExpand
    ) {
        this(minScore, maxResults, maxResponseSize, maxHops, maxDepth, bm25MaxCandidates,
                includeLowConfidence, allowedLinkTypes, intermediateKinds, detailLevel, queryFilters,
                includeFuzzyMatches, graphExpand, includeLexical, minConfidence, phaseFilter, implExpand,
                recallFloor, roleDemote, collapseMembers, subjectSeed, memberSeed, appendixPlacement,
                tieBreak, includeMentions, includeMay, appendixWindow, semanticGroupExpand, null);
    }


    /**
     * Feature 343: back-compatible 24-arg constructor (the prior canonical signature ending in
     * {@code tieBreak}) — {@code includeMentions} and {@code includeMay} both default to {@code false}
     * (widens off ⇒ the two calls-facet filters apply on the flagship walks) so every existing positional
     * call site compiles and behaves unchanged.
     */
    public RetrievalControls(
            double minScore,
            int maxResults,
            int maxResponseSize,
            int maxHops,
            int maxDepth,
            int bm25MaxCandidates,
            boolean includeLowConfidence,
            Set<String> allowedLinkTypes,
            Set<String> intermediateKinds,
            DetailLevel detailLevel,
            QueryFilters queryFilters,
            boolean includeFuzzyMatches,
            boolean graphExpand,
            boolean includeLexical,
            Confidence minConfidence,
            Set<MatchPhase> phaseFilter,
            boolean implExpand,
            boolean recallFloor,
            boolean roleDemote,
            boolean collapseMembers,
            boolean subjectSeed,
            boolean memberSeed,
            String appendixPlacement,
            String tieBreak
    ) {
        this(minScore, maxResults, maxResponseSize, maxHops, maxDepth, bm25MaxCandidates,
                includeLowConfidence, allowedLinkTypes, intermediateKinds, detailLevel, queryFilters,
                includeFuzzyMatches, graphExpand, includeLexical, minConfidence, phaseFilter,
                implExpand, recallFloor, roleDemote, collapseMembers, subjectSeed, memberSeed,
                appendixPlacement, tieBreak, false, false);
    }

    /**
     * Feature 311: back-compatible 23-arg constructor (the prior canonical signature ending in
     * {@code appendixPlacement}) — {@code tieBreak} defaults to {@code null} (unset ⇒ the default
     * rule when an appendix is produced) so every existing positional call site compiles and behaves
     * unchanged.
     */
    public RetrievalControls(
            double minScore,
            int maxResults,
            int maxResponseSize,
            int maxHops,
            int maxDepth,
            int bm25MaxCandidates,
            boolean includeLowConfidence,
            Set<String> allowedLinkTypes,
            Set<String> intermediateKinds,
            DetailLevel detailLevel,
            QueryFilters queryFilters,
            boolean includeFuzzyMatches,
            boolean graphExpand,
            boolean includeLexical,
            Confidence minConfidence,
            Set<MatchPhase> phaseFilter,
            boolean implExpand,
            boolean recallFloor,
            boolean roleDemote,
            boolean collapseMembers,
            boolean subjectSeed,
            boolean memberSeed,
            String appendixPlacement
    ) {
        this(minScore, maxResults, maxResponseSize, maxHops, maxDepth, bm25MaxCandidates,
                includeLowConfidence, allowedLinkTypes, intermediateKinds, detailLevel, queryFilters,
                includeFuzzyMatches, graphExpand, includeLexical, minConfidence, phaseFilter,
                implExpand, recallFloor, roleDemote, collapseMembers, subjectSeed, memberSeed,
                appendixPlacement, null);
    }

    /**
     * Feature 310: back-compatible 22-arg constructor (the prior canonical signature ending in
     * {@code memberSeed}) — {@code appendixPlacement} and {@code tieBreak} both default to
     * {@code null} so every existing positional call site compiles and behaves unchanged.
     */
    public RetrievalControls(
            double minScore,
            int maxResults,
            int maxResponseSize,
            int maxHops,
            int maxDepth,
            int bm25MaxCandidates,
            boolean includeLowConfidence,
            Set<String> allowedLinkTypes,
            Set<String> intermediateKinds,
            DetailLevel detailLevel,
            QueryFilters queryFilters,
            boolean includeFuzzyMatches,
            boolean graphExpand,
            boolean includeLexical,
            Confidence minConfidence,
            Set<MatchPhase> phaseFilter,
            boolean implExpand,
            boolean recallFloor,
            boolean roleDemote,
            boolean collapseMembers,
            boolean subjectSeed,
            boolean memberSeed
    ) {
        this(minScore, maxResults, maxResponseSize, maxHops, maxDepth, bm25MaxCandidates,
                includeLowConfidence, allowedLinkTypes, intermediateKinds, detailLevel, queryFilters,
                includeFuzzyMatches, graphExpand, includeLexical, minConfidence, phaseFilter,
                implExpand, recallFloor, roleDemote, collapseMembers, subjectSeed, memberSeed, null,
                null);
    }

    /**
     * Feature 293: back-compatible 16-arg constructor (the prior canonical signature ending in
     * {@code phaseFilter}) — {@code implExpand} defaults to {@code false} so existing positional call
     * sites compile and behave unchanged (byte-identical, FR-017).
     */
    public RetrievalControls(
            double minScore,
            int maxResults,
            int maxResponseSize,
            int maxHops,
            int maxDepth,
            int bm25MaxCandidates,
            boolean includeLowConfidence,
            Set<String> allowedLinkTypes,
            Set<String> intermediateKinds,
            DetailLevel detailLevel,
            QueryFilters queryFilters,
            boolean includeFuzzyMatches,
            boolean graphExpand,
            boolean includeLexical,
            Confidence minConfidence,
            Set<MatchPhase> phaseFilter
    ) {
        this(minScore, maxResults, maxResponseSize, maxHops, maxDepth, bm25MaxCandidates,
                includeLowConfidence, allowedLinkTypes, intermediateKinds, detailLevel, queryFilters,
                includeFuzzyMatches, graphExpand, includeLexical, minConfidence, phaseFilter, false, false, true,
                false, false, false);
    }

    /**
     * Feature 295: back-compatible 17-arg constructor (the prior canonical signature ending in
     * {@code implExpand}) — {@code recallFloor} defaults to {@code false} and {@code roleDemote} to
     * {@code true} (feature 296 default-ON) so existing positional call sites compile; the 17-arg form
     * did not exist before 295 so recallFloor=false is the safe back-compat default.
     */
    public RetrievalControls(
            double minScore,
            int maxResults,
            int maxResponseSize,
            int maxHops,
            int maxDepth,
            int bm25MaxCandidates,
            boolean includeLowConfidence,
            Set<String> allowedLinkTypes,
            Set<String> intermediateKinds,
            DetailLevel detailLevel,
            QueryFilters queryFilters,
            boolean includeFuzzyMatches,
            boolean graphExpand,
            boolean includeLexical,
            Confidence minConfidence,
            Set<MatchPhase> phaseFilter,
            boolean implExpand
    ) {
        this(minScore, maxResults, maxResponseSize, maxHops, maxDepth, bm25MaxCandidates,
                includeLowConfidence, allowedLinkTypes, intermediateKinds, detailLevel, queryFilters,
                includeFuzzyMatches, graphExpand, includeLexical, minConfidence, phaseFilter, implExpand,
                false, true, false, false);
    }

    /**
     * Feature 296: back-compatible 18-arg constructor (the prior canonical signature ending in
     * {@code recallFloor}) — {@code roleDemote} defaults to {@code true} (default-ON demoter).
     */
    public RetrievalControls(
            double minScore,
            int maxResults,
            int maxResponseSize,
            int maxHops,
            int maxDepth,
            int bm25MaxCandidates,
            boolean includeLowConfidence,
            Set<String> allowedLinkTypes,
            Set<String> intermediateKinds,
            DetailLevel detailLevel,
            QueryFilters queryFilters,
            boolean includeFuzzyMatches,
            boolean graphExpand,
            boolean includeLexical,
            Confidence minConfidence,
            Set<MatchPhase> phaseFilter,
            boolean implExpand,
            boolean recallFloor
    ) {
        this(minScore, maxResults, maxResponseSize, maxHops, maxDepth, bm25MaxCandidates,
                includeLowConfidence, allowedLinkTypes, intermediateKinds, detailLevel, queryFilters,
                includeFuzzyMatches, graphExpand, includeLexical, minConfidence, phaseFilter, implExpand,
                recallFloor, true, false, false);
    }

    /**
     * Feature 297: back-compatible 19-arg constructor (the prior canonical signature ending in
     * {@code roleDemote}) — {@code collapseMembers} defaults to {@code false}.
     */
    public RetrievalControls(
            double minScore,
            int maxResults,
            int maxResponseSize,
            int maxHops,
            int maxDepth,
            int bm25MaxCandidates,
            boolean includeLowConfidence,
            Set<String> allowedLinkTypes,
            Set<String> intermediateKinds,
            DetailLevel detailLevel,
            QueryFilters queryFilters,
            boolean includeFuzzyMatches,
            boolean graphExpand,
            boolean includeLexical,
            Confidence minConfidence,
            Set<MatchPhase> phaseFilter,
            boolean implExpand,
            boolean recallFloor,
            boolean roleDemote
    ) {
        this(minScore, maxResults, maxResponseSize, maxHops, maxDepth, bm25MaxCandidates,
                includeLowConfidence, allowedLinkTypes, intermediateKinds, detailLevel, queryFilters,
                includeFuzzyMatches, graphExpand, includeLexical, minConfidence, phaseFilter, implExpand,
                recallFloor, roleDemote, false, false, false);
    }

    /**
     * Feature 299: back-compatible 20-arg constructor (the prior canonical signature ending in
     * {@code collapseMembers}) — {@code subjectSeed} defaults to {@code false} so existing positional
     * call sites compile and behave unchanged (subject seeding OFF by default ⇒ byte-identical).
     */
    public RetrievalControls(
            double minScore,
            int maxResults,
            int maxResponseSize,
            int maxHops,
            int maxDepth,
            int bm25MaxCandidates,
            boolean includeLowConfidence,
            Set<String> allowedLinkTypes,
            Set<String> intermediateKinds,
            DetailLevel detailLevel,
            QueryFilters queryFilters,
            boolean includeFuzzyMatches,
            boolean graphExpand,
            boolean includeLexical,
            Confidence minConfidence,
            Set<MatchPhase> phaseFilter,
            boolean implExpand,
            boolean recallFloor,
            boolean roleDemote,
            boolean collapseMembers
    ) {
        this(minScore, maxResults, maxResponseSize, maxHops, maxDepth, bm25MaxCandidates,
                includeLowConfidence, allowedLinkTypes, intermediateKinds, detailLevel, queryFilters,
                includeFuzzyMatches, graphExpand, includeLexical, minConfidence, phaseFilter, implExpand,
                recallFloor, roleDemote, collapseMembers, false, false);
    }

    /**
     * Feature 309: back-compatible 21-arg constructor (the prior canonical signature ending in
     * {@code subjectSeed}) — {@code memberSeed} defaults to {@code false} so existing positional call
     * sites compile and behave unchanged (member seeding OFF by default ⇒ byte-identical).
     */
    public RetrievalControls(
            double minScore,
            int maxResults,
            int maxResponseSize,
            int maxHops,
            int maxDepth,
            int bm25MaxCandidates,
            boolean includeLowConfidence,
            Set<String> allowedLinkTypes,
            Set<String> intermediateKinds,
            DetailLevel detailLevel,
            QueryFilters queryFilters,
            boolean includeFuzzyMatches,
            boolean graphExpand,
            boolean includeLexical,
            Confidence minConfidence,
            Set<MatchPhase> phaseFilter,
            boolean implExpand,
            boolean recallFloor,
            boolean roleDemote,
            boolean collapseMembers,
            boolean subjectSeed
    ) {
        this(minScore, maxResults, maxResponseSize, maxHops, maxDepth, bm25MaxCandidates,
                includeLowConfidence, allowedLinkTypes, intermediateKinds, detailLevel, queryFilters,
                includeFuzzyMatches, graphExpand, includeLexical, minConfidence, phaseFilter, implExpand,
                recallFloor, roleDemote, collapseMembers, subjectSeed, false);
    }

    /**
     * Feature 289: back-compatible 14-arg constructor (the prior canonical signature ending in
     * {@code includeLexical}) — {@code minConfidence} defaults to {@code null} (no floor) and
     * {@code phaseFilter} defaults to {@code Set.of()} (exclude none) so existing positional call
     * sites compile and behave unchanged (byte-identical, FR-017).
     */
    public RetrievalControls(
            double minScore,
            int maxResults,
            int maxResponseSize,
            int maxHops,
            int maxDepth,
            int bm25MaxCandidates,
            boolean includeLowConfidence,
            Set<String> allowedLinkTypes,
            Set<String> intermediateKinds,
            DetailLevel detailLevel,
            QueryFilters queryFilters,
            boolean includeFuzzyMatches,
            boolean graphExpand,
            boolean includeLexical
    ) {
        this(minScore, maxResults, maxResponseSize, maxHops, maxDepth, bm25MaxCandidates,
                includeLowConfidence, allowedLinkTypes, intermediateKinds, detailLevel, queryFilters,
                includeFuzzyMatches, graphExpand, includeLexical, null, Set.of());
    }

    /**
     * Feature 287: back-compatible 13-arg constructor (the prior canonical signature ending in
     * {@code graphExpand}) — {@code includeLexical} defaults to {@code false} so existing positional
     * call sites compile and behave unchanged (the lexical tier OFF by default ⇒ byte-identical).
     */
    public RetrievalControls(
            double minScore,
            int maxResults,
            int maxResponseSize,
            int maxHops,
            int maxDepth,
            int bm25MaxCandidates,
            boolean includeLowConfidence,
            Set<String> allowedLinkTypes,
            Set<String> intermediateKinds,
            DetailLevel detailLevel,
            QueryFilters queryFilters,
            boolean includeFuzzyMatches,
            boolean graphExpand
    ) {
        this(minScore, maxResults, maxResponseSize, maxHops, maxDepth, bm25MaxCandidates,
                includeLowConfidence, allowedLinkTypes, intermediateKinds, detailLevel, queryFilters,
                includeFuzzyMatches, graphExpand, false);
    }

    /**
     * Feature 280: back-compatible 12-arg constructor (the prior canonical signature with
     * {@code includeFuzzyMatches}) — {@code graphExpand} defaults to {@code false} so existing positional
     * call sites compile and behave unchanged (graph expansion OFF by default ⇒ byte-identical).
     */
    public RetrievalControls(
            double minScore,
            int maxResults,
            int maxResponseSize,
            int maxHops,
            int maxDepth,
            int bm25MaxCandidates,
            boolean includeLowConfidence,
            Set<String> allowedLinkTypes,
            Set<String> intermediateKinds,
            DetailLevel detailLevel,
            QueryFilters queryFilters,
            boolean includeFuzzyMatches
    ) {
        this(minScore, maxResults, maxResponseSize, maxHops, maxDepth, bm25MaxCandidates,
                includeLowConfidence, allowedLinkTypes, intermediateKinds, detailLevel, queryFilters,
                includeFuzzyMatches, false, false);
    }

    /**
     * Feature 133: back-compatible 11-arg constructor (the prior canonical signature) —
     * {@code includeFuzzyMatches} defaults to {@code false} so existing positional call sites compile
     * and behave unchanged (suppression on by default).
     */
    public RetrievalControls(
            double minScore,
            int maxResults,
            int maxResponseSize,
            int maxHops,
            int maxDepth,
            int bm25MaxCandidates,
            boolean includeLowConfidence,
            Set<String> allowedLinkTypes,
            Set<String> intermediateKinds,
            DetailLevel detailLevel,
            QueryFilters queryFilters
    ) {
        this(minScore, maxResults, maxResponseSize, maxHops, maxDepth, bm25MaxCandidates,
                includeLowConfidence, allowedLinkTypes, intermediateKinds, detailLevel, queryFilters, false, false);
    }

    /**
     * Feature 083: back-compatible 9-arg constructor — detailLevel defaults to {@link DetailLevel#STANDARD}
     * so the existing positional call sites compile and behave unchanged.
     */
    public RetrievalControls(
            double minScore,
            int maxResults,
            int maxResponseSize,
            int maxHops,
            int maxDepth,
            int bm25MaxCandidates,
            boolean includeLowConfidence,
            Set<String> allowedLinkTypes,
            Set<String> intermediateKinds
    ) {
        this(minScore, maxResults, maxResponseSize, maxHops, maxDepth, bm25MaxCandidates,
                includeLowConfidence, allowedLinkTypes, intermediateKinds, DetailLevel.STANDARD, QueryFilters.empty());
    }

    /**
     * Feature 083: 10-arg constructor (detailLevel, no query filters) — kept so existing 083 call
     * sites compile; query filters default to the no-op set (091a).
     */
    public RetrievalControls(
            double minScore,
            int maxResults,
            int maxResponseSize,
            int maxHops,
            int maxDepth,
            int bm25MaxCandidates,
            boolean includeLowConfidence,
            Set<String> allowedLinkTypes,
            Set<String> intermediateKinds,
            DetailLevel detailLevel
    ) {
        this(minScore, maxResults, maxResponseSize, maxHops, maxDepth, bm25MaxCandidates,
                includeLowConfidence, allowedLinkTypes, intermediateKinds, detailLevel, QueryFilters.empty());
    }

    /** Feature 179: a copy of these controls with the given detail level. */
    public RetrievalControls withDetailLevel(DetailLevel detailLevel) {
        return new RetrievalControls(minScore, maxResults, maxResponseSize, maxHops, maxDepth,
                bm25MaxCandidates, includeLowConfidence, allowedLinkTypes, intermediateKinds, detailLevel,
                queryFilters, includeFuzzyMatches, graphExpand, includeLexical, minConfidence, phaseFilter,
                implExpand, recallFloor, roleDemote, collapseMembers, subjectSeed, memberSeed,
                appendixPlacement, tieBreak, includeMentions, includeMay, appendixWindow, semanticGroupExpand, queryMode, subjectAnchor, groupBy, includeImportOnly, docSink, bm25Tail);
    }

    /**
     * Feature 335: a copy of these controls carrying the given result-count budget.
     *
     * <p>Added because a caller that computes a row budget deliberately had no way to express it without a
     * 24-argument positional constructor call, and the one place that needed to
     * ({@code RelatedContextAssembler}'s seed search) silently served {@link #defaults()}'s 20 instead. The
     * compact constructor's {@code maxResults > 0} invariant is enforced here once rather than at each call
     * site.
     */
    public RetrievalControls withMaxResults(int maxResults) {
        return new RetrievalControls(minScore, maxResults, maxResponseSize, maxHops, maxDepth,
                bm25MaxCandidates, includeLowConfidence, allowedLinkTypes, intermediateKinds, detailLevel,
                queryFilters, includeFuzzyMatches, graphExpand, includeLexical, minConfidence, phaseFilter,
                implExpand, recallFloor, roleDemote, collapseMembers, subjectSeed, memberSeed,
                appendixPlacement, tieBreak, includeMentions, includeMay, appendixWindow, semanticGroupExpand, queryMode, subjectAnchor, groupBy, includeImportOnly, docSink, bm25Tail);
    }

    /** Feature 091a: a copy of these controls carrying the given structured query filters. */
    public RetrievalControls withQueryFilters(QueryFilters filters) {
        return new RetrievalControls(minScore, maxResults, maxResponseSize, maxHops, maxDepth,
                bm25MaxCandidates, includeLowConfidence, allowedLinkTypes, intermediateKinds, detailLevel,
                filters == null ? QueryFilters.empty() : filters, includeFuzzyMatches, graphExpand, includeLexical,
                minConfidence, phaseFilter, implExpand, recallFloor, roleDemote, collapseMembers, subjectSeed, memberSeed,
                appendixPlacement, tieBreak, includeMentions, includeMay, appendixWindow, semanticGroupExpand, queryMode, subjectAnchor, groupBy, includeImportOnly, docSink, bm25Tail);
    }

    /** Feature 133: a copy of these controls with the BM25/fuzzy opt-in toggled. */
    public RetrievalControls withIncludeFuzzyMatches(boolean includeFuzzyMatches) {
        return new RetrievalControls(minScore, maxResults, maxResponseSize, maxHops, maxDepth,
                bm25MaxCandidates, includeLowConfidence, allowedLinkTypes, intermediateKinds, detailLevel,
                queryFilters, includeFuzzyMatches, graphExpand, includeLexical, minConfidence, phaseFilter,
                implExpand, recallFloor, roleDemote, collapseMembers, subjectSeed, memberSeed,
                appendixPlacement, tieBreak, includeMentions, includeMay, appendixWindow, semanticGroupExpand, queryMode, subjectAnchor, groupBy, includeImportOnly, docSink, bm25Tail);
    }

    /** Feature 280: a copy of these controls with the graph-aware retrieval appendix opt-in toggled. */
    public RetrievalControls withGraphExpand(boolean graphExpand) {
        return new RetrievalControls(minScore, maxResults, maxResponseSize, maxHops, maxDepth,
                bm25MaxCandidates, includeLowConfidence, allowedLinkTypes, intermediateKinds, detailLevel,
                queryFilters, includeFuzzyMatches, graphExpand, includeLexical, minConfidence, phaseFilter,
                implExpand, recallFloor, roleDemote, collapseMembers, subjectSeed, memberSeed,
                appendixPlacement, tieBreak, includeMentions, includeMay, appendixWindow, semanticGroupExpand, queryMode, subjectAnchor, groupBy, includeImportOnly, docSink, bm25Tail);
    }

    /** Feature 287: a copy of these controls with the lexical cross-tier link tier opt-in toggled. */
    public RetrievalControls withIncludeLexical(boolean includeLexical) {
        return new RetrievalControls(minScore, maxResults, maxResponseSize, maxHops, maxDepth,
                bm25MaxCandidates, includeLowConfidence, allowedLinkTypes, intermediateKinds, detailLevel,
                queryFilters, includeFuzzyMatches, graphExpand, includeLexical, minConfidence, phaseFilter,
                implExpand, recallFloor, roleDemote, collapseMembers, subjectSeed, memberSeed,
                appendixPlacement, tieBreak, includeMentions, includeMay, appendixWindow, semanticGroupExpand, queryMode, subjectAnchor, groupBy, includeImportOnly, docSink, bm25Tail);
    }

    /** Feature 289: a copy of these controls with the given confidence-band floor (null ⇒ no floor). */
    public RetrievalControls withMinConfidence(Confidence minConfidence) {
        return new RetrievalControls(minScore, maxResults, maxResponseSize, maxHops, maxDepth,
                bm25MaxCandidates, includeLowConfidence, allowedLinkTypes, intermediateKinds, detailLevel,
                queryFilters, includeFuzzyMatches, graphExpand, includeLexical, minConfidence, phaseFilter,
                implExpand, recallFloor, roleDemote, collapseMembers, subjectSeed, memberSeed,
                appendixPlacement, tieBreak, includeMentions, includeMay, appendixWindow, semanticGroupExpand, queryMode, subjectAnchor, groupBy, includeImportOnly, docSink, bm25Tail);
    }

    /** Feature 289: a copy of these controls with the given MatchPhase exclude set (null/empty ⇒ exclude none). */
    public RetrievalControls withPhaseFilter(Set<MatchPhase> phaseFilter) {
        return new RetrievalControls(minScore, maxResults, maxResponseSize, maxHops, maxDepth,
                bm25MaxCandidates, includeLowConfidence, allowedLinkTypes, intermediateKinds, detailLevel,
                queryFilters, includeFuzzyMatches, graphExpand, includeLexical, this.minConfidence,
                phaseFilter == null ? Set.of() : phaseFilter, implExpand, recallFloor, roleDemote,
                collapseMembers, subjectSeed, memberSeed, appendixPlacement, tieBreak, includeMentions,
                includeMay, appendixWindow, semanticGroupExpand, queryMode, subjectAnchor, groupBy, includeImportOnly, docSink, bm25Tail);
    }

    /** Feature 293: a copy of these controls with the inheritance-hop appendix opt-in toggled. */
    public RetrievalControls withImplExpand(boolean implExpand) {
        return new RetrievalControls(minScore, maxResults, maxResponseSize, maxHops, maxDepth,
                bm25MaxCandidates, includeLowConfidence, allowedLinkTypes, intermediateKinds, detailLevel,
                queryFilters, includeFuzzyMatches, graphExpand, includeLexical, minConfidence, phaseFilter,
                implExpand, recallFloor, roleDemote, collapseMembers, subjectSeed, memberSeed,
                appendixPlacement, tieBreak, includeMentions, includeMay, appendixWindow, semanticGroupExpand, queryMode, subjectAnchor, groupBy, includeImportOnly, docSink, bm25Tail);
    }

    /** Feature 295: a copy of these controls with the BM25 recall floor opt-in toggled. */
    public RetrievalControls withRecallFloor(boolean recallFloor) {
        return new RetrievalControls(minScore, maxResults, maxResponseSize, maxHops, maxDepth,
                bm25MaxCandidates, includeLowConfidence, allowedLinkTypes, intermediateKinds, detailLevel,
                queryFilters, includeFuzzyMatches, graphExpand, includeLexical, minConfidence, phaseFilter,
                implExpand, recallFloor, roleDemote, collapseMembers, subjectSeed, memberSeed,
                appendixPlacement, tieBreak, includeMentions, includeMay, appendixWindow, semanticGroupExpand, queryMode, subjectAnchor, groupBy, includeImportOnly, docSink, bm25Tail);
    }

    /** Feature 296: a copy of these controls with the message-bundle role demoter toggled. */
    public RetrievalControls withRoleDemote(boolean roleDemote) {
        return new RetrievalControls(minScore, maxResults, maxResponseSize, maxHops, maxDepth,
                bm25MaxCandidates, includeLowConfidence, allowedLinkTypes, intermediateKinds, detailLevel,
                queryFilters, includeFuzzyMatches, graphExpand, includeLexical, minConfidence, phaseFilter,
                implExpand, recallFloor, roleDemote, collapseMembers, subjectSeed, memberSeed,
                appendixPlacement, tieBreak, includeMentions, includeMay, appendixWindow, semanticGroupExpand, queryMode, subjectAnchor, groupBy, includeImportOnly, docSink, bm25Tail);
    }

    /** Feature 297: a copy of these controls with the type-rollup member collapse opt-in toggled. */
    public RetrievalControls withCollapseMembers(boolean collapseMembers) {
        return new RetrievalControls(minScore, maxResults, maxResponseSize, maxHops, maxDepth,
                bm25MaxCandidates, includeLowConfidence, allowedLinkTypes, intermediateKinds, detailLevel,
                queryFilters, includeFuzzyMatches, graphExpand, includeLexical, minConfidence, phaseFilter,
                implExpand, recallFloor, roleDemote, collapseMembers, subjectSeed, memberSeed,
                appendixPlacement, tieBreak, includeMentions, includeMay, appendixWindow, semanticGroupExpand, queryMode, subjectAnchor, groupBy, includeImportOnly, docSink, bm25Tail);
    }

    /** Feature 299: a copy of these controls with the subject-seeded graph expansion opt-in toggled. */
    public RetrievalControls withSubjectSeed(boolean subjectSeed) {
        return new RetrievalControls(minScore, maxResults, maxResponseSize, maxHops, maxDepth,
                bm25MaxCandidates, includeLowConfidence, allowedLinkTypes, intermediateKinds, detailLevel,
                queryFilters, includeFuzzyMatches, graphExpand, includeLexical, minConfidence, phaseFilter,
                implExpand, recallFloor, roleDemote, collapseMembers, subjectSeed, memberSeed,
                appendixPlacement, tieBreak, includeMentions, includeMay, appendixWindow, semanticGroupExpand, queryMode, subjectAnchor, groupBy, includeImportOnly, docSink, bm25Tail);
    }

    /**
     * Feature 309: a copy of these controls with member-aware subject seeding toggled. Off by default;
     * a no-op unless {@code subjectSeed} and graph/inheritance expansion are also on (FR-006).
     */
    public RetrievalControls withMemberSeed(boolean memberSeed) {
        return new RetrievalControls(minScore, maxResults, maxResponseSize, maxHops, maxDepth,
                bm25MaxCandidates, includeLowConfidence, allowedLinkTypes, intermediateKinds, detailLevel,
                queryFilters, includeFuzzyMatches, graphExpand, includeLexical, minConfidence, phaseFilter,
                implExpand, recallFloor, roleDemote, collapseMembers, subjectSeed, memberSeed,
                appendixPlacement, tieBreak, includeMentions, includeMay, appendixWindow, semanticGroupExpand, queryMode, subjectAnchor, groupBy, includeImportOnly, docSink, bm25Tail);
    }

    /**
     * Feature 310: select the GRAPH appendix placement strategy by name. No validation — an unknown
     * name resolves to the default at request time rather than failing here (FR-018), so a
     * misspelled placement degrades the ordering instead of failing an otherwise valid retrieval.
     */
    public RetrievalControls withAppendixPlacement(String appendixPlacement) {
        return new RetrievalControls(minScore, maxResults, maxResponseSize, maxHops, maxDepth,
                bm25MaxCandidates, includeLowConfidence, allowedLinkTypes, intermediateKinds, detailLevel,
                queryFilters, includeFuzzyMatches, graphExpand, includeLexical, minConfidence, phaseFilter,
                implExpand, recallFloor, roleDemote, collapseMembers, subjectSeed, memberSeed,
                appendixPlacement, tieBreak, includeMentions, includeMay, appendixWindow, semanticGroupExpand, queryMode, subjectAnchor, groupBy, includeImportOnly, docSink, bm25Tail);
    }

    /**
     * Feature 311 (FR-018): select the tie-break rule governing both bounded selections in graph
     * expansion. {@code null} (the default) means unset, which resolves to
     * {@code TieBreakRules.DEFAULT_NAME}; an unrecognised name also resolves to the default rather
     * than failing the request (FR-011), and the response reports the rule that actually ran.
     */
    public RetrievalControls withTieBreak(String tieBreak) {
        return new RetrievalControls(minScore, maxResults, maxResponseSize, maxHops, maxDepth,
                bm25MaxCandidates, includeLowConfidence, allowedLinkTypes, intermediateKinds, detailLevel,
                queryFilters, includeFuzzyMatches, graphExpand, includeLexical, minConfidence, phaseFilter,
                implExpand, recallFloor, roleDemote, collapseMembers, subjectSeed, memberSeed,
                appendixPlacement, tieBreak, includeMentions, includeMay, appendixWindow, semanticGroupExpand, queryMode, subjectAnchor, groupBy, includeImportOnly, docSink, bm25Tail);
    }

    /**
     * Feature 343 (FR-005): a copy of these controls with the method-reference widen toggled. {@code true}
     * adds {@code invocationForm = method-ref} {@code calls} hops back to the two flagship walks. It does
     * NOT add {@code may} hops — that is {@link #withIncludeMay(boolean)}, and the separation is the point
     * (FR-007: a single strict/lenient switch is a defect).
     */
    public RetrievalControls withIncludeMentions(boolean includeMentions) {
        return new RetrievalControls(minScore, maxResults, maxResponseSize, maxHops, maxDepth,
                bm25MaxCandidates, includeLowConfidence, allowedLinkTypes, intermediateKinds, detailLevel,
                queryFilters, includeFuzzyMatches, graphExpand, includeLexical, minConfidence, phaseFilter,
                implExpand, recallFloor, roleDemote, collapseMembers, subjectSeed, memberSeed,
                appendixPlacement, tieBreak, includeMentions, includeMay, appendixWindow, semanticGroupExpand, queryMode, subjectAnchor, groupBy, includeImportOnly, docSink, bm25Tail);
    }

    /**
     * Feature 343 (FR-006): a copy of these controls with the declaring-class-fallback widen toggled.
     * {@code true} adds {@code targetResolution = may} {@code calls} hops back to the two flagship walks.
     * It does NOT add method-reference hops, and it does NOT control {@code overrides} expansion or
     * {@code PolymorphicCallerUnion} membership (FR-012).
     */
    public RetrievalControls withIncludeMay(boolean includeMay) {
        return new RetrievalControls(minScore, maxResults, maxResponseSize, maxHops, maxDepth,
                bm25MaxCandidates, includeLowConfidence, allowedLinkTypes, intermediateKinds, detailLevel,
                queryFilters, includeFuzzyMatches, graphExpand, includeLexical, minConfidence, phaseFilter,
                implExpand, recallFloor, roleDemote, collapseMembers, subjectSeed, memberSeed,
                appendixPlacement, tieBreak, includeMentions, includeMay, appendixWindow, semanticGroupExpand, queryMode, subjectAnchor, groupBy, includeImportOnly, docSink, bm25Tail);
    }

    /**
     * Feature 364: back-compatible 26-arg constructor (the prior canonical signature ending in
     * {@code includeMay}) — {@code appendixWindow} defaults to {@code null} (unset ⇒ the
     * shipped default, which feature 365 moved to {@code additive}) so every existing positional call
     * site compiles and behaves unchanged.
     */
    public RetrievalControls(
            double minScore,
            int maxResults,
            int maxResponseSize,
            int maxHops,
            int maxDepth,
            int bm25MaxCandidates,
            boolean includeLowConfidence,
            Set<String> allowedLinkTypes,
            Set<String> intermediateKinds,
            DetailLevel detailLevel,
            QueryFilters queryFilters,
            boolean includeFuzzyMatches,
            boolean graphExpand,
            boolean includeLexical,
            Confidence minConfidence,
            Set<MatchPhase> phaseFilter,
            boolean implExpand,
            boolean recallFloor,
            boolean roleDemote,
            boolean collapseMembers,
            boolean subjectSeed,
            boolean memberSeed,
            String appendixPlacement,
            String tieBreak,
            boolean includeMentions,
            boolean includeMay
    ) {
        this(minScore, maxResults, maxResponseSize, maxHops, maxDepth, bm25MaxCandidates,
                includeLowConfidence, allowedLinkTypes, intermediateKinds, detailLevel, queryFilters,
                includeFuzzyMatches, graphExpand, includeLexical, minConfidence, phaseFilter,
                implExpand, recallFloor, roleDemote, collapseMembers, subjectSeed, memberSeed,
                appendixPlacement, tieBreak, includeMentions, includeMay, null, false);
    }

    /**
     * Feature 371 — back-compat constructor at the PRIOR canonical arity (the signature ending in
     * {@code appendixWindow}). {@code semanticGroupExpand} defaults to {@code false}, so every
     * pre-371 positional call site compiles and keeps the frozen followed-sets, and the served
     * default cannot widen by accident.
     *
     * <p>Feature 330 froze this record's arity after 291 of 293 call sites made a signature change
     * breaking; this is the established way to add a component without reopening that.
     */
    public RetrievalControls(
            double minScore,
            int maxResults,
            int maxResponseSize,
            int maxHops,
            int maxDepth,
            int bm25MaxCandidates,
            boolean includeLowConfidence,
            Set<String> allowedLinkTypes,
            Set<String> intermediateKinds,
            DetailLevel detailLevel,
            QueryFilters queryFilters,
            boolean includeFuzzyMatches,
            boolean graphExpand,
            boolean includeLexical,
            Confidence minConfidence,
            Set<MatchPhase> phaseFilter,
            boolean implExpand,
            boolean recallFloor,
            boolean roleDemote,
            boolean collapseMembers,
            boolean subjectSeed,
            boolean memberSeed,
            String appendixPlacement,
            String tieBreak,
            boolean includeMentions,
            boolean includeMay,
            String appendixWindow
    ) {
        this(minScore, maxResults, maxResponseSize, maxHops, maxDepth, bm25MaxCandidates,
                includeLowConfidence, allowedLinkTypes, intermediateKinds, detailLevel, queryFilters,
                includeFuzzyMatches, graphExpand, includeLexical, minConfidence, phaseFilter,
                implExpand, recallFloor, roleDemote, collapseMembers, subjectSeed, memberSeed,
                appendixPlacement, tieBreak, includeMentions, includeMay, appendixWindow, false);
    }

    /**
     * Feature 364 (ROADMAP #90): a copy of these controls with the appendix-window posture set.
     *
     * <p>{@code "additive"} makes the GRAPH appendix additive to {@code maxResults} instead of carved
     * out of it, so turning expansion on cannot evict a row the expansion-off posture would have
     * served. {@code "reserved"} (or {@code null}) is the shipped behaviour. An unknown name resolves
     * to {@code reserved} and the response reports which window actually ran — a typo degrades the
     * page, it does not fail a valid retrieval.
     *
     * <p>Orthogonal to {@link #withAppendixPlacement(String)}: that one chooses the merged ORDER,
     * this one chooses where the order is CUT.
     */
    public RetrievalControls withAppendixWindow(String appendixWindow) {
        return new RetrievalControls(minScore, maxResults, maxResponseSize, maxHops, maxDepth,
                bm25MaxCandidates, includeLowConfidence, allowedLinkTypes, intermediateKinds, detailLevel,
                queryFilters, includeFuzzyMatches, graphExpand, includeLexical, minConfidence, phaseFilter,
                implExpand, recallFloor, roleDemote, collapseMembers, subjectSeed, memberSeed,
                appendixPlacement, tieBreak, includeMentions, includeMay, appendixWindow, semanticGroupExpand, queryMode, subjectAnchor, groupBy, includeImportOnly, docSink, bm25Tail);
    }

    /**
     * Feature 371: a copy of these controls with tier-driven expansion on or off.
     *
     * <p>{@code false} (the shipped default) makes both scope consumers read their frozen pre-371
     * followed-sets, which is what SC-007's byte-identity is measured against.
     */
    public RetrievalControls withSemanticGroupExpand(boolean semanticGroupExpand) {
        return new RetrievalControls(minScore, maxResults, maxResponseSize, maxHops, maxDepth,
                bm25MaxCandidates, includeLowConfidence, allowedLinkTypes, intermediateKinds, detailLevel,
                queryFilters, includeFuzzyMatches, graphExpand, includeLexical, minConfidence, phaseFilter,
                implExpand, recallFloor, roleDemote, collapseMembers, subjectSeed, memberSeed,
                appendixPlacement, tieBreak, includeMentions, includeMay, appendixWindow, semanticGroupExpand, queryMode, subjectAnchor, groupBy, includeImportOnly, docSink, bm25Tail);
    }

    /**
     * Feature 384: a copy with the caller's requested query mode. The value is stored as given —
     * resolution to {@code auto}/{@code verbatim} happens once, in the guard, so the record never
     * holds a second interpretation of the same input.
     */
    public RetrievalControls withQueryMode(String queryMode) {
        return new RetrievalControls(minScore, maxResults, maxResponseSize, maxHops, maxDepth,
                bm25MaxCandidates, includeLowConfidence, allowedLinkTypes, intermediateKinds, detailLevel,
                queryFilters, includeFuzzyMatches, graphExpand, includeLexical, minConfidence, phaseFilter,
                implExpand, recallFloor, roleDemote, collapseMembers, subjectSeed, memberSeed,
                appendixPlacement, tieBreak, includeMentions, includeMay, appendixWindow,
                semanticGroupExpand, queryMode, subjectAnchor, groupBy, includeImportOnly, docSink, bm25Tail);
    }

    /**
     * Feature 402 (FR-001): opt into subject-anchor promotion. The read model passes
     * {@code withSubjectAnchor(false)} into the cursor fingerprint unless the step APPLIED (the served
     * order changed), the same no-effect rule 299/309/310/311/364 follow.
     */
    public RetrievalControls withSubjectAnchor(boolean subjectAnchor) {
        return new RetrievalControls(minScore, maxResults, maxResponseSize, maxHops, maxDepth,
                bm25MaxCandidates, includeLowConfidence, allowedLinkTypes, intermediateKinds, detailLevel,
                queryFilters, includeFuzzyMatches, graphExpand, includeLexical, minConfidence, phaseFilter,
                implExpand, recallFloor, roleDemote, collapseMembers, subjectSeed, memberSeed,
                appendixPlacement, tieBreak, includeMentions, includeMay, appendixWindow,
                semanticGroupExpand, queryMode, subjectAnchor, groupBy, includeImportOnly, docSink, bm25Tail);
    }

    /**
     * Feature 407: a copy with the given output projection; {@code null} resolves to
     * {@link GroupBy#NONE} in the canonical constructor.
     */
    public RetrievalControls withGroupBy(GroupBy groupBy) {
        return new RetrievalControls(minScore, maxResults, maxResponseSize, maxHops, maxDepth,
                bm25MaxCandidates, includeLowConfidence, allowedLinkTypes, intermediateKinds, detailLevel,
                queryFilters, includeFuzzyMatches, graphExpand, includeLexical, minConfidence, phaseFilter,
                implExpand, recallFloor, roleDemote, collapseMembers, subjectSeed, memberSeed,
                appendixPlacement, tieBreak, includeMentions, includeMay, appendixWindow,
                semanticGroupExpand, queryMode, subjectAnchor, groupBy, includeImportOnly, docSink, bm25Tail);
    }

    /**
     * Feature 490 (FR-013b): admit links marked {@code defaultWalk: "exclude"} on {@code impact}'s walk.
     */
    public RetrievalControls withIncludeImportOnly(boolean includeImportOnly) {
        return new RetrievalControls(minScore, maxResults, maxResponseSize, maxHops, maxDepth,
                bm25MaxCandidates, includeLowConfidence, allowedLinkTypes, intermediateKinds, detailLevel,
                queryFilters, includeFuzzyMatches, graphExpand, includeLexical, minConfidence, phaseFilter,
                implExpand, recallFloor, roleDemote, collapseMembers, subjectSeed, memberSeed,
                appendixPlacement, tieBreak, includeMentions, includeMay, appendixWindow,
                semanticGroupExpand, queryMode, subjectAnchor, groupBy, includeImportOnly, docSink, bm25Tail);
    }

    /**
     * Feature 506 (FR-001): opt into the doc sink. The read model passes {@code withDocSink(false)} into the
     * cursor fingerprint unless the sink moved a row (DocSinkPartition.Outcome#cursorControls).
     */
    public RetrievalControls withDocSink(boolean docSink) {
        return new RetrievalControls(minScore, maxResults, maxResponseSize, maxHops, maxDepth,
                bm25MaxCandidates, includeLowConfidence, allowedLinkTypes, intermediateKinds, detailLevel,
                queryFilters, includeFuzzyMatches, graphExpand, includeLexical, minConfidence, phaseFilter,
                implExpand, recallFloor, roleDemote, collapseMembers, subjectSeed, memberSeed,
                appendixPlacement, tieBreak, includeMentions, includeMay, appendixWindow,
                semanticGroupExpand, queryMode, subjectAnchor, groupBy, includeImportOnly, docSink, bm25Tail);
    }

    /**
     * Feature 508 (FR-001): opt into the BM25 tail. The read model passes {@code withBm25Tail(false)} into the
     * cursor fingerprint unless the tail added a row (Bm25TailOutcome#cursorControls).
     */
    public RetrievalControls withBm25Tail(boolean bm25Tail) {
        return new RetrievalControls(minScore, maxResults, maxResponseSize, maxHops, maxDepth,
                bm25MaxCandidates, includeLowConfidence, allowedLinkTypes, intermediateKinds, detailLevel,
                queryFilters, includeFuzzyMatches, graphExpand, includeLexical, minConfidence, phaseFilter,
                implExpand, recallFloor, roleDemote, collapseMembers, subjectSeed, memberSeed,
                appendixPlacement, tieBreak, includeMentions, includeMay, appendixWindow,
                semanticGroupExpand, queryMode, subjectAnchor, groupBy, includeImportOnly, docSink, bm25Tail);
    }

    public static RetrievalControls defaults() {
        // These are the RECORD defaults — layer 1 of four. A served surface may deliberately apply a
        // different value; every such divergence is enumerated in ControlDefaultDivergences, with the
        // feature that decided it and why, and both surface guards fail on one that is not.
        //
        // This comment used to list the divergences itself. It named graphExpand (314) and stayed
        // silent about subjectSeed, which acquired the identical split in 319, and about
        // link-census's hard-wired posture, which no feature ever decided. That is what feature 401
        // (ROADMAP #314) replaced: a list maintained by hand goes stale, and this one did.
        return new RetrievalControls(0.25, 20, 32768, 8, 8, 200, true, Set.of(), Set.of(),
                DetailLevel.STANDARD, QueryFilters.empty(), false, false);
    }
}
