package io.effective.retrieval.cli.commands;

import io.effective.retrieval.core.runtime.negative.ConstraintEvidence;
import io.effective.retrieval.core.runtime.negative.NegativeConstraint;
import io.effective.retrieval.core.runtime.negative.NegativeConstraintsBlock;

/**
 * Feature 166 (FR-014) — the ONE shared CLI renderer for the {@code negativeConstraints} block, used by BOTH
 * the {@code fix-context} and {@code describe-structure} commands so the CLI mirrors the MCP payload
 * (NegativeConstraintsPayload) for parity (SC-003). Renders nothing when the block is absent (FR-017).
 */
final class NegativeConstraintsRenderer {

    private NegativeConstraintsRenderer() {
    }

    static void render(StringBuilder out, NegativeConstraintsBlock block) {
        if (block == null) {
            return;
        }
        out.append("  negativeConstraints");
        if (block.clean()) {
            out.append(" (clean - no hazards):\n");
            return;
        }
        out.append(block.truncated() ? " [truncated, " + block.omittedCount() + " omitted]:\n" : ":\n");
        for (NegativeConstraint constraint : block.constraints()) {
            out.append("      ").append(constraint.code())
                    .append(" [").append(constraint.severity()).append(", ")
                    .append(constraint.confidence()).append("]\n");
            out.append("        reason: ").append(constraint.reason()).append('\n');
            for (ConstraintEvidence evidence : constraint.evidence()) {
                out.append("        - ").append(evidence.type()).append(' ').append(evidence.id());
                if (evidence.file() != null) {
                    out.append("  ").append(evidence.file());
                    if (evidence.line() != null) {
                        out.append(':').append(evidence.line());
                    }
                }
                if (evidence.detail() != null) {
                    out.append("  (").append(evidence.detail()).append(')');
                }
                out.append('\n');
            }
            if (constraint.evidenceTruncated()) {
                out.append("        (").append(constraint.evidenceOmittedCount())
                        .append(" more evidence omitted)\n");
            }
        }
        if (block.followupHandle() != null) {
            out.append("      followup: ").append(block.followupHandle()).append('\n');
        }
        if (!block.configWarnings().isEmpty()) {
            out.append("      configWarnings: ").append(block.configWarnings()).append('\n');
        }
    }
}
