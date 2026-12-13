package io.effective.retrieval.cli.commands;

import io.effective.retrieval.core.runtime.fixcontext.packing.PackingEvidence;

/**
 * Feature 156 (FR-014) — the shared CLI renderer for a {@link PackingEvidence} block, used by the
 * {@code fix-context}, {@code test-coverage}, and {@code recommend-tests} commands so all three render the
 * SAME field set as the MCP {@code packingEvidence} payload (constitution V parity). {@code minKeptScore}/
 * {@code maxDroppedScore} are OMITTED when null (degenerate {@code "none"} basis), exactly as the MCP payload
 * omits them.
 */
final class PackingEvidenceRenderer {

    private PackingEvidenceRenderer() {
    }

    static void render(StringBuilder out, String label, PackingEvidence ev) {
        if (ev == null) {
            return;
        }
        out.append(label).append(": scoreBasis=").append(ev.scoreBasis())
                .append(", kept=").append(ev.kept())
                .append(", dropped=").append(ev.dropped());
        if (ev.minKeptScore() != null) {
            out.append(", minKeptScore=").append(ev.minKeptScore());
        }
        if (ev.maxDroppedScore() != null) {
            out.append(", maxDroppedScore=").append(ev.maxDroppedScore());
        }
        out.append(", byteTrimmed=").append(ev.byteTrimmed())
                .append(", weights=").append(ev.weights())
                .append(", configWarnings=").append(ev.configWarnings()).append('\n');
        for (PackingEvidence.Dropped d : ev.topDropped()) {
            out.append("      topDropped: id=").append(d.id()).append(", score=").append(d.score()).append('\n');
        }
    }
}
