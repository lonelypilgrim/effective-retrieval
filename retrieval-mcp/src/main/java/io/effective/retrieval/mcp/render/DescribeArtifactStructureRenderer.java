package io.effective.retrieval.mcp.render;

import io.effective.retrieval.core.api.model.DetailLevel;
import io.effective.retrieval.core.api.model.structure.ArtifactStructure;
import io.effective.retrieval.core.api.model.structure.RelationshipSummary;
import io.effective.retrieval.core.api.model.structure.StructureRelationship;
import io.effective.retrieval.core.api.model.structure.StructureSection;
import io.effective.retrieval.core.api.model.structure.StructureSectionItem;
import io.effective.retrieval.core.api.model.structure.StructureTruncation;

/**
 * Feature 053/058: renders an {@link ArtifactStructure} as markdown or plain
 * text for MCP/CLI {@code responseFormat} dispatch. JSON mode returns the raw
 * envelope; this renderer is used only for {@code markdown}/{@code plain}.
 */
public final class DescribeArtifactStructureRenderer {

    private final ResponseFormat format;

    public DescribeArtifactStructureRenderer(ResponseFormat format) {
        this.format = format == null ? ResponseFormat.MARKDOWN : format;
    }

    /** Feature 230 — back-compat 1-arg render at the default STANDARD detail (collapsed uncertainty). */
    public String render(ArtifactStructure structure) {
        return render(structure, DetailLevel.STANDARD);
    }

    /**
     * Feature 230 (RC-003 parity) — render honoring {@code detailLevel}: at FULL the enumerated uncertainty;
     * at STANDARD (default; SUMMARY maps here) the COLLAPSED {@code {count, byReason}} form. Clean → unchanged.
     */
    public String render(ArtifactStructure structure, DetailLevel detailLevel) {
        StringBuilder out = new StringBuilder();
        if (structure.artifact() == null) {
            out.append(label("Artifact", "🔍")).append(": <not found>\n");
        } else {
            out.append(label("Artifact", "📦")).append(": ").append(structure.artifact().id())
                    .append(" (").append(structure.artifact().kind()).append(")\n");
        }
        out.append("Generation: ").append(structure.generation())
                .append("  Confidence: ").append(structure.responseConfidence()).append('\n');

        for (StructureSection section : structure.sections()) {
            out.append('\n').append(label("Section", "§")).append(' ').append(section.title())
                    .append(" (").append(section.name()).append(")\n");
            for (StructureSectionItem item : section.items()) {
                out.append("  - ").append(item.label()).append(" [").append(item.kind()).append(']');
                if (item.value() != null) {
                    out.append(" = ").append(item.value());
                }
                if (item.line() != null) {
                    out.append(" :").append(item.line());
                }
                out.append('\n');
            }
            if (section.truncation() != null) {
                out.append("  ").append(truncationLine(section.truncation()));
            }
        }

        if (!structure.relationships().isEmpty()) {
            out.append('\n').append(label("Relationships", "🔗")).append(":\n");
            for (StructureRelationship rel : structure.relationships()) {
                out.append("  - ").append(rel.direction()).append(' ').append(rel.type()).append(" → ")
                        .append(rel.neighborId());
                if (rel.neighborName() != null) {
                    out.append(" (").append(rel.neighborName()).append(')');
                }
                out.append('\n');
            }
        }

        for (StructureTruncation truncation : structure.truncation()) {
            out.append(truncationLine(truncation));
        }

        if (!structure.diagnostics().isEmpty()) {
            out.append('\n').append(label("Diagnostics", "⚠️")).append(":\n");
            structure.diagnostics().forEach(diagnostic ->
                    out.append("  - ").append(diagnostic.code()).append(": ").append(diagnostic.message()).append('\n'));
        }

        // Feature 166 (FR-014/FR-017): the negativeConstraints block — rendered ONLY on a resolved subject
        // (the view is null on the not-found path) so the human surface mirrors the MCP/CLI JSON payload.
        renderNegativeConstraints(out, structure.negativeConstraints());
        // Feature 230 (FR-018): the additive relationshipSummary — rendered ONLY when present (non-empty set).
        renderRelationshipSummary(out, structure.relationshipSummary());
        // Feature 167/230 (FR-012/FR-014): the uncertainty block, detailLevel-governed — rendered ONLY on a
        // resolved subject (view null on not-found). Collapsed at STANDARD, enumerated at FULL.
        renderUncertainty(out, structure.uncertainty(), detailLevel);
        return out.toString();
    }

    private void renderRelationshipSummary(StringBuilder out, RelationshipSummary summary) {
        if (summary == null) {
            return;
        }
        out.append('\n').append(label("RelationshipSummary", "📊")).append(": total=")
                .append(summary.total()).append('\n');
        for (RelationshipSummary.KindCount kc : summary.byKind()) {
            out.append("  - ").append(kc.kind()).append(": ").append(kc.count()).append('\n');
        }
    }

    private void renderUncertainty(StringBuilder out,
            io.effective.retrieval.core.api.model.structure.UncertaintyView view, DetailLevel detailLevel) {
        if (view == null) {
            return;
        }
        out.append('\n').append(label("Uncertainty", "❓")).append(':');
        if (view.clean()) {
            out.append(" clean (no actionable doubt)\n");
            return;
        }
        // Feature 230: COLLAPSED at STANDARD (default; SUMMARY maps here) — {count, byReason} only. O2
        // (post-impl): count is the TRUE population (byReasonTotal), decoupled from the capped byReason sum so
        // it never under-reports when >20 distinct reasons force the cap; surface honest cap overflow.
        if (detailLevel != DetailLevel.FULL) {
            out.append(" count=").append(view.byReasonTotal());
            if (view.byReasonOmittedCount() > 0) {
                out.append(" [").append(view.byReasonOmittedCount()).append(" reasons omitted]");
            }
            out.append('\n');
            for (var rc : view.byReason()) {
                out.append("  - ").append(rc.reason()).append(": ").append(rc.count()).append('\n');
            }
            return;
        }
        out.append(view.truncated() ? " [truncated, " + view.omittedCount() + " omitted]\n" : "\n");
        out.append("  counts: heuristic=").append(view.heuristicLinkCount())
                .append(", inferred=").append(view.inferredLinkCount())
                .append(", interfaceDispatch=").append(view.interfaceDispatchCount()).append('\n');
        for (var link : view.heuristicLinks()) {
            out.append("  - heuristic: ").append(link.from()).append(" -> ").append(link.to())
                    .append("  (").append(link.reason()).append(")\n");
        }
        for (var call : view.unpinnedCalls()) {
            out.append("  - unpinned: ").append(call.from()).append(" -> ").append(call.to())
                    .append("  (").append(call.reason()).append(")\n");
        }
        if (view.followupHandle() != null) {
            out.append("  followup: ").append(view.followupHandle()).append('\n');
        }
        if (view.note() != null) {
            out.append("  note: ").append(view.note()).append('\n');
        }
    }

    private void renderNegativeConstraints(StringBuilder out,
            io.effective.retrieval.core.api.model.structure.NegativeConstraintsView block) {
        if (block == null) {
            return;
        }
        out.append('\n').append(label("NegativeConstraints", "🚫")).append(':');
        if (block.clean()) {
            out.append(" clean (no hazards)\n");
            return;
        }
        out.append(block.truncated() ? " [truncated, " + block.omittedCount() + " omitted]\n" : "\n");
        for (var constraint : block.constraints()) {
            out.append("  - ").append(constraint.code()).append(" [").append(constraint.severity())
                    .append(", ").append(constraint.confidence()).append("]: ")
                    .append(constraint.reason()).append('\n');
            for (var evidence : constraint.evidence()) {
                out.append("      ").append(evidence.type()).append(' ').append(evidence.id());
                if (evidence.file() != null) {
                    out.append("  ").append(evidence.file());
                    if (evidence.line() != null) {
                        out.append(':').append(evidence.line());
                    }
                }
                out.append('\n');
            }
        }
        if (block.followupHandle() != null) {
            out.append("  followup: ").append(block.followupHandle()).append('\n');
        }
    }

    private String truncationLine(StructureTruncation truncation) {
        return "truncated[" + truncation.scope() + "]: returned=" + truncation.returned()
                + " omitted=" + truncation.omitted() + " (limit " + truncation.limit() + ")\n";
    }

    private String label(String text, String emoji) {
        return format == ResponseFormat.PLAIN ? "[" + text + "]" : emoji + " " + text;
    }
}
