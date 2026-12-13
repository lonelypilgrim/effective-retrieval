package io.effective.retrieval.cli.commands;

import io.effective.retrieval.core.runtime.context.FollowUpHint;
import io.effective.retrieval.core.runtime.context.RankedResource;
import io.effective.retrieval.core.runtime.context.RelatedContextResponse;
import io.effective.retrieval.core.runtime.context.RelationshipPath;

/**
 * Feature 180: the {@code related-context} CLI command — ONE deterministic, LLM-free call that turns a
 * prompt + optional seed ids into a bounded, ranked, evidence-backed context packet. Calls the SHARED
 * {@code RelatedContextAssembler} service path (the same path the MCP {@code assemble_related_context} tool
 * uses, constitution V); {@code --format json} emits the identical {@link RelatedContextResponse}.
 */
public record RelatedContextCommand() {

    public static String usageLine() {
        return "  related-context <prompt> [--seed <id>]... [--intent understand|modify] "
                + "[--max-artifacts N] [--max-links N] [--max-paths N] [--project-root <dir>] [--format text|json]\n"
                + "      Assemble ONE bounded, ranked, evidence-backed context packet (related resources, "
                + "relationship paths, follow-up handles) for a prompt or seed artifact. Deterministic, no-LLM.";
    }

    public String render(RelatedContextResponse r) {
        StringBuilder out = new StringBuilder();
        out.append("related-context (intent=").append(r.interpretedIntent())
                .append(", confidence=").append(r.intentConfidence()).append("):\n");
        out.append("  ").append(r.summary().deterministic()).append('\n');
        out.append("  resources (").append(r.rankedResources().size()).append("):\n");
        for (RankedResource res : r.rankedResources()) {
            out.append("    #").append(res.rank()).append(' ').append(res.artifactId())
                    .append(" [").append(res.scoreBand()).append(", score=").append(res.score()).append("]\n");
            for (String why : res.whyRelated()) {
                out.append("        why: ").append(why).append('\n');
            }
            if (res.changeSurface() != null) {
                out.append("        changeSurface: (embedded fix-context packet)\n");
            }
        }
        out.append("  relationshipPaths (").append(r.relationshipPaths().size()).append("):\n");
        for (RelationshipPath p : r.relationshipPaths()) {
            out.append("    ").append(p.sourceId()).append(" → ").append(p.targetId())
                    .append(" (").append(p.pathLength()).append(" hop, ").append(p.reason()).append(")\n");
        }
        out.append("  followUpHints (").append(r.followUpHints().size()).append("):\n");
        for (FollowUpHint h : r.followUpHints()) {
            out.append("    ").append(h.tool()).append(' ').append(h.arguments()).append('\n');
        }
        if (!r.omitted().isEmpty()) {
            out.append("  omitted: resources=").append(r.omitted().resources())
                    .append(" paths=").append(r.omitted().paths())
                    .append(" evidence=").append(r.omitted().evidence())
                    .append(" (").append(r.omitted().reason()).append(")\n");
        }
        if (!r.uncertainty().isEmpty()) {
            out.append("  uncertainty: ").append(r.uncertainty().size()).append(" note(s)\n");
        }
        return out.toString();
    }
}
