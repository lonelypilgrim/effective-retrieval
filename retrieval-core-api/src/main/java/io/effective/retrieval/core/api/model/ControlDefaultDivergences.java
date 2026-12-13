package io.effective.retrieval.core.api.model;

import io.effective.retrieval.core.api.model.ControlDefaultDivergence.Kind;
import io.effective.retrieval.core.api.model.ControlDefaultDivergence.Layer;
import java.util.List;

/**
 * Feature 401 (ROADMAP #314) — the registry of INTENDED control-default divergences.
 *
 * <p>The single place this repository says which surfaces deliberately serve a default other than
 * {@link RetrievalControls#defaults()}, and who decided each. Before feature 401 the answer lived in
 * comments: fourteen Java sites name the {@code graphExpand} split, six guards each pin one control,
 * and nothing covered the set — which is how {@code subjectSeed} acquired the same split in feature
 * 319 without anything noticing.
 *
 * <p><b>The guard reads this in BOTH directions.</b> An observed divergence with no entry fails, and
 * an entry whose divergence is no longer observed fails too. The second direction is deliberate and
 * differs from feature 400's asymmetric totality guard: there, a registered-but-unobserved code was
 * merely unexercised; here it means a layer was collapsed, which is a served-behaviour change for
 * every caller that takes {@code defaults()} unmodified.
 *
 * <p><b>Entries are written from what the guard observes</b>, never the other way round. Populating
 * this list first and then building a guard that agrees with it would reproduce the hand-written
 * expectation map feature 377 refused for ROADMAP {@code #125}.
 */
public final class ControlDefaultDivergences {

    /**
     * Every intended divergence, in the order a reader should meet them.
     *
     * <p>Each row was transcribed from a guard's own failure output, not from an inventory. The
     * guards were written first and run against an EMPTY list; what they printed is what is below.
     * See {@code specs/401-control-default-layer-parity/evidence/red-first.md}.
     */
    public static final List<ControlDefaultDivergence> INTENDED = List.of(

            // ---- graphExpand: the divergence ROADMAP #314 is about --------------------------------
            new ControlDefaultDivergence("graphExpand", "search_artifacts", Kind.INTENDED_SPLIT,
                    Layer.RECORD, false, Layer.MCP_OBSERVED, true, "314",
                    "Feature 314 (ROADMAP #105, outcome FLIP) turned the graph appendix ON at the "
                            + "served surfaces so the measured 2.9x-3.8x recall lift is reachable "
                            + "without asking, and left the record at false so every caller taking "
                            + "defaults() unmodified stays byte-identical to the pre-280 build.", null),
            new ControlDefaultDivergence("graphExpand", "search", Kind.INTENDED_SPLIT,
                    Layer.RECORD, false, Layer.CLI_OBSERVED, true, "314",
                    "The CLI half of the same decision: `er search` serves the graph posture and "
                            + "`--no-graph-expand` exists because a control whose only flag turns it "
                            + "ON cannot express the old posture.", null),

            // ---- subjectSeed: the divergence the row does NOT mention -----------------------------
            new ControlDefaultDivergence("subjectSeed", "search_artifacts", Kind.INTENDED_SPLIT,
                    Layer.RECORD, false, Layer.MCP_OBSERVED, true, "319",
                    "Feature 319 (ROADMAP #85) repeated 314's shape for subject seeding, certified "
                            + "13W/0L/42 ties at deciding depth 5. ROADMAP #314 names only "
                            + "graphExpand; this entry exists because a gate built for one control "
                            + "would have left this one exactly as unguarded as it was.", null),
            new ControlDefaultDivergence("subjectSeed", "search", Kind.INTENDED_SPLIT,
                    Layer.RECORD, false, Layer.CLI_OBSERVED, true, "319",
                    "The CLI half of 319, with `--no-subject-seed` for the same reason "
                            + "`--no-graph-expand` exists.", null),

            // ---- subjectAnchor: the third served-only flip -----------------------------------------
            new ControlDefaultDivergence("subjectAnchor", "search_artifacts", Kind.INTENDED_SPLIT,
                    Layer.RECORD, false, Layer.MCP_OBSERVED, true, "483",
                    "Feature 483 Stage 2 (482 FR-008) turned subject-anchor promotion ON at the served "
                            + "surfaces on the computed full-corpus verdict GO (N): bug/A overall hit@5 "
                            + "+1.69 points [+1.30, +2.08], rank 1 identical in every pair, every harm "
                            + "floor passed on both Bench4BL lanes. The record stays false because Java "
                            + "callers and the other tools that build controls internally were not "
                            + "measured.", null),
            new ControlDefaultDivergence("subjectAnchor", "search", Kind.INTENDED_SPLIT,
                    Layer.RECORD, false, Layer.CLI_OBSERVED, true, "483",
                    "The CLI half of 483 (482 FR-009), with `--no-subject-anchor` for the same reason "
                            + "`--no-subject-seed` exists; `--subject-anchor` stays accepted as a no-op.", null),

            // ---- link-census: decided by nobody, which is the finding ------------------------------
            new ControlDefaultDivergence("graphExpand", "link-census", Kind.INTENDED_SPLIT,
                    Layer.RECORD, false, Layer.CLI_OBSERVED, true, "401",
                    "LinkCensusCommand.run hard-wires the posture ON with NO flag. Unlike every "
                            + "other row here, no feature decided it: feature 371 needed the "
                            + "consumed column measured under expansion and wrote `true` inline. "
                            + "Nothing observed it before feature 401 — the command does not pass "
                            + "its controls through the facade, and its own test asserts only the "
                            + "parsed options. Registered as intended, and the deciding feature is "
                            + "401 because that is the honest answer.", null),

            // ---- maxResults: a bound the surface carries, not a drift ------------------------------
            new ControlDefaultDivergence("maxResults", "search_artifacts", Kind.PER_TOOL_BOUND,
                    Layer.RECORD, 20, Layer.MCP_OBSERVED, 30, "389",
                    "Feature 389 (ROADMAP #281) set the search page default to 30 by a "
                            + "pre-registered live rule, and deliberately left the record at 20 for "
                            + "impact / explain_related / trace_boundary_flow and their CLI "
                            + "commands. Both fallbacks read one constant, SearchPageDefault.ROWS.", null),
            new ControlDefaultDivergence("maxResults", "search", Kind.PER_TOOL_BOUND,
                    Layer.RECORD, 20, Layer.CLI_OBSERVED, 30, "389",
                    "The CLI half of 389, reading the same SearchPageDefault.ROWS constant.", null),

            // ---- queryMode: two literals, one resolver ---------------------------------------------
            new ControlDefaultDivergence("queryMode", "search_artifacts", Kind.RESOLVED_EQUIVALENT,
                    Layer.DECLARED_SCHEMA, "auto", Layer.MCP_OBSERVED, null, "384",
                    "Feature 384 declares `auto` on the schema and has the parse pass the literal "
                            + "null, so QueryGuardBounds.resolveMode is the SINGLE resolution point "
                            + "and the parse cannot become a second default — the comment beside "
                            + "SearchArtifactsTool's queryMode parse says so in as many words. "
                            + "This is not a "
                            + "record-vs-served divergence: the record also says null.",
                    value -> QueryGuardBounds.resolveMode((String) value)));

    private ControlDefaultDivergences() {
    }

    /** The entry claiming a divergence, or {@code null} when none does. */
    public static ControlDefaultDivergence claiming(
            String control, String tool, ControlDefaultDivergence.Layer toLayer) {
        return INTENDED.stream()
                .filter(entry -> entry.covers(control, tool, toLayer))
                .findFirst()
                .orElse(null);
    }
}
