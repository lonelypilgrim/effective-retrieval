package io.effective.retrieval.core.api.model.structure;

import java.util.List;

/**
 * Feature 167 — the core-api projection of the core-runtime {@code UncertaintyBlock}, attached to
 * {@code ImpactResult} and {@link ArtifactStructure} so {@code impact}/{@code describe_artifact_structure}
 * can carry the block WITHOUT core-api depending on core-runtime (C-2). The runtime service maps its block
 * into this view via the core-runtime {@code UncertaintyViewMapper}; the MCP/CLI surfaces render it. ABSENT
 * (the field is null) when the subject did not resolve (FR-008).
 *
 * <p>Same observable fields as the block; list fields null→empty in the compact constructor.
 *
 * @param clean                  no actionable doubt (see block invariant)
 * @param heuristicLinkCount     strict HEURISTIC count
 * @param inferredLinkCount      strict INFERRED count — CONTEXT only
 * @param heuristicLinks         full surfaces only; ordered, capped
 * @param unpinnedCalls          full surfaces only; ordered, capped, at-most-once
 * @param interfaceDispatchCount structural interface-dispatch ambiguity (full surfaces only)
 * @param reasonSummary          impact-only sorted-distinct linkType names
 * @param truncated              {@code == (omittedCount > 0)}
 * @param omittedCount           omitted ENTRIES only
 * @param followupHandle         non-null IFF truncated
 * @param note                   deterministic advisory; null IFF clean
 * @param byReason               Feature 230 (I1) — ADDITIVE, always-computed count-bearing breakdown of the
 *                               heuristic-uncertainty population by reason, over the FULL population (NOT the
 *                               capped enumerated lists), count-DESC then reason-ASC, top-20 honest overflow.
 *                               The collapsed standard-detail transport shape {@code {count, byReason}} is
 *                               sourced from {@code byReasonTotal} (NOT this list's sum) so it never
 *                               under-reports when this list is capped. Empty when there is no heuristic doubt.
 * @param byReasonTotal          Feature 230 (O2, post-impl): the TRUE reason-instance population the
 *                               {@code byReason} breakdown tallies. The collapsed {@code count} is sourced from
 *                               THIS; invariant {@code byReasonTotal >= sum(byReason.count)} (equality unless
 *                               >20 distinct reasons forced the cap).
 * @param byReasonOmittedCount   Feature 230 (O2, post-impl): DISTINCT reasons omitted from {@code byReason} by
 *                               the top-20 cap; 0 unless >20 distinct reasons exist. Mirrors
 *                               {@code coverageSummary.byContainerOmittedCount}.
 */
public record UncertaintyView(
        boolean clean,
        int heuristicLinkCount,
        int inferredLinkCount,
        List<Link> heuristicLinks,
        List<UnpinnedCall> unpinnedCalls,
        int interfaceDispatchCount,
        List<String> reasonSummary,
        boolean truncated,
        int omittedCount,
        String followupHandle,
        String note,
        List<ReasonCount> byReason,
        int byReasonTotal,
        int byReasonOmittedCount
) {

    public UncertaintyView {
        heuristicLinks = heuristicLinks == null ? List.of() : List.copyOf(heuristicLinks);
        unpinnedCalls = unpinnedCalls == null ? List.of() : List.copyOf(unpinnedCalls);
        reasonSummary = reasonSummary == null ? List.of() : List.copyOf(reasonSummary);
        byReason = byReason == null ? List.of() : List.copyOf(byReason);
    }

    /**
     * Feature 230 — back-compat 11-arg constructor (no {@code byReason}); the additive fields default to an
     * empty list / zero. Preserves existing positional construction (e.g. impact subset, test fixtures).
     */
    public UncertaintyView(boolean clean, int heuristicLinkCount, int inferredLinkCount, List<Link> heuristicLinks,
            List<UnpinnedCall> unpinnedCalls, int interfaceDispatchCount, List<String> reasonSummary,
            boolean truncated, int omittedCount, String followupHandle, String note) {
        this(clean, heuristicLinkCount, inferredLinkCount, heuristicLinks, unpinnedCalls, interfaceDispatchCount,
                reasonSummary, truncated, omittedCount, followupHandle, note, List.of(), 0, 0);
    }

    /**
     * Feature 230 — back-compat 12-arg constructor (carries {@code byReason} but not the post-impl honesty
     * scalars); {@code byReasonTotal} defaults to {@code sum(byReason.count)} and {@code byReasonOmittedCount}
     * to 0, preserving count==sum for callers that do not over-cap the breakdown.
     */
    public UncertaintyView(boolean clean, int heuristicLinkCount, int inferredLinkCount, List<Link> heuristicLinks,
            List<UnpinnedCall> unpinnedCalls, int interfaceDispatchCount, List<String> reasonSummary,
            boolean truncated, int omittedCount, String followupHandle, String note, List<ReasonCount> byReason) {
        this(clean, heuristicLinkCount, inferredLinkCount, heuristicLinks, unpinnedCalls, interfaceDispatchCount,
                reasonSummary, truncated, omittedCount, followupHandle, note, byReason, sumOf(byReason), 0);
    }

    private static int sumOf(List<ReasonCount> byReason) {
        if (byReason == null) {
            return 0;
        }
        int sum = 0;
        for (ReasonCount rc : byReason) {
            sum += rc.count();
        }
        return sum;
    }

    /** Feature 230 — one heuristic-uncertainty reason bucket ({@code count} over the FULL population). */
    public record ReasonCount(String reason, int count) {
    }

    /**
     * One HEURISTIC-band link.
     *
     * @param from   source artifact id
     * @param to     target artifact id
     * @param reason deterministic reason (link type + resolution strategy)
     */
    public record Link(String from, String to, String reason) {
    }

    /**
     * One {@code declaring-class-fallback} call (member unpinned among {@code candidateCount} candidates).
     *
     * @param from           call-site artifact id
     * @param to             resolved declaring-class target id
     * @param reason         deterministic reason
     * @param candidateCount candidate count ({@code > 1})
     * @param invocationForm feature 343: the link's {@code invocationForm} verbatim; null when unlabelled
     * @param targetResolution feature 343: the link's {@code targetResolution} verbatim; null when
     *                       unlabelled
     */
    public record UnpinnedCall(String from, String to, String reason, int candidateCount,
            String invocationForm, String targetResolution) {

        /**
         * Feature 343: back-compat 4-arg constructor (the prior canonical signature) — both facet keys
         * default to {@code null} so every existing positional call site compiles and behaves unchanged.
         */
        public UnpinnedCall(String from, String to, String reason, int candidateCount) {
            this(from, to, reason, candidateCount, null, null);
        }
    }
}
