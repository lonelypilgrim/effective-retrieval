package io.effective.retrieval.core.runtime.shaping;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.ToIntFunction;

/**
 * Feature 390 (ROADMAP #292, FR-010/FR-011/FR-011a): the bounded reference a refinement hint carries
 * in place of the caller's raw query.
 *
 * <h2>Why a reference and not the query</h2>
 *
 * <p>Three hints ({@code bm25.recall_floor_applied}, {@code subject_seed.*}, {@code member_seed.*})
 * used to embed the whole query verbatim, at ~2.2 wire bytes per code point once JSON-escaped. On
 * {@code queryMode=auto} feature 384 caps the executed query at 1,000 code points, so nobody saw it;
 * on {@code queryMode=verbatim} nothing caps it, a 208,007-code-point report produced a ~460 KB
 * envelope, and the gateway correctly served feature 387's minimal survivor set — a page with no
 * rows. The field was redundant three ways (the caller holds the query, the response carries the
 * issued token list, the hint already names the tokens it acted on) and had no production reader.
 *
 * <h2>What is emitted (FR-011a — one shape on every {@code queryMode})</h2>
 *
 * <ul>
 *   <li>{@code queryTerms} — the longest PREFIX of the terms the search actually issued whose summed
 *       wire cost fits the budget, whole terms only, in issue order. Present iff at least one term is
 *       retained.</li>
 *   <li>{@code queryTermsOmitted} — how many issued terms are not listed. Present iff greater than
 *       zero.</li>
 *   <li>{@code query} — {@link EnvelopeEchoBounds#QUERY_PLACEHOLDER}, present iff NO term is retained,
 *       so the payload stays non-empty and names the query without carrying it.</li>
 * </ul>
 *
 * <h2>Why this is a bound by construction, not a budget check</h2>
 *
 * <p>The fragment never sees the query text at all — only the issued list — and a fixed byte budget
 * over whole terms cannot grow with the query. A term-COUNT cap would not do: a single
 * 208,007-code-point token passes any count. A budget CHECK would not do either: it leaves the
 * oversized value constructed and reopens the hole for the next producer that forgets to consult it.
 * {@link io.effective.retrieval.core.api.model.RefinementHint} separately rejects any payload string
 * over its ceiling at construction, so a future {@code data.put("query", query)} fails its own first
 * test.
 *
 * <p>The three hint sites deliberately do NOT join {@link EnvelopeEchoBounds#ECHO_BUDGET}: that
 * aggregate arbitrates carriers that can still grow; these cannot.
 */
public final class HintQueryTerms {

    /**
     * Wire bytes of term text one hint may carry. Worst case across the three simultaneously firing
     * hints is 1,024 B (recall floor 256 + member seed 256 + subject seed 256 for terms AND 256 for its
     * {@code skips} list) — equal to the aggregate feature 386 chose for its two carriers; ~10–20 real
     * identifiers fit a single budget. Far below the 4,096-byte constructor ceiling, so the guard cannot fire on
     * bounded output.
     */
    public static final int HINT_TERM_BUDGET = 256;

    private HintQueryTerms() {
    }

    /**
     * The FR-011a fragment for {@code issued}, to be merged into a hint payload with
     * {@code putAll}. Never empty; {@code queryTerms} and {@code query} are mutually exclusive.
     *
     * @param issued the terms the search issued, in issue order (never the raw query)
     * @param cost   wire cost of one term, the same function the echo budget uses
     * @param budget the byte budget for retained term text
     */
    public static Map<String, Object> reference(List<String> issued, ToIntFunction<String> cost, int budget) {
        List<String> safe = issued == null ? List.of() : issued;
        List<String> retained = EnvelopeEchoBounds.fitEntries(safe, cost, budget);
        int omitted = safe.size() - retained.size();
        Map<String, Object> fragment = new LinkedHashMap<>();
        if (retained.isEmpty()) {
            fragment.put("query", EnvelopeEchoBounds.QUERY_PLACEHOLDER);
        } else {
            fragment.put("queryTerms", List.copyOf(retained));
        }
        if (omitted > 0) {
            fragment.put("queryTermsOmitted", omitted);
        }
        return fragment;
    }
}
