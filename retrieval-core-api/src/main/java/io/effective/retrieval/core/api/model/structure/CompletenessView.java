package io.effective.retrieval.core.api.model.structure;

import java.util.List;

/**
 * Feature 339 — the per-response completeness block, shared by the six bounded surfaces named in FR-001
 * ({@code impact}, {@code traverse}, {@code query_graph}, {@code explain_related},
 * {@code assemble_related_context}, {@code assemble_review_context}).
 *
 * <p>It answers the two ways an agent misreads a bounded response: reading an EMPTY result as an absence,
 * and reading a CAPPED result as complete. It lives in core-api for the same reason
 * {@link UncertaintyView} does — the two {@code assemble_*} surfaces build their JSON inside core-runtime
 * while the other four build theirs in {@code retrieval-mcp}, and core-api is the only module both can see
 * (core-api depends on nothing in-project).
 *
 * <p><strong>Emitted only when it says something</strong> (FR-004): absent iff the row list is non-empty
 * AND no bound fired. On that path the serialized key must be ABSENT — not {@code null}, not <code>{}</code>.
 * That matters most on {@code assemble_related_context}, whose record is handed straight to Jackson:
 * {@code ResponseJson}'s three compaction passes are {@code Map}/{@code List} walks that never reach a
 * record's components, so a plain nullable component there would serialize as {@code "completeness": null}
 * and violate the silence rule invisibly (FR-008a).
 *
 * <p><strong>Never serializes as an empty object</strong> (FR-008): {@code state} is mandatory, and
 * {@code ResponseJson} strips empty maps from map entries while preserving {@code false} and {@code 0}.
 *
 * @param state    mandatory; see {@link CompletenessState}
 * @param bounds   the controls that cut the result, in the FR-005b total order. Non-empty iff
 *                 {@code state != EMPTY}; null/empty otherwise. A list rather than one name because more
 *                 than one bound can fire, and naming only one sends the agent to a retry the other cuts.
 * @param posture  the merged negative-claim posture of the query's TYPE SCOPE — the types the query could
 *                 have traversed, which is the requested filter when there is one and the full registered
 *                 set otherwise. NOT the types observed in the rows: on an empty result that union is
 *                 empty, i.e. it carries nothing in exactly the case this block exists for (FR-006).
 *                 <strong>Null ⇒ the key is omitted</strong>, which is what a genuinely empty scope emits;
 *                 folding an empty set through the OPEN-wins merge would yield CLOSED (its identity) and
 *                 license absence on a query that constrained itself to nothing (FR-015).
 */
public record CompletenessView(
        CompletenessState state,
        List<BoundRef> bounds,
        String posture
) {

    public CompletenessView {
        bounds = bounds == null ? List.of() : List.copyOf(bounds);
    }

    /**
     * One control that bounded the result.
     *
     * @param name      the control that cut it, never the detector that revealed the cut — so {@code impact}
     *                  reports {@code maxResults} rather than {@code continuation}. Drawn from the closed
     *                  per-tool roster in {@code specs/339-response-completeness-envelope/evidence.md} §3.
     * @param limit     the value in force; null when the bound has no caller-visible number.
     * @param relaxable false when NO caller input governs this bound — which is the real situation for
     *                  {@code traceNodeBudget} ({@code RetrievalService.java:1389}), the server-side budget
     *                  behind search exhaustion on {@code impact}, {@code traverse} and
     *                  {@code explain_related}. An earlier revision of this feature required every name to
     *                  be a declared input of its tool; that was measured false, and the choice it forced —
     *                  name a control that did not bound the result, or omit the bound entirely — was worse
     *                  than admitting the bound is not relaxable. Telling an agent that retrying cannot help
     *                  is more useful than handing it a knob that does nothing.
     */
    /**
     * One bound that cut this response.
     *
     * <p>Feature 385 appended {@code dropped} and {@code minimumMatchingNameLength}, both nullable and
     * both written to the wire only when present, so every surface feature 339 already serves is
     * byte-identical. They exist because a query-shape bound has to report what it LOST, not only the
     * limit it hit: a caller that is told "the contains tier was skipped" and nothing else cannot tell
     * whether that cost it anything.
     *
     * @param name                      the bound's name, or a {@code query_bound.*} code
     * @param limit                     the limit that applied; null for bounds that have no limit
     * @param relaxable                 whether any caller control can raise it
     * @param retained                  units kept; null for bounds that do not count units
     * @param dropped                   units not built; null for bounds that do not count units
     * @param minimumMatchingNameLength contains-tier only: the artifact-name length a lost match needed
     */
    public record BoundRef(String name, Integer limit, boolean relaxable, Integer retained,
            Integer dropped, Integer minimumMatchingNameLength) {

        /** Feature 385: prior arity, so feature 339's construction sites and goldens do not move. */
        public BoundRef(String name, Integer limit, boolean relaxable) {
            this(name, limit, relaxable, null, null, null);
        }
    }
}
