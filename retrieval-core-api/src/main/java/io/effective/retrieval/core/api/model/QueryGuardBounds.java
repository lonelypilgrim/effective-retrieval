package io.effective.retrieval.core.api.model;

/**
 * Feature 384 (ROADMAP #277): the fixed bounds of the verbose-query guard.
 *
 * <p><strong>Why these live in {@code core-api} and not beside the guard in
 * {@code core-runtime}:</strong> {@link QueryReduction}'s compact constructor enforces
 * {@link #OUTPUT_CAP} and {@link #THRESHOLD}, and {@code core-api} must not depend on
 * {@code core-runtime}. The alternative is the same five literals written in two modules, which is
 * exactly how {@code graphExpand}'s Java default and its served default drifted apart — the failure
 * ROADMAP {@code #270} exists to catch. One definition, read by both sides.
 *
 * <p>Every value below is a measurement, not a preference. The basis is on each constant and the
 * full derivation is in {@code specs/384-query-guard-input-reduction/measurement/README.md}.
 */
public final class QueryGuardBounds {

    private QueryGuardBounds() {
    }

    /**
     * Reduce only a query STRICTLY LONGER than this many Unicode code points. A query of exactly
     * {@code THRESHOLD} is untouched, so the first guarded length is 1,001.
     *
     * <p>Chosen from the effect's own distribution rather than from caution. Binning the 299-instance
     * ablation by query length, the guard's win share over discordant pairs is 0.57 and 0.60 in the
     * 500-800 and 800-1,000 bands, rises to 0.75 in both bands above 1,000, and reaches 0.94 with a
     * mean delta of +0.36 above 3,000. Below 1,000 the guard is least reliably directional, and it
     * is also where a caller is most likely to have typed a deliberate query rather than pasted a
     * report. At this value the paired sign test is +0.0659, 30W/7L, p = 1.9e-04.
     */
    public static final int THRESHOLD = 1000;

    /**
     * The executed query may never exceed this many code points, whichever branch produced it.
     *
     * <p>Set equal to {@link #THRESHOLD} so the guard's output is, by construction, never a query
     * the guard would itself fire on — the reduction is idempotent. Measured on the ablation
     * population, the un-capped reduced query has p99 = 916 and max = 1,033 code points, so the cap
     * clips under 1% of rows.
     */
    public static final int OUTPUT_CAP = THRESHOLD;

    /**
     * The most code points the title may contribute to the executed query.
     *
     * <p>Half of {@link #OUTPUT_CAP}, so identifiers always keep half the executed query. Without
     * it, a pathologically long first line consumes the whole cap and pushes out every extracted
     * identifier — the higher-value half, and the only half that clears the gate alone.
     *
     * <p><strong>Inert on the measured population:</strong> the longest first line across all 315
     * candidate rows is 200 code points, so this bound never binds on any row the gate is read
     * against. It changes only the case the corpus does not contain.
     */
    public static final int TITLE_BUDGET = OUTPUT_CAP / 2;

    /**
     * The most identifier terms extraction may contribute. Term count on the ablation population is
     * p50 = 5, p90 = 27, max = 40.
     */
    public static final int MAX_TERMS = 40;

    /**
     * Head-prefix length used ONLY when the assembled query would otherwise be blank — an empty
     * first line AND zero extracted terms.
     *
     * <p><strong>This is not a recall mechanism, and the distinction is load-bearing.</strong> The
     * remediation plan (W8) specified falling back to head truncation whenever extraction yielded
     * fewer than some floor of terms. Re-measured on the {@code #284}-corrected harness, head
     * truncation is worth <em>nothing</em> — {@code A -> HEAD500} is +0.0012, 24W/23L, p = 1.0,
     * against a published +0.047 at p = 0.024 — because its entire apparent value had been avoiding
     * a harness defect rather than improving retrieval. The thin-extraction fallback built on it
     * scored -0.0082 against the plain reduced query. So it is refused, and what remains is a
     * correctness invariant that fired on 0 of 299 measured rows.
     */
    public static final int BLANK_FALLBACK = 500;

    /**
     * Feature 392 (ROADMAP #294): the caller-query hard ceiling, in Unicode code points, strictly
     * greater than. A {@code search_artifacts} / {@code er search} query longer than this is REFUSED
     * at the one point both surfaces cross ({@code RetrievalService.searchArtifactsForAgent}) with a
     * zero-row page carrying {@code search.query_ceiling_exceeded} -- never truncated, never reduced,
     * never scanned: the only work performed on such a query is counting its length.
     *
     * <p>{@code == 25 x THRESHOLD}. The value is the verdict of a pre-registered rule applied to the
     * pinned benchmark slice ({@code specs/392-caller-query-hard-ceiling/measurement/decision.md}):
     * the smallest candidate whose served-default recall loss is below 0.01, whose clustered CI
     * excludes 0.02, and whose CI lower bound is zero -- a bound that improves nothing measurable on
     * the served default may not measurably cost it anything either. It sits below the MCP transport
     * frame cap by construction ({@code CEILING x 12 < McpServerMain.MAX_FRAME_BYTES}, pinned by a
     * test), so the ceiling, not the frame cap, is the bound a caller meets.
     *
     * <p>Not in tension with feature 385's rule "never bound a query on its LENGTH": that rule is
     * about Lucene's determinization cost, which is content-dependent and is bounded by the engine's
     * own refusal. This is the input boundary of the RANKED-SEARCH path -- {@code search_artifacts}
     * and {@code er search}, the surfaces the row's family of defects lived on -- and length is
     * exactly what an input boundary is allowed to bound. It is NOT above every query-taking path:
     * the {@code assemble_related_context} / {@code assemble_fix_context} seed port
     * ({@code RetrievalService.seedSearch}) hands its prompt to the index with neither this ceiling
     * nor the 384 guard, bounded only by 385's per-producer caps. Filed as ROADMAP #297; it changes
     * packet semantics and owes its own decision.
     */
    public static final int CEILING = 25 * THRESHOLD;

    /** Reduce a long query automatically. The shipped default. */
    public static final String MODE_AUTO = "auto";

    /** Never reduce; reproduce the pre-feature outcome exactly, for any query. */
    public static final String MODE_VERBATIM = "verbatim";

    /** The reduced query was assembled from the title and extracted identifiers. */
    public static final String REASON_EXTRACTED = "extracted";

    /** Assembly would have produced a blank query, so a bounded head prefix was used instead. */
    public static final String REASON_BLANK_FALLBACK = "blank_fallback";

    /**
     * Resolves a caller-supplied mode. An unrecognised value — including {@code null} — resolves to
     * {@link #MODE_AUTO} rather than being rejected, matching how {@code tieBreak} and
     * {@code appendixWindow} already treat unknown values on this surface. Comparison is
     * case-insensitive and tolerant of surrounding whitespace; anything else is the default.
     */
    public static String resolveMode(String requested) {
        if (requested == null) {
            return MODE_AUTO;
        }
        String trimmed = requested.trim();
        return MODE_VERBATIM.equalsIgnoreCase(trimmed) ? MODE_VERBATIM : MODE_AUTO;
    }
}
