package io.effective.retrieval.core.runtime.uncertainty;

import java.util.Comparator;
import java.util.List;

/**
 * Feature 167 — the ONE shared {@code uncertainty} block attached to a RESOLVED change-safety response
 * ({@code assemble_fix_context} / {@code impact} / {@code describe_artifact_structure}). ALWAYS PRESENT on
 * a resolved subject (I-2/FR-017); ABSENT only when the subject does not resolve (FR-008). Per-surface
 * field availability differs (C-2): {@code impact} carries the documented SUBSET (counts + reasonSummary,
 * empty lists).
 *
 * <p><b>Invariants</b> (canonical constructor, SOLE constructor — 155 lesson):
 * <ul>
 *   <li>lists copied immutably (null → empty);</li>
 *   <li>{@code omittedCount >= 0};</li>
 *   <li>{@code truncated == (omittedCount > 0)} else {@link IllegalArgumentException};</li>
 *   <li>{@code clean == (heuristicLinkCount==0 && unpinnedCalls.isEmpty() && interfaceDispatchCount==0 &&
 *       !truncated)} else throw (I-4: {@code !truncated} is part of clean);</li>
 *   <li>{@code truncated} ⇒ non-blank {@code followupHandle}; {@code !truncated} ⇒ {@code followupHandle ==
 *       null};</li>
 *   <li>{@code note == null} when {@code clean}.</li>
 * </ul>
 *
 * @param clean                  true iff no HEURISTIC links, no unpinned calls, no interface dispatch
 *                               ambiguity, and not truncated (O-1/FR-005). INFERRED-but-pinned does NOT block
 *                               clean.
 * @param heuristicLinkCount     strict count of {@code Confidence.HEURISTIC} neighborhood/impacted links
 * @param inferredLinkCount      strict count of {@code Confidence.INFERRED} links — CONTEXT only
 * @param heuristicLinks         ordered, capped; EMPTY on {@code impact} (subset, C-2)
 * @param unpinnedCalls          ordered, capped, each link at-most-once (C3); EMPTY on {@code impact}
 * @param interfaceDispatchCount distinct structural single-vs-multi-impl dispatch ambiguity (I-1); 0 on
 *                               {@code impact}
 * @param reasonSummary          impact-only linkType-derived reason summary (sorted-distinct); EMPTY on full
 *                               surfaces
 * @param truncated              {@code == (omittedCount > 0)}
 * @param omittedCount           omitted ENTRIES (heuristicLinks + unpinnedCalls) only, never sub-fields
 * @param followupHandle         deterministic resume handle; non-null IFF {@code truncated}
 * @param note                   deterministic advisory derived from present categories; null when clean
 * @param unpinnedTotal          I-1 (167 remediation): the TRUE total unpinned-call count computed BEFORE
 *                               capping (mirrors 166's true-count + {@code omittedCount} pattern). The
 *                               {@code unpinnedCalls} list is capped/truncation-marked, but the legacy
 *                               {@code FixContextPacket.Uncertainty.unpinnedCallCount} scalar reports THIS
 *                               true total so it never under-reports under truncation. INTERNAL only — NOT a
 *                               served JSON key (the MCP/CLI payload mappers omit it); {@code >= unpinnedCalls
 *                               .size()}.
 * @param byReason               Feature 230 (I1) — count-bearing reason breakdown over the FULL population,
 *                               capped at {@link #MAX_BY_REASON_CAP}.
 * @param byReasonTotal          Feature 230 (O2, post-impl): the TRUE reason-instance population the
 *                               {@code byReason} breakdown tallies (heuristicLinks.size() + unpinnedCalls.size()
 *                               over the FULL pre-cap lists). The collapsed standard-detail {@code count} is
 *                               sourced from THIS so it never under-reports when {@code byReason} is capped;
 *                               invariant {@code byReasonTotal >= sum(byReason.count)}.
 * @param byReasonOmittedCount   Feature 230 (O2, post-impl): DISTINCT reasons omitted by the
 *                               {@link #MAX_BY_REASON_CAP} cap ({@code distinctReasons - byReason.size()}); 0
 *                               unless >20 distinct reasons exist. Mirrors
 *                               {@code coverageSummary.byContainerOmittedCount}.
 */
public record UncertaintyBlock(
        boolean clean,
        int heuristicLinkCount,
        int inferredLinkCount,
        List<UncertaintyLink> heuristicLinks,
        List<UnpinnedCall> unpinnedCalls,
        int interfaceDispatchCount,
        List<String> reasonSummary,
        boolean truncated,
        int omittedCount,
        String followupHandle,
        String note,
        int unpinnedTotal,
        List<ReasonCount> byReason,
        int byReasonTotal,
        int byReasonOmittedCount
) {

    /** Feature 230 — one heuristic-uncertainty reason bucket over the FULL population (count-bearing). */
    public record ReasonCount(String reason, int count) {
    }

    /**
     * Documented cap on the {@code byReason} breakdown list (FR-017). The reason vocabulary is NOT bounded
     * below this cap (unpinned-call reasons embed the per-call candidateCount; the heuristic resolutionStrategy
     * is plugin-extensible), so {@code byReasonOmittedCount} surfaces honest overflow and {@code byReasonTotal}
     * keeps the collapsed count decoupled from the capped {@code sum(byReason.count)}.
     */
    public static final int MAX_BY_REASON_CAP = 20;

    /** Per-list cap on {@code heuristicLinks} (FR-006). */
    public static final int MAX_HEURISTIC_LINKS = 50;

    /** Per-list cap on {@code unpinnedCalls} (FR-006). */
    public static final int MAX_UNPINNED_CALLS = 50;

    /**
     * Defense-in-depth serialized-block byte budget (FR-007). Set BELOW the smaller describe/impact 64 KiB
     * envelope ceiling; trailing entries are trimmed until the block fits and truncation is re-marked.
     */
    public static final int BLOCK_BYTE_BUDGET = 49152;

    /** Deterministic resume-handle prefix (FR-006). */
    public static final String FOLLOWUP_PREFIX = "uncertainty@after=";

    /** {@code heuristicLinks} order: {@code from} asc, then {@code to} asc, then {@code reason} asc (SC-004). */
    public static final Comparator<UncertaintyLink> HEURISTIC_ORDER =
            Comparator.comparing(UncertaintyLink::from)
                    .thenComparing(UncertaintyLink::to)
                    .thenComparing(UncertaintyLink::reason);

    /**
     * {@code unpinnedCalls} order: {@code from} asc, then {@code to} asc, then {@code candidateCount} desc
     * (more-ambiguous first), then {@code reason} asc tie-break (SC-004). Each link is keyed once (C3) so the
     * order is total.
     */
    public static final Comparator<UnpinnedCall> UNPINNED_ORDER =
            Comparator.comparing(UnpinnedCall::from)
                    .thenComparing(UnpinnedCall::to)
                    .thenComparing(Comparator.comparingInt(UnpinnedCall::candidateCount).reversed())
                    .thenComparing(UnpinnedCall::reason);

    public UncertaintyBlock {
        heuristicLinks = heuristicLinks == null ? List.of() : List.copyOf(heuristicLinks);
        unpinnedCalls = unpinnedCalls == null ? List.of() : List.copyOf(unpinnedCalls);
        reasonSummary = reasonSummary == null ? List.of() : List.copyOf(reasonSummary);
        byReason = byReason == null ? List.of() : List.copyOf(byReason);
        if (heuristicLinkCount < 0 || inferredLinkCount < 0 || interfaceDispatchCount < 0) {
            throw new IllegalArgumentException("counts must be >= 0");
        }
        // Feature 230 (O2, post-impl): the collapsed-count honesty invariant. The byReason list is capped at
        // MAX_BY_REASON, but the reason vocabulary is NOT bounded < 20 (the unpinned-call reason embeds the
        // per-call candidateCount; the heuristic resolutionStrategy is plugin-extensible). byReasonTotal is the
        // TRUE reason-instance population (over the FULL pre-cap lists) and MUST be >= sum(byReason.count), so
        // the collapsed count never under-reports under a byReason cap; byReasonOmittedCount is the omitted
        // distinct-reason count (>= 0).
        if (byReasonTotal < 0 || byReasonOmittedCount < 0) {
            throw new IllegalArgumentException("byReasonTotal and byReasonOmittedCount must be >= 0");
        }
        int byReasonSum = 0;
        for (ReasonCount rc : byReason) {
            byReasonSum += rc.count();
        }
        if (byReasonTotal < byReasonSum) {
            throw new IllegalArgumentException(
                    "byReasonTotal (" + byReasonTotal + ") must be >= sum(byReason.count) (" + byReasonSum + ")");
        }
        if (byReasonOmittedCount > 0 && byReason.size() != MAX_BY_REASON_CAP) {
            throw new IllegalArgumentException(
                    "byReasonOmittedCount > 0 requires a byReason list capped at MAX_BY_REASON ("
                            + MAX_BY_REASON_CAP + "); was " + byReason.size());
        }
        if (omittedCount < 0) {
            throw new IllegalArgumentException("omittedCount must be >= 0");
        }
        if (truncated != (omittedCount > 0)) {
            throw new IllegalArgumentException("truncated must equal (omittedCount > 0)");
        }
        boolean expectedClean = heuristicLinkCount == 0
                && unpinnedCalls.isEmpty()
                && interfaceDispatchCount == 0
                && !truncated;
        if (clean != expectedClean) {
            throw new IllegalArgumentException(
                    "clean must equal (heuristicLinkCount==0 && unpinnedCalls.isEmpty() && "
                            + "interfaceDispatchCount==0 && !truncated); was " + clean
                            + " but expected " + expectedClean);
        }
        if (truncated && (followupHandle == null || followupHandle.isBlank())) {
            throw new IllegalArgumentException("a truncated block requires a non-blank followupHandle");
        }
        if (!truncated && followupHandle != null) {
            throw new IllegalArgumentException("a non-truncated block must have a null followupHandle");
        }
        if (clean && note != null) {
            throw new IllegalArgumentException("a clean block must have a null note");
        }
        // I-1 (167 remediation): the TRUE total can never be below the (capped) enumerated list size.
        if (unpinnedTotal < unpinnedCalls.size()) {
            throw new IllegalArgumentException(
                    "unpinnedTotal (" + unpinnedTotal + ") must be >= the capped unpinnedCalls size ("
                            + unpinnedCalls.size() + ")");
        }
    }

    /**
     * Feature 230 — back-compat 12-arg constructor (no {@code byReason}); the additive fields default to an
     * empty list / zero. Preserves existing positional construction at call sites that do not compute the
     * breakdown (e.g. the impact subset).
     */
    public UncertaintyBlock(boolean clean, int heuristicLinkCount, int inferredLinkCount,
            List<UncertaintyLink> heuristicLinks, List<UnpinnedCall> unpinnedCalls, int interfaceDispatchCount,
            List<String> reasonSummary, boolean truncated, int omittedCount, String followupHandle, String note,
            int unpinnedTotal) {
        this(clean, heuristicLinkCount, inferredLinkCount, heuristicLinks, unpinnedCalls, interfaceDispatchCount,
                reasonSummary, truncated, omittedCount, followupHandle, note, unpinnedTotal, List.of(), 0, 0);
    }

    /**
     * Feature 230 — back-compat 13-arg constructor (carries {@code byReason} but not the post-impl honesty
     * scalars); {@code byReasonTotal} defaults to {@code sum(byReason.count)} and {@code byReasonOmittedCount}
     * to 0, preserving the count==sum behavior for callers that do not over-cap the breakdown.
     */
    public UncertaintyBlock(boolean clean, int heuristicLinkCount, int inferredLinkCount,
            List<UncertaintyLink> heuristicLinks, List<UnpinnedCall> unpinnedCalls, int interfaceDispatchCount,
            List<String> reasonSummary, boolean truncated, int omittedCount, String followupHandle, String note,
            int unpinnedTotal, List<ReasonCount> byReason) {
        this(clean, heuristicLinkCount, inferredLinkCount, heuristicLinks, unpinnedCalls, interfaceDispatchCount,
                reasonSummary, truncated, omittedCount, followupHandle, note, unpinnedTotal, byReason,
                sumOf(byReason), 0);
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

    /** A clean, present block (no doubt): all-zero/empty, {@code clean:true}, no followup, no note. */
    public static UncertaintyBlock cleanBlock() {
        return new UncertaintyBlock(true, 0, 0, List.of(), List.of(), 0, List.of(), false, 0, null, null, 0,
                List.of(), 0, 0);
    }
}
