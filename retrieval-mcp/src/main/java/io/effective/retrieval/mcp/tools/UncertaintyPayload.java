package io.effective.retrieval.mcp.tools;

import io.effective.retrieval.core.api.model.structure.UncertaintyView;
import io.effective.retrieval.core.runtime.uncertainty.UncertaintyBlock;
import io.effective.retrieval.core.runtime.uncertainty.UncertaintyLink;
import io.effective.retrieval.core.runtime.uncertainty.UnpinnedCall;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Feature 167 (FR-014) — the ONE shared {@code uncertainty} JSON payload mapping, emitted by the MCP tools
 * ({@code assemble_fix_context}, {@code impact}, {@code describe_artifact_structure}). Returns {@code null}
 * when the block/view is absent (a non-resolving subject), so the caller OMITS the field (FR-008). The CLI
 * renders the same data via {@code UncertaintyRenderer} (per-surface served goldens guard each format; the two
 * are NOT byte-identical — C-1).
 *
 * <p>Full surfaces emit {@code heuristicLinks}/{@code unpinnedCalls}/{@code interfaceDispatchCount}; the impact
 * SUBSET emits {@code reasonSummary} and OMITS those keys (C-2). The shape is driven by which fields the
 * block/view actually carries (empty list / 0 → omitted on the subset).
 */
public final class UncertaintyPayload {

    private UncertaintyPayload() {
    }

    /** Map the runtime FULL block to its JSON payload (full-surface keys), or {@code null} when absent. */
    public static Map<String, Object> toPayload(UncertaintyBlock block) {
        if (block == null) {
            return null;
        }
        List<Map<String, Object>> heuristicLinks = new ArrayList<>();
        for (UncertaintyLink link : block.heuristicLinks()) {
            heuristicLinks.add(heuristicLinkMap(link.from(), link.to(), link.reason()));
        }
        List<Map<String, Object>> unpinnedCalls = new ArrayList<>();
        for (UnpinnedCall call : block.unpinnedCalls()) {
            unpinnedCalls.add(unpinnedCallMap(call.from(), call.to(), call.reason(), call.candidateCount()));
        }
        return full(block.clean(), block.heuristicLinkCount(), block.inferredLinkCount(), heuristicLinks,
                unpinnedCalls, block.interfaceDispatchCount(), block.truncated(),
                block.omittedCount(), block.followupHandle(), block.note());
    }

    /** Map the core-api view (FULL surface: describe) through the SAME shape, or {@code null} when absent. */
    public static Map<String, Object> toPayload(UncertaintyView view) {
        if (view == null) {
            return null;
        }
        List<Map<String, Object>> heuristicLinks = new ArrayList<>();
        for (UncertaintyView.Link link : view.heuristicLinks()) {
            heuristicLinks.add(heuristicLinkMap(link.from(), link.to(), link.reason()));
        }
        List<Map<String, Object>> unpinnedCalls = new ArrayList<>();
        for (UncertaintyView.UnpinnedCall call : view.unpinnedCalls()) {
            unpinnedCalls.add(unpinnedCallMap(call.from(), call.to(), call.reason(), call.candidateCount()));
        }
        return full(view.clean(), view.heuristicLinkCount(), view.inferredLinkCount(), heuristicLinks,
                unpinnedCalls, view.interfaceDispatchCount(), view.truncated(), view.omittedCount(),
                view.followupHandle(), view.note());
    }

    /**
     * Feature 230 (FR-012 / C2; O2 post-impl) — the COLLAPSED standard-detail structure shape
     * {@code {count, byReason}} for {@code describe_artifact_structure} at {@code detailLevel=standard}. The
     * {@code count} is sourced from {@link UncertaintyView#byReasonTotal()} (the TRUE reason-instance
     * population over the FULL pre-cap lists), NOT from the capped {@code byReason} sum: the reason vocabulary
     * is NOT bounded below the top-20 cap (unpinned-call reasons embed the per-call candidateCount; the
     * heuristic resolutionStrategy is plugin-extensible), so {@code sum(byReason.count)} would UNDER-report when
     * >20 distinct reasons exist. {@code byReason} stays the top-20 breakdown and an honest
     * {@code byReasonOmittedCount} is emitted ONLY when the cap dropped distinct reasons (mirroring
     * {@code coverageSummary.byContainerOmittedCount}). Invariant: {@code count >= sum(byReason.count)}.
     * Returns {@code null} when the view is absent OR clean (clean → the caller emits the existing clean shape,
     * so NO collapsed block is injected — FR-014 canonical-parity).
     */
    public static Map<String, Object> toStructureStandardPayload(UncertaintyView view) {
        if (view == null || view.clean()) {
            return null;
        }
        List<Map<String, Object>> byReason = new ArrayList<>();
        for (UncertaintyView.ReasonCount rc : view.byReason()) {
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("reason", rc.reason());
            r.put("count", rc.count());
            byReason.add(r);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("count", view.byReasonTotal());
        out.put("byReason", byReason);
        if (view.byReasonOmittedCount() > 0) {
            out.put("byReasonOmittedCount", view.byReasonOmittedCount());
        }
        return out;
    }

    /**
     * Map the impact SUBSET view to its JSON payload (C-2): {@code reasonSummary} + counts, NO
     * {@code heuristicLinks}/{@code unpinnedCalls}/{@code interfaceDispatchCount} keys (even when clean).
     * Returns {@code null} when the view is absent.
     */
    public static Map<String, Object> toImpactPayload(UncertaintyView view) {
        if (view == null) {
            return null;
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("clean", view.clean());
        out.put("heuristicLinkCount", view.heuristicLinkCount());
        out.put("inferredLinkCount", view.inferredLinkCount());
        out.put("reasonSummary", view.reasonSummary());
        out.put("truncated", view.truncated());
        out.put("omittedCount", view.omittedCount());
        out.put("followupHandle", view.followupHandle());
        out.put("note", view.note());
        return out;
    }

    /** The full-surface payload shape (key order): enumerated lists + interfaceDispatchCount, no reasonSummary. */
    private static Map<String, Object> full(boolean clean, int heuristicLinkCount, int inferredLinkCount,
            List<Map<String, Object>> heuristicLinks, List<Map<String, Object>> unpinnedCalls,
            int interfaceDispatchCount, boolean truncated, int omittedCount, String followupHandle, String note) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("clean", clean);
        out.put("heuristicLinkCount", heuristicLinkCount);
        out.put("inferredLinkCount", inferredLinkCount);
        out.put("heuristicLinks", heuristicLinks);
        out.put("unpinnedCalls", unpinnedCalls);
        out.put("interfaceDispatchCount", interfaceDispatchCount);
        out.put("truncated", truncated);
        out.put("omittedCount", omittedCount);
        out.put("followupHandle", followupHandle);
        out.put("note", note);
        return out;
    }

    private static Map<String, Object> heuristicLinkMap(String from, String to, String reason) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("from", from);
        m.put("to", to);
        m.put("reason", reason);
        return m;
    }

    private static Map<String, Object> unpinnedCallMap(String from, String to, String reason, int candidateCount) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("from", from);
        m.put("to", to);
        m.put("reason", reason);
        m.put("candidateCount", candidateCount);
        return m;
    }
}
