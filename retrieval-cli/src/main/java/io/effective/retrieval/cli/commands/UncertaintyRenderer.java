package io.effective.retrieval.cli.commands;

import io.effective.retrieval.core.api.model.structure.UncertaintyView;
import io.effective.retrieval.core.runtime.uncertainty.UncertaintyBlock;
import io.effective.retrieval.core.runtime.uncertainty.UncertaintyLink;
import io.effective.retrieval.core.runtime.uncertainty.UnpinnedCall;

/**
 * Feature 167 (FR-014) — the ONE shared CLI renderer for the {@code uncertainty} block, used by the
 * {@code fix-context}, {@code impact}, and {@code describe} commands so the CLI mirrors the MCP payload
 * (UncertaintyPayload) for parity (per-surface served goldens; the two formats are NOT byte-identical, C-1).
 * Renders nothing when the block is absent (FR-008).
 */
final class UncertaintyRenderer {

    private UncertaintyRenderer() {
    }

    /** Render the FULL block (fix-context surface). */
    static void render(StringBuilder out, UncertaintyBlock block) {
        if (block == null) {
            return;
        }
        header(out, block.clean(), block.truncated(), block.omittedCount());
        if (block.clean()) {
            return;
        }
        out.append("    counts: heuristic=").append(block.heuristicLinkCount())
                .append(", inferred=").append(block.inferredLinkCount())
                .append(", interfaceDispatch=").append(block.interfaceDispatchCount()).append('\n');
        for (UncertaintyLink link : block.heuristicLinks()) {
            out.append("    heuristic: ").append(link.from()).append(" -> ").append(link.to())
                    .append("  (").append(link.reason()).append(")\n");
        }
        for (UnpinnedCall call : block.unpinnedCalls()) {
            out.append("    unpinned: ").append(call.from()).append(" -> ").append(call.to())
                    .append("  (").append(call.reason()).append(")\n");
        }
        footer(out, block.followupHandle(), block.note());
    }

    /** Render the FULL view (describe surface). */
    static void render(StringBuilder out, UncertaintyView view) {
        if (view == null) {
            return;
        }
        header(out, view.clean(), view.truncated(), view.omittedCount());
        if (view.clean()) {
            return;
        }
        out.append("    counts: heuristic=").append(view.heuristicLinkCount())
                .append(", inferred=").append(view.inferredLinkCount())
                .append(", interfaceDispatch=").append(view.interfaceDispatchCount()).append('\n');
        for (UncertaintyView.Link link : view.heuristicLinks()) {
            out.append("    heuristic: ").append(link.from()).append(" -> ").append(link.to())
                    .append("  (").append(link.reason()).append(")\n");
        }
        for (UncertaintyView.UnpinnedCall call : view.unpinnedCalls()) {
            out.append("    unpinned: ").append(call.from()).append(" -> ").append(call.to())
                    .append("  (").append(call.reason()).append(")\n");
        }
        footer(out, view.followupHandle(), view.note());
    }

    /** Render the impact SUBSET view (counts + reasonSummary). */
    static void renderImpact(StringBuilder out, UncertaintyView view) {
        if (view == null) {
            return;
        }
        header(out, view.clean(), view.truncated(), view.omittedCount());
        if (view.clean()) {
            return;
        }
        out.append("    counts: heuristic=").append(view.heuristicLinkCount())
                .append(", inferred=").append(view.inferredLinkCount()).append('\n');
        out.append("    reasonSummary: ").append(view.reasonSummary()).append('\n');
        footer(out, view.followupHandle(), view.note());
    }

    private static void header(StringBuilder out, boolean clean, boolean truncated, int omittedCount) {
        out.append("  uncertainty");
        if (clean) {
            out.append(" (clean - no actionable doubt):\n");
            return;
        }
        out.append(truncated ? " [truncated, " + omittedCount + " omitted]:\n" : ":\n");
    }

    private static void footer(StringBuilder out, String followupHandle, String note) {
        if (followupHandle != null) {
            out.append("    followup: ").append(followupHandle).append('\n');
        }
        if (note != null) {
            out.append("    note: ").append(note).append('\n');
        }
    }
}
