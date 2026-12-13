package io.effective.retrieval.core.api.model;

import java.util.List;

/**
 * Closed diagnostic and hint reason codes for core-owned artifact search behavior.
 */
public final class SearchDiagnosticCodes {
    public static final String INVALID_CURSOR = "search.invalid_cursor";
    public static final String STALE_CURSOR = "search.stale_cursor";
    public static final String CURSOR_PARAMETER_MISMATCH = "search.cursor_parameter_mismatch";
    public static final String TOO_MANY_RESULTS = "search.too_many_results";
    public static final String KIND_FILTER_SUGGESTED = "search.kind_filter_suggested";
    public static final String MIN_SCORE_SUGGESTED = "search.min_score_suggested";
    public static final String QUERY_EXPANDED = "search.query_expanded";
    /** Feature 091a (C3): emitted when a search request supplies an unrecognized {@code testScope} value. */
    public static final String INVALID_TEST_SCOPE = "search.invalid_test_scope";
    /**
     * Feature 091b (I1): emitted when a {@code pathFilter} glob is malformed (e.g. a leading-slash
     * pattern such as {@code /src/**} that can never match a stored no-leading-slash relative path)
     * or otherwise cannot be translated to a valid Lucene {@code RegExp}. The offending glob is
     * dropped; if ALL globs of a non-empty {@code pathFilter} are dropped, the filter is
     * UNSATISFIABLE and the bounded-empty result is returned — never a silent match-all.
     */
    public static final String INVALID_PATH_FILTER = "search.invalid_path_filter";
    /** Feature 409: a structured filter exceeded Lucene's compiler work limit. */
    public static final String FILTER_TOO_COMPLEX = "search.filter_too_complex";
    /**
     * Feature 226 (D-REV2): emitted when a non-empty, SATISFIABLE {@code pathFilter} removed every
     * text/kind/module-matched candidate AND a boolean probe (re-running the candidate search with
     * ONLY {@code pathFilter} stripped, through the same {@code Bm25SuppressionPolicy}) confirms that
     * removing {@code pathFilter} would recover a post-suppression result the user would actually see.
     * Distinct from {@code retrieval.no_results} (corpus genuinely empty) — here the path scope, not
     * the corpus, is empty. Uses the new {@code filter.*} namespace (cause = a filter). MUST be in
     * {@code all()}: {@code RefinementHint} validates {@code reason ∈ all()}.
     */
    public static final String PATH_EXCLUDED_ALL = "filter.path_excluded_all";
    /**
     * Feature 257 (FR-002/FR-003): emitted when an empty/blank {@code query} yields an empty ranked
     * result (and no higher-precedence branch — truncation, STALE generation, BM25 suppression — owns
     * the empty result first). An empty/blank query enumerates nothing; this honest code REPLACES the
     * misleading bare {@code retrieval.no_results} and the empty-query {@code retrieval.over_constrained}
     * (the empty query, not a filter, is the root cause) and names {@code get_architecture} as the
     * kind-enumeration path via the coupled {@code RefinementHint}. Fires with or without a kind/module
     * filter. Severity INFO (advisory navigation, not an error). MUST be in {@code all()}:
     * {@code RefinementHint} validates {@code reason ∈ all()}.
     */
    public static final String EMPTY_QUERY_NO_ENUMERATION = "search.empty_query_no_enumeration";

    /**
     * Feature 392 (ROADMAP #294): the query exceeded {@link QueryGuardBounds#CEILING} code points and
     * was refused before any other step -- on both surfaces, under every {@code queryMode}, with or
     * without a cursor. The page has zero rows, no cursor, no reduction/grounding/bounds record, and
     * exactly one {@code RefinementHint} with this reason whose {@code suggestedPatch} carries
     * {@code queryCeilingCodePoints} and {@code queryCodePoints} as integers. Request-side root cause
     * at INFO, the same class as {@link #EMPTY_QUERY_NO_ENUMERATION}.
     */
    public static final String QUERY_CEILING_EXCEEDED = "search.query_ceiling_exceeded";
    /**
     * Feature 280 (FR-013 / contract D8): emitted when {@code graphExpand=true} but the graph snapshot is
     * absent / stale / failed to load, so the graph-aware expansion did NOT run. The lexical pass-through
     * is byte-identical to the OFF result. Distinct from {@link #GRAPH_EXPANSION_EMPTY} (which means the
     * expansion DID run against a healthy snapshot but produced zero qualifying neighbours) — the two are
     * never inferred from absent GRAPH rows; the exact code is asserted from the envelope. A fixed code,
     * not free text.
     *
     * <p>This line read "Never emitted when {@code graphExpand=false} (SC-001 byte-identity)" until
     * 2026-08-08. That has been stale since feature 293: {@code RetrievalService} gates the expansion
     * block on {@code graphExpand() || implExpand()}, so an {@code implExpand}-only call emits this
     * code with {@code graphExpand=false}. The honest statement is that it is never emitted when
     * BOTH are off — which is what preserves the byte-identity SC-001 actually asserts.
     */
    public static final String GRAPH_EXPANSION_SKIPPED = "search.graph_expansion_skipped";
    /**
     * Feature 280 (FR-013 / contract D8): emitted when the expansion RAN against a healthy snapshot
     * but produced zero qualifying neighbours (no in-scope, above-floor, non-dangling, non-duplicate
     * reverse hops). The lexical block is unchanged. A fixed code, not free text. See
     * {@link #GRAPH_EXPANSION_SKIPPED} for the did-not-run case.
     *
     * <p>This said "when {@code graphExpand=true}" until 2026-08-08 — stale in the same way, and for
     * the same reason, as the line corrected on {@link #GRAPH_EXPANSION_SKIPPED}: since feature 293
     * the gate is {@code graphExpand() || implExpand()}, so an {@code implExpand}-only call reaches
     * here with {@code graphExpand=false}.
     */
    public static final String GRAPH_EXPANSION_EMPTY = "search.graph_expansion_empty";
    /**
     * Feature 289 (FR-013/FR-016): emitted when MCP/CLI supplied an unrecognized {@code minConfidence}
     * value. The request falls back to no floor (recall-safe, never a crash) and this code is surfaced
     * so the agent can see its filter was ignored — mirrors the {@link #INVALID_TEST_SCOPE} precedent.
     */
    public static final String INVALID_MIN_CONFIDENCE = "search.invalid_min_confidence";
    /**
     * Feature 289 (FR-014/FR-016): emitted when MCP/CLI supplied at least one unrecognized
     * {@code phaseFilter}/{@code --phase} token. The unrecognized token(s) are dropped (recognized
     * tokens still apply — "drop bad, apply good"); ONE stable code regardless of how many tokens
     * were unknown.
     */
    public static final String INVALID_PHASE = "search.invalid_phase";
    /**
     * Feature 295 (FR-008/RC-004): emitted when the recall floor re-banded otherwise-dropped BM25 rows
     * to {@link Confidence#HEURISTIC} on the main search path. INFO severity — the returned rows are
     * lowest-confidence lexical hits, not confident answers. Never emitted when {@code recallFloor=false}
     * or when post-filter survivors are empty (e.g. {@code minConfidence} above HEURISTIC removed them).
     */
    public static final String BM25_RECALL_FLOOR_APPLIED = "bm25.recall_floor_applied";
    /**
     * Feature 299 (FR-011): emitted whenever {@code subjectSeed=true} and at least one identifier-shaped
     * query token resolved distinctively to a subject (whether or not it injected rows). Payload
     * {@code {query, subjectIds, injectedCount, expansionActive, skips}}. When the control is on but
     * graph/inheritance expansion is off, {@code expansionActive=false} and {@code injectedCount=0} — the
     * honest resolved-but-no-op signal. Emitted independent of the expansion gate.
     */
    public static final String SUBJECT_SEED_APPLIED = "subject_seed.applied";
    /**
     * Feature 299 (FR-011): emitted when {@code subjectSeed=true} but NO token resolved distinctively to a
     * subject. Payload {@code {query, skips}}. Exactly one of {@link #SUBJECT_SEED_APPLIED} /
     * {@code SUBJECT_SEED_NO_SUBJECT} fires whenever {@code subjectSeed} is on.
     */
    public static final String SUBJECT_SEED_NO_SUBJECT = "subject_seed.no_subject";
    /**
     * Feature 309 (FR-014): emitted when {@code memberSeed=true} and at least one resolved TYPE subject
     * contributed member seeds. Payload {@code {query, subjectIds, memberSeedCount, injectedCount}}.
     */
    public static final String MEMBER_SEED_APPLIED = "member_seed.applied";
    /**
     * Feature 309 (FR-014): emitted when {@code memberSeed=true} but no member was seeded. Payload
     * {@code {query, reason}} plus {@code subjectIds} where a subject set exists. The {@code reason} is
     * drawn from the CLOSED, ORDERED set {@link #MEMBER_SEED_NOT_APPLIED_REASONS} — evaluated
     * outermost-gate-first, so a reader is sent to the flag that actually needs changing rather than to
     * an inner cause that only holds because an outer one does.
     *
     * <p>Exactly one of {@link #MEMBER_SEED_APPLIED} / {@code MEMBER_SEED_NOT_APPLIED} fires whenever
     * {@code memberSeed} is on — never zero, never two.
     */
    public static final String MEMBER_SEED_NOT_APPLIED = "member_seed.not_applied";

    /** Feature 309 (FR-014): neither graph nor inheritance expansion is enabled. */
    public static final String MEMBER_SEED_REASON_EXPANSION_OFF = "expansion_off";
    /** Feature 309 (FR-014): expansion is on but subject seeding is off. */
    public static final String MEMBER_SEED_REASON_SUBJECT_SEED_OFF = "subject_seed_off";
    /** Feature 309 (FR-014): expansion is on but the graph snapshot is absent or not FRESH. */
    public static final String MEMBER_SEED_REASON_SNAPSHOT_UNAVAILABLE = "snapshot_unavailable";
    /** Feature 309 (FR-014): subject seeding ran and resolved no subject of a Java type kind. */
    public static final String MEMBER_SEED_REASON_NO_TYPE_SUBJECT = "no_type_subject";
    /** Feature 309 (FR-014): a type subject resolved but declared no seedable member. */
    public static final String MEMBER_SEED_REASON_NO_ELIGIBLE_MEMBER = "no_eligible_member";

    /**
     * Feature 309 (FR-014): the closed reason set, IN PRECEDENCE ORDER. Order is part of the contract —
     * when two causes hold at once the earlier one is reported, because it is the outer gate.
     */
    public static final List<String> MEMBER_SEED_NOT_APPLIED_REASONS = List.of(
            MEMBER_SEED_REASON_EXPANSION_OFF,
            MEMBER_SEED_REASON_SUBJECT_SEED_OFF,
            MEMBER_SEED_REASON_SNAPSHOT_UNAVAILABLE,
            MEMBER_SEED_REASON_NO_TYPE_SUBJECT,
            MEMBER_SEED_REASON_NO_ELIGIBLE_MEMBER);

    /**
     * Feature 402 (FR-013): emitted when {@code subjectAnchor=true}, subject seeding is on, the request
     * reached the lexical block with a non-blank query, and the step CHANGED THE SERVED ORDER — after the
     * phaseFilter/minConfidence removal passes, the non-appendix id sequence differs from the un-promoted
     * one. Payload {@code {queryTerms, promoted:[{artifactId, resolution, fromRank, toRank}],
     * promotedOmitted?, anchoredFileCount, servedResolutions:{UNIQUE, CANDIDATES}, unnamedSubjects}} (the last
     * added by feature 483: retained subjects that are not named types); ranks are lexical-block
     * positions after filters, before appendix placement. {@code promoted} lists the MOVED rows and is
     * trimmed to the echo budget; {@code servedResolutions} counts every served anchor, moved or not,
     * before that trim. Exactly one of this / {@link #SUBJECT_ANCHOR_NOT_APPLIED} fires whenever the
     * control is on and the lexical block was reached; the early-return paths (blank query, all-malformed
     * pathFilter, query-ceiling refusal, legacy db.table fast path) emit neither.
     */
    public static final String SUBJECT_ANCHOR_APPLIED = "subject_anchor.applied";
    /**
     * Feature 402 (FR-011/FR-013): emitted when {@code subjectAnchor=true} but the served order did not
     * change. Payload {@code {queryTerms, reason}} plus {@code anchoredFileCount, cap} for
     * {@code anchor_cap_exceeded} and {@code unnamedSubjects} for {@code unnamed_subject} (feature 483). The {@code reason} is drawn from the CLOSED, ORDERED set
     * {@link #SUBJECT_ANCHOR_NOT_APPLIED_REASONS}, evaluated in that order, first true wins.
     */
    public static final String SUBJECT_ANCHOR_NOT_APPLIED = "subject_anchor.not_applied";
    /** Subject seeding is off, so the resolver never ran and there is nothing to anchor on. */
    public static final String SUBJECT_ANCHOR_REASON_SUBJECT_SEED_OFF = "subject_seed_off";
    /** The resolver returned no subject for this query. */
    public static final String SUBJECT_ANCHOR_REASON_NO_SUBJECT = "no_subject";
    /**
     * Feature 483 (FR-004): the resolver returned subjects, but none is a type whose simple name the executed
     * query names as a whole identifier, with exact case. Decided before any row is examined.
     */
    public static final String SUBJECT_ANCHOR_REASON_UNNAMED_SUBJECT = "unnamed_subject";
    /** No lexical row carries a resolved subject's artifact id (kind/path-filtered, suppressed, or unmatched). */
    public static final String SUBJECT_ANCHOR_REASON_NO_ANCHOR_ROW = "no_anchor_row";
    /** The anchor rows span more distinct source files than the cap allows (an indirect-bug shape). */
    public static final String SUBJECT_ANCHOR_REASON_ANCHOR_CAP_EXCEEDED = "anchor_cap_exceeded";
    /**
     * The anchor rows already sit where the step would put them: leading the lexical block, or directly
     * behind its first row (decided at the step, pre-filter). Feature 481 widened this from "positions 1..k".
     */
    public static final String SUBJECT_ANCHOR_REASON_ALREADY_LEADING = "already_leading";
    /** Rows moved at the step, but after the removal passes the served order equals control-off. */
    public static final String SUBJECT_ANCHOR_REASON_NO_SERVED_CHANGE = "no_served_change";
    /** The closed, ORDERED reason set for {@link #SUBJECT_ANCHOR_NOT_APPLIED}; the ladder is evaluated in this order. */
    public static final List<String> SUBJECT_ANCHOR_NOT_APPLIED_REASONS = List.of(
            SUBJECT_ANCHOR_REASON_SUBJECT_SEED_OFF,
            SUBJECT_ANCHOR_REASON_NO_SUBJECT,
            SUBJECT_ANCHOR_REASON_UNNAMED_SUBJECT,
            SUBJECT_ANCHOR_REASON_NO_ANCHOR_ROW,
            SUBJECT_ANCHOR_REASON_ANCHOR_CAP_EXCEEDED,
            SUBJECT_ANCHOR_REASON_ALREADY_LEADING,
            SUBJECT_ANCHOR_REASON_NO_SERVED_CHANGE);

    /**
     * Feature 506 (FR-006): emitted when {@code docSink=true}, the request reached the lexical block with a
     * non-blank query, and the sink moved at least one served documentation ({@code doc.*}) row below a code
     * row. Payload {@code {queryTerms, movedCount, docRowCount, firstCodeRankBefore}}: counts over the served
     * lexical rows, and the 1-based lexical position the first code row held before the sink (it is 1 after).
     * Exactly one of this / {@link #DOC_SINK_NOT_APPLIED} fires whenever the control is on and the lexical
     * block was reached; the early-return paths emit neither.
     */
    public static final String DOC_SINK_APPLIED = "doc_sink.applied";
    /**
     * Feature 506 (FR-006): emitted when {@code docSink=true} but nothing moved. Payload
     * {@code {queryTerms, reason}}, the reason drawn from the closed, ordered {@link #DOC_SINK_NOT_APPLIED_REASONS}.
     */
    public static final String DOC_SINK_NOT_APPLIED = "doc_sink.not_applied";
    /** No served lexical row is documentation (an empty block included). */
    public static final String DOC_SINK_REASON_NO_DOC_ROW = "no_doc_row";
    /** Every served lexical row is documentation. */
    public static final String DOC_SINK_REASON_NO_CODE_ROW = "no_code_row";
    /** Every documentation row already follows every code row. */
    public static final String DOC_SINK_REASON_ALREADY_BELOW = "already_below";
    /** The closed, ORDERED reason set for {@link #DOC_SINK_NOT_APPLIED}; first true wins. */
    public static final List<String> DOC_SINK_NOT_APPLIED_REASONS = List.of(
            DOC_SINK_REASON_NO_DOC_ROW, DOC_SINK_REASON_NO_CODE_ROW, DOC_SINK_REASON_ALREADY_BELOW);

    /**
     * Feature 508 (FR-003): emitted when {@code bm25Tail=true}, the lexical lane was reached with a non-blank
     * query, an eligible multi-token probe would have returned before BM25, and the BM25 lane run below it
     * added at least one row. Payload {@code {queryTerms, appendedCount}}: the BM25-phase entries of the
     * deduplicated, eligible candidate list, counted before member collapse. Exactly one of this /
     * {@link #BM25_TAIL_NOT_APPLIED} fires whenever the control is on and the lane was reached.
     */
    public static final String BM25_TAIL_APPLIED = "bm25_tail.applied";
    /**
     * Feature 508 (FR-003): emitted when {@code bm25Tail=true} but the tail added nothing. Payload
     * {@code {queryTerms, reason}}, the reason drawn from the closed, ordered {@link #BM25_TAIL_NOT_APPLIED_REASONS}.
     */
    public static final String BM25_TAIL_NOT_APPLIED = "bm25_tail.not_applied";
    /** The query has fewer than two whitespace tokens, so there is no multi-token probe. */
    public static final String BM25_TAIL_REASON_SINGLE_TOKEN = "single_token";
    /** No multi-token probe row reached {@code minScore}, so BM25 already ran. */
    public static final String BM25_TAIL_REASON_PROBE_NOT_ELIGIBLE = "probe_not_eligible";
    /** The tail ran, and every BM25 hit was already a row or fell below {@code minScore}. */
    public static final String BM25_TAIL_REASON_NO_NEW_ROW = "no_new_row";
    /** The closed, ORDERED reason set for {@link #BM25_TAIL_NOT_APPLIED}; first true wins. */
    public static final List<String> BM25_TAIL_NOT_APPLIED_REASONS = List.of(
            BM25_TAIL_REASON_SINGLE_TOKEN, BM25_TAIL_REASON_PROBE_NOT_ELIGIBLE, BM25_TAIL_REASON_NO_NEW_ROW);

    /**
     * Feature 507 (FR-006): the refinement-hint reason that points a single-token negative search at
     * {@code resolve_symbol}'s {@code nearMisses}. It travels only as a hint, beside the response's
     * {@code noExactMatch: true}; it never enters {@code diagnostics}, which would repeat the marker.
     */
    public static final String NO_EXACT_MATCH = "search.no_exact_match";

    /**
     * Feature 310 (FR-015d/FR-018): emitted when the GRAPH appendix was actually PLACED — expansion
     * on, snapshot usable, appendix non-empty. Payload {@code {strategy}}, plus the EFFECTIVE
     * {@code offset} and {@code budget} when {@code reserved-budget} is the active strategy;
     * {@code trailing} has no such parameters, so those keys are ABSENT rather than null.
     *
     * <p>Reports the strategy that RAN, never the one requested — an unrecognised name resolves to
     * the default rather than failing the request, so the two can differ and the agent must be told
     * which ordering produced the rows it is reading.
     *
     * <p>Never emitted on the expansion-off, stale/absent-snapshot, or empty-appendix paths, which is
     * what keeps those responses byte-identical to the pre-feature build (FR-008a).
     */
    public static final String APPENDIX_PLACEMENT_APPLIED = "appendix_placement.applied";

    /**
     * Feature 311 (FR-021/FR-022): emitted whenever a NON-EMPTY GRAPH appendix is produced — not only
     * when a bounded selection truncated, and not only on a score plateau. Payload
     * {@code {rule, considered, returned}}.
     *
     * <p>{@code rule} is the tie-break that RAN, never the one requested: an unrecognised name
     * resolves to the default rather than failing the request, so the two can differ and the agent
     * must be told which ordering produced the rows it is reading.
     *
     * <p>{@code considered} is the number of DISTINCT candidates that qualified before either bounded
     * selection truncated — post-floor, post-dangling-drop, post-kind/module guard, post-lexical
     * de-duplication. It is deliberately NOT the global cap's input, which the per-seed quota has
     * already thinned: reporting that would say "25 of 50" where the honest answer is "25 of 295".
     * With {@code returned}, it is the first signal that tells a reader a bounded appendix IS bounded
     * — a set of 25 drawn from 295 equally-scoring candidates is a materially different epistemic
     * situation from 25 drawn from 25, and nothing in the response said so before.
     *
     * <p>Never emitted on the expansion-off, unusable-snapshot or empty-appendix paths, which is what
     * keeps those responses byte-identical to the pre-feature build (FR-010).
     */
    public static final String TIE_BREAK_APPLIED = "tie_break.applied";

    /**
     * Feature 364 (ROADMAP #90, FR-004/FR-005/FR-007/FR-007a): emitted on EVERY expansion-on request,
     * whether or not an appendix row lands on the page. Payload {@code {window, rowsBeyondRequested}}
     * under {@code reserved}, plus {@code monotonicityAffirmed} under {@code additive} — and, only
     * when that affirmation is false, {@code withheldCount} and {@code recovery}.
     *
     * <p><b>The gating is deliberately WIDER than its two siblings.</b>
     * {@link #APPENDIX_PLACEMENT_APPLIED} and {@link #TIE_BREAK_APPLIED} fire only when a non-empty
     * appendix was produced, because neither can have influenced anything otherwise. The window CUT,
     * by contrast, runs on every expansion-on request — so "report which window actually ran" applies
     * to every one of them, including a page that happens to carry no appendix row.
     *
     * <p>{@code window} is the window that RAN, never the one requested: an unrecognised name
     * resolves to the default rather than failing the request.
     *
     * <p>{@code monotonicityAffirmed} is emitted ONLY under {@code additive}. Under {@code reserved}
     * a {@code true} would be a false claim — that posture evicts base-arm rows by design — and a
     * {@code false} would violate the contract that only a response-size ceiling may set it false. So
     * the key is ABSENT there rather than guessed.
     *
     * <p>Never emitted on the expansion-off path, which is what keeps those responses byte-identical
     * to the pre-feature build (FR-009a).
     */
    public static final String APPENDIX_WINDOW_APPLIED = "appendix_window.applied";

    /**
     * Feature 317 (FR-003/FR-007): an empty {@code search_artifacts} result on a project with no
     * usable corpus. **This is not a new code** — it is the string {@code tracePath} and
     * {@code traverse} have emitted since before this feature, referenced here from its single home
     * so no second literal exists. It is registered in {@link #all()} for one reason: {@code
     * RefinementHint} validates {@code reason ∈ all()}, and without membership the code could be
     * reported with no remediation attached, which is the half-answer FR-007 exists to prevent.
     *
     * <p>Note this catalog is the RefinementHint allow-list rather than a {@code search.*}-only
     * namespace — it already carries {@code filter.*}, {@code bm25.*}, {@code subject_seed.*},
     * {@code member_seed.*}, {@code appendix_placement.*} and {@code tie_break.*}.
     *
     * <p><b>Not to be confused with {@code index.not_indexed}</b> in {@link IndexDiagnosticCodes},
     * which belongs to the indexing-correctness family. This is the retrieval-side code an agent
     * sees when a QUERY cannot be answered, and the two have coexisted since long before 317.
     *
     * <p>The literal lives here because core-api is the only module both {@code retrieval-core-runtime}
     * (which emits it) and {@code retrieval-mcp} (which consumes it) can see.
     */
    public static final String NOT_INDEXED = "retrieval.not_indexed";

    /**
     * Feature 385 (ROADMAP #278, FR-004): the contains-tier candidate clauses were not built because
     * the search engine refused to compile them. Both clauses are dropped together — never one of
     * two — so this bound's counts are always {@code retained = 0, dropped = 2}, and it is the one
     * member of this family that also carries a minimum matching artifact-name length.
     *
     * <p>The tier is reported as <b>skipped, not proven empty</b>. A contains match would still have
     * been possible for an artifact whose name is at least as long as the query; no measured corpus
     * holds such a name, but that is an observation about corpora, not a proof, and the response says
     * so rather than claiming nothing was lost.
     */
    public static final String QUERY_BOUND_CONTAINS_TIER_SKIPPED = "query_bound.contains_tier_skipped";
    /** Feature 385: the probe's per-domain-core-token clause loop was capped at its builder's ceiling. */
    public static final String QUERY_BOUND_DOMAIN_CORE_TOKENS_CAPPED = "query_bound.domain_core_tokens_capped";
    /** Feature 385: the structured-content per-token clause loop was capped at its builder's ceiling. */
    public static final String QUERY_BOUND_CONTENT_TOKENS_CAPPED = "query_bound.content_tokens_capped";
    /**
     * Feature 385: a multi-token probe sub-search was skipped because its non-leading-token presence
     * gate could not be applied in full.
     *
     * <p>Skipped, never partially applied. Those are required-match clauses, so dropping the overflow
     * would widen the query — and the rows that branch emits carry {@code matchedTokens} listing every
     * query token, so a widened result would assert evidence it never obtained. This code was
     * {@code presence_tokens_capped} until review found that capping them did exactly that.
     */
    public static final String QUERY_BOUND_PRESENCE_GATE_SKIPPED = "query_bound.presence_gate_skipped";
    /**
     * Feature 385: the cross-artifact containing-type join was skipped whole.
     *
     * <p>Distinct from {@link #QUERY_BOUND_PROBE_TERMS_SKIPPED} because the losses are different in
     * kind: that one counts probe TERMS not built, this one says an entire retrieval tier produced
     * nothing. They shared a code until review pointed out that a term count would hide the tier.
     */
    public static final String QUERY_BOUND_JOIN_SKIPPED = "query_bound.join_skipped";
    /**
     * Feature 385: the text-scoring tier issues three clauses per token, so it reaches the 1,024-clause
     * ceiling at 342 issued tokens and the retained prefix was capped. This is the site that accounts
     * for 103 of the 134 measured failures — the roadmap row named the other one.
     */
    public static final String QUERY_BOUND_TEXT_SCORING_TOKENS_CAPPED = "query_bound.text_scoring_tokens_capped";

    /**
     * Feature 385: a wildcard probe term was not built because the engine refused to compile it.
     *
     * <p>Covers the multi-token probe's leading-term wildcards and its containing-type join. This
     * code was <b>added during implementation</b>, not planned: the site table derived from the
     * failure census listed the contains tier as the only place a whole query string is compiled into
     * an automaton, and running the shortest measured failure showed that a single long token reaches
     * the same refusal through the probe's per-token wildcards. The census was over failures that
     * happened, and it could not see a site that a nearer one always reached first.
     *
     * <p>The containing-type join's wildcard is a {@code MUST} clause, so when it cannot be compiled
     * the whole join is skipped rather than the clause dropped: dropping a required clause would widen
     * the query from "must contain this" to "anything", which is a correctness change, not a bound.
     */
    public static final String QUERY_BOUND_PROBE_TERMS_SKIPPED = "query_bound.probe_terms_skipped";

    /**
     * Feature 388 (ROADMAP #291): the domain-core probe's builder, capped at the ceiling by 385, was
     * refused by the engine at REWRITE once the parent's structured filter clauses were inlined beside
     * it; the probe re-ran with the largest domain-core prefix the engine accepts.
     *
     * <p>A second record on the same site, never a rewrite of 385's: the construction cap keeps its
     * own {@code retained}, this one reports what the filters cost beyond it, and the two reconcile to
     * the issued count. The trigger is any parent clause — {@code testScope}, a path or kind or
     * producer filter, {@code module}, a required token — because the capped builder sits at exactly
     * the ceiling and the engine counts the parent's clauses with it.
     */
    public static final String QUERY_BOUND_DOMAIN_CORE_FILTERED_CAPPED = "query_bound.domain_core_filtered_capped";
    /** Feature 388: the structured-content tier's capped builder, refused at rewrite beside the filters and re-capped. */
    public static final String QUERY_BOUND_CONTENT_FILTERED_CAPPED = "query_bound.content_filtered_capped";
    /**
     * Feature 388: the text-scoring tier's capped builder, refused at rewrite beside the filters and
     * re-capped. 385's cap leaves this tier at 1,023 clauses, so at the default ceiling ONE filter
     * clause fits and two refuse — the whole of "either filter alone survives; both together throw".
     */
    public static final String QUERY_BOUND_TEXT_SCORING_FILTERED_CAPPED = "query_bound.text_scoring_filtered_capped";

    /**
     * Feature 385: the closed {@code query_bound.*} family, in the order the sites run.
     *
     * <p>A family of codes rather than one code plus a separate reason field, because the agent
     * search envelope's diagnostics channel is a {@code List<String>} of codes: a reason held anywhere
     * else would tell an agent that <em>a</em> bound fired without telling it <em>which</em>. Exactly
     * one code per applied bound, so a query tripping two bounds carries two.
     *
     * <p>Feature 388 appended three rewrite-time codes after 385's seven, in the order those sites run
     * ({@code probeMatches} → {@code contentMatches} → {@code bm25Matches}); ten in all.
     */
    public static final List<String> QUERY_BOUND_CODES = List.of(
            QUERY_BOUND_CONTAINS_TIER_SKIPPED,
            QUERY_BOUND_DOMAIN_CORE_TOKENS_CAPPED,
            QUERY_BOUND_CONTENT_TOKENS_CAPPED,
            QUERY_BOUND_PRESENCE_GATE_SKIPPED,
            QUERY_BOUND_PROBE_TERMS_SKIPPED,
            QUERY_BOUND_JOIN_SKIPPED,
            QUERY_BOUND_TEXT_SCORING_TOKENS_CAPPED,
            QUERY_BOUND_DOMAIN_CORE_FILTERED_CAPPED,
            QUERY_BOUND_CONTENT_FILTERED_CAPPED,
            QUERY_BOUND_TEXT_SCORING_FILTERED_CAPPED);

    private static final List<String> ALL = List.of(
            INVALID_CURSOR,
            STALE_CURSOR,
            CURSOR_PARAMETER_MISMATCH,
            TOO_MANY_RESULTS,
            KIND_FILTER_SUGGESTED,
            MIN_SCORE_SUGGESTED,
            QUERY_EXPANDED,
            INVALID_TEST_SCOPE,
            INVALID_PATH_FILTER,
            PATH_EXCLUDED_ALL,
            EMPTY_QUERY_NO_ENUMERATION,
            QUERY_CEILING_EXCEEDED,
            GRAPH_EXPANSION_SKIPPED,
            GRAPH_EXPANSION_EMPTY,
            INVALID_MIN_CONFIDENCE,
            INVALID_PHASE,
            BM25_RECALL_FLOOR_APPLIED,
            SUBJECT_SEED_APPLIED,
            SUBJECT_SEED_NO_SUBJECT,
            MEMBER_SEED_APPLIED,
            MEMBER_SEED_NOT_APPLIED,
            SUBJECT_ANCHOR_APPLIED,
            SUBJECT_ANCHOR_NOT_APPLIED,
            DOC_SINK_APPLIED,
            DOC_SINK_NOT_APPLIED,
            BM25_TAIL_APPLIED,
            BM25_TAIL_NOT_APPLIED,
            NO_EXACT_MATCH,
            APPENDIX_PLACEMENT_APPLIED,
            TIE_BREAK_APPLIED,
            APPENDIX_WINDOW_APPLIED,
            NOT_INDEXED,
            QUERY_BOUND_CONTAINS_TIER_SKIPPED,
            QUERY_BOUND_DOMAIN_CORE_TOKENS_CAPPED,
            QUERY_BOUND_CONTENT_TOKENS_CAPPED,
            QUERY_BOUND_PRESENCE_GATE_SKIPPED,
            QUERY_BOUND_PROBE_TERMS_SKIPPED,
            QUERY_BOUND_JOIN_SKIPPED,
            QUERY_BOUND_TEXT_SCORING_TOKENS_CAPPED,
            QUERY_BOUND_DOMAIN_CORE_FILTERED_CAPPED,
            QUERY_BOUND_CONTENT_FILTERED_CAPPED,
            QUERY_BOUND_TEXT_SCORING_FILTERED_CAPPED,
            FILTER_TOO_COMPLEX
    );

    private SearchDiagnosticCodes() {
    }

    public static List<String> all() {
        return ALL;
    }
}
