package io.effective.retrieval.mcp.render;

import io.effective.retrieval.core.runtime.context.EvidenceRecord;
import io.effective.retrieval.core.runtime.explain.ProofHop;
import io.effective.retrieval.core.runtime.explain.ProofPath;
import io.effective.retrieval.core.runtime.explain.ProofTrace;
import io.effective.retrieval.core.runtime.explain.WhyNot;

/**
 * Feature 182 — text/markdown render of the {@code explain_related} proof trace and honest why-not.
 * REPLACES {@code ExplainFlowRenderer}; the forward-flow ({@code FlowExplanationResult}) case is rendered
 * by reusing {@link ExplainFlowRenderer} at the dispatch layer.
 */
public final class ExplainRelatedRenderer {

    private final ResponseFormat format;

    public ExplainRelatedRenderer(ResponseFormat format) {
        this.format = format == null ? ResponseFormat.MARKDOWN : format;
    }

    public String render(ProofTrace trace) {
        if (trace == null) {
            return "";
        }
        boolean summary = "summary".equals(trace.style());
        StringBuilder out = new StringBuilder();
        out.append("# explain_related — ").append(trace.from()).append(' ').append(arrow()).append(' ')
                .append(trace.to() == null ? "(forward)" : trace.to());
        out.append(" — freshness=").append(trace.freshness());
        out.append(" — ").append(trace.paths().size()).append(" path(s)\n\n");

        if (trace.whyNot() != null) {
            WhyNot w = trace.whyNot();
            out.append(emoji("🔴", "[NONE]")).append(" why-not: ").append(w.reason()).append('\n');
            out.append("- ").append(w.message()).append('\n');
            out.append("- searchedDepth=").append(w.searchedDepth());
            if (w.budgetExhausted() != null) {
                out.append(" budgetExhausted=").append(w.budgetExhausted());
            }
            out.append("\n\n");
            return out.toString();
        }

        int pathIndex = 0;
        for (ProofPath path : trace.paths()) {
            pathIndex++;
            out.append("## Path ").append(pathIndex).append(": ").append(path.aggregateBand())
                    .append(" (").append(path.pathLength()).append(" hop(s), weight=")
                    .append(String.format(java.util.Locale.ROOT, "%.2f", path.confidenceWeight())).append(")\n");
            for (ProofHop hop : path.hops()) {
                out.append("- ").append(hop.sourceId()).append(' ')
                        .append(hop.reversed() ? reversedArrow() : arrow()).append(" [")
                        .append(hop.linkType()).append('/').append(hop.confidence()).append("] ")
                        .append(hop.targetId());
                if (hop.registryMiss()) {
                    out.append(" (registry-miss)");
                } else if (hop.edgeTypeDescription() != null && !hop.edgeTypeDescription().isBlank()) {
                    out.append(" — ").append(hop.edgeTypeDescription());
                }
                // Feature 343 (FR-008): echo the calls-facet labels on the rendered hop too — the CLI
                // reads this renderer, and a carrier that reached only the MCP JSON would leave the CLI
                // blind to the same fact. Appended only when present, so non-`calls` and pre-343
                // unlabelled hops render byte-identically.
                if (hop.invocationForm() != null || hop.targetResolution() != null) {
                    out.append(" {");
                    if (hop.invocationForm() != null) {
                        out.append("invocationForm=").append(hop.invocationForm());
                    }
                    if (hop.targetResolution() != null) {
                        if (hop.invocationForm() != null) {
                            out.append(", ");
                        }
                        out.append("targetResolution=").append(hop.targetResolution());
                    }
                    out.append('}');
                }
                if (!summary && !hop.evidenceRefs().isEmpty()) {
                    out.append(" [").append(String.join(",", hop.evidenceRefs())).append(']');
                }
                out.append('\n');
            }
            out.append('\n');
        }

        if (!summary && !trace.evidencePacket().isEmpty()) {
            out.append("## Evidence (").append(trace.evidencePacket().size()).append(")\n");
            for (EvidenceRecord rec : trace.evidencePacket()) {
                out.append("- ").append(rec.id()).append(": ");
                if (rec.sourcePath() != null) {
                    out.append(rec.sourcePath());
                    if (rec.lineStart() != null) {
                        out.append(':').append(rec.lineStart());
                        if (rec.lineEnd() != null && !rec.lineEnd().equals(rec.lineStart())) {
                            out.append('-').append(rec.lineEnd());
                        }
                    }
                } else {
                    out.append("(no source location)");
                }
                // Feature 338 (FR-013): the same distinction the JSON carries. When the producer
                // stated nothing, print nothing extra — the reader should not be able to tell a
                // silent producer from one that claimed file-level locality by the shape of the
                // line alone, because those are different statements.
                out.append(" [").append(rec.producer()).append(", ").append(rec.confidence());
                if (rec.precision() != null) {
                    out.append(", ").append(rec.precision());
                }
                out.append("]\n");
            }
            out.append('\n');
        }

        if (!trace.diagnostics().isEmpty()) {
            out.append("## Diagnostics\n");
            for (String d : trace.diagnostics()) {
                out.append("- ").append(d).append('\n');
            }
            out.append('\n');
        }
        return out.toString();
    }

    private String arrow() {
        return format == ResponseFormat.PLAIN ? "->" : "→";
    }

    /** Feature 530 (FR-008): a hop crossed against its link points back at the link's source. */
    private String reversedArrow() {
        return format == ResponseFormat.PLAIN ? "<-" : "←";
    }

    private String emoji(String emoji, String ascii) {
        return format == ResponseFormat.PLAIN ? ascii : emoji;
    }
}
