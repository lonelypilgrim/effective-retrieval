package io.effective.retrieval.core.runtime.structure;

import io.effective.retrieval.core.api.model.claims.NegativeClaimPosture;
import io.effective.retrieval.core.api.model.structure.CompletenessState;
import io.effective.retrieval.core.api.model.structure.CompletenessView;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

/**
 * Feature 339 — builds the {@link CompletenessView} for the six bounded surfaces in FR-001.
 *
 * <p>This class is the <strong>sole owner</strong> of two things the emit sites must not re-implement:
 * the FR-005b bound order, and whether a bound is {@code relaxable}. Emit sites report which bounds fired
 * and whether the row list is empty; everything else is decided here. Six surfaces each encoding the order
 * would drift, and only the surface a given test happened to cover would notice.
 */
public final class CompletenessViewMapper {

    /**
     * FR-005b bucket order. The buckets are <strong>name categories, not detector categories</strong>: a
     * detector sorts under the control it maps to, so {@code impact}'s {@code continuation.hasMore} sits in
     * the result-count bucket because it maps to {@code maxResults}.
     *
     * <p>0 = result-count controls; 1 = search-extent controls (bounds on how far the search ran, not on
     * how many rows survived); 2 = response-size controls.
     */
    private static final Map<String, Integer> BUCKETS = Map.ofEntries(
            Map.entry("limit", 0),
            Map.entry("maxPaths", 0),
            Map.entry("maxLinks", 0),
            Map.entry("maxResults", 0),
            Map.entry("budget", 1),
            Map.entry("maxDepth", 1),
            Map.entry("traceNodeBudget", 1),
            Map.entry("relatedEdgeScanBudget", 1),
            // Feature 385: query-shape bounds are search-EXTENT controls — they cut how far the search
            // ran, not how many rows survived — so they sort with budget and maxDepth, not with
            // maxResults.
            Map.entry("query_bound.contains_tier_skipped", 1),
            Map.entry("query_bound.domain_core_tokens_capped", 1),
            Map.entry("query_bound.content_tokens_capped", 1),
            Map.entry("query_bound.presence_gate_skipped", 1),
            Map.entry("query_bound.join_skipped", 1),
            Map.entry("query_bound.probe_terms_skipped", 1),
            Map.entry("query_bound.text_scoring_tokens_capped", 1),
            // Feature 388: the rewrite-time re-caps are the same category — a cut on how far the
            // search ran — and sit beside their construction-cap siblings. The fresh final review
            // found them missing here: `queryShapeBound` is generic over the record, this table is
            // not, and an unlisted name sorts into the silent default AFTER the response-size controls,
            // splitting one site's two records around an unrelated control.
            Map.entry("query_bound.domain_core_filtered_capped", 1),
            Map.entry("query_bound.content_filtered_capped", 1),
            Map.entry("query_bound.text_scoring_filtered_capped", 1),
            Map.entry("maxContextItems", 2),
            Map.entry("maxResponseSize", 2));

    /**
     * The bounds no caller input governs. {@code traceNodeBudget} is the server-side search budget at
     * {@code RetrievalService.java:1389} — it is in no tool's MCP input schema and no argument raises it.
     * {@code claimCap} is the hardcoded 50 in the review lane. Marking these unrelaxable is what makes the
     * roster honest; the alternative considered and rejected was naming a nearby caller control instead,
     * which would have told the agent to retry with a knob that cannot change the outcome.
     */
    private static final List<String> NOT_RELAXABLE = List.of("traceNodeBudget", "claimCap", "relatedEdgeScanBudget",
            // Feature 385: no caller control raises a clause ceiling or a determinization limit.
            "query_bound.contains_tier_skipped",
            "query_bound.domain_core_tokens_capped",
            "query_bound.content_tokens_capped",
            "query_bound.presence_gate_skipped",
            "query_bound.join_skipped",
            "query_bound.probe_terms_skipped",
            "query_bound.text_scoring_tokens_capped",
            // Feature 388: the rewrite-time re-caps — same ceiling, same absence of a caller control.
            "query_bound.domain_core_filtered_capped",
            "query_bound.content_filtered_capped",
            "query_bound.text_scoring_filtered_capped");

    private CompletenessViewMapper() {
    }

    /** Build one bound entry, deriving {@code relaxable} from the roster so a caller cannot get it wrong. */
    public static CompletenessView.BoundRef bound(String name, Integer limit) {
        return new CompletenessView.BoundRef(name, limit, !NOT_RELAXABLE.contains(name));
    }

    /**
     * Feature 385: one query-shape bound, carrying what it retained and what it dropped.
     *
     * <p>Always {@code relaxable = false}. No caller input raises a clause ceiling or a
     * determinization limit, and this class's roster exists precisely so a bound cannot claim
     * otherwise — pointing an agent at a knob that cannot change the outcome is the dishonesty
     * {@link #NOT_RELAXABLE} was introduced to prevent.
     */
    public static CompletenessView.BoundRef queryShapeBound(
            io.effective.retrieval.core.api.model.QueryBound bound) {
        // `limit` is deliberately NULL. Every pre-385 bound puts THE LIMIT THAT APPLIED in that slot,
        // and a retained count is not a limit: an agent reading bounds[].limit uniformly would read a
        // contains-tier skip's "limit: 0" as "the limit was zero". The retained count has its own key.
        return new CompletenessView.BoundRef(bound.reason(), null, false,
                bound.retained(), bound.dropped(), bound.minimumMatchingNameLength());
    }

    /**
     * @param rowsEmpty   whether the surface's row list is empty.
     * @param boundsFired the bounds that cut this response, in any order; empty when none did. Callers on
     *                    {@code traverse}, {@code explain_related} and {@code assemble_related_context}
     *                    MUST derive this from the diagnostic / {@code whyNot} channel, because the boolean
     *                    {@code truncated} flag on those surfaces is provably false at zero rows and would
     *                    report a budget-cut response as a plain empty one.
     * @param posture     the merged scope posture from {@code NegativeClaimPostureFold}; null ⇒ key omitted.
     * @return the block, or <strong>null when the response is non-empty and uncut</strong> (FR-004) — on
     *         that path the caller must omit the key entirely rather than write null or an empty object.
     */
    public static CompletenessView toView(boolean rowsEmpty,
            Collection<CompletenessView.BoundRef> boundsFired, NegativeClaimPosture posture) {
        // Always a mutable copy: this list is sorted in place below, and List.of() is immutable — passing
        // null used to reach sort() on an immutable list and throw, even though the contract above says
        // null is accepted. Not reachable from today's emit sites (they all build ArrayLists), which is
        // exactly why it survived until a test asked the question directly.
        List<CompletenessView.BoundRef> bounds =
                boundsFired == null ? new ArrayList<>() : new ArrayList<>(boundsFired);
        if (!rowsEmpty && bounds.isEmpty()) {
            return null;
        }
        bounds.sort(Comparator
                .comparingInt((CompletenessView.BoundRef b) -> BUCKETS.getOrDefault(b.name(), 3))
                .thenComparing(CompletenessView.BoundRef::name));
        CompletenessState state;
        if (!rowsEmpty) {
            state = CompletenessState.TRUNCATED;
        } else if (bounds.isEmpty()) {
            state = CompletenessState.EMPTY;
        } else {
            // Empty AND cut. Deliberately independent of posture: a bound that stopped the search means the
            // set was never enumerated, so even a relation declaring completeness has proven nothing.
            state = CompletenessState.BUDGET_PARTIAL;
        }
        return new CompletenessView(state, bounds, posture == null ? null : posture.token());
    }
}
