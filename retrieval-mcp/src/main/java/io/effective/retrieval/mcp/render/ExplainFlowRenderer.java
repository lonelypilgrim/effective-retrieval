package io.effective.retrieval.mcp.render;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.FlowDataStore;
import io.effective.retrieval.core.api.model.FlowExplanationResult;
import io.effective.retrieval.core.api.model.FlowStep;

/**
 * Feature 053 D7: renders {@link FlowExplanationResult} to markdown or
 * plain text. Each FlowStep is rendered with its hop distance, linking
 * arrow, confidence weight, and architectural role.
 */
public final class ExplainFlowRenderer {

    private final ResponseFormat format;

    public ExplainFlowRenderer(ResponseFormat format) {
        this.format = format == null ? ResponseFormat.MARKDOWN : format;
    }

    public String render(FlowExplanationResult result) {
        if (result == null) return "";
        StringBuilder out = new StringBuilder();
        out.append("# explain_flow — entry=").append(result.entryArtifactId());
        if (result.freshnessState() != null) {
            out.append(" — freshness=").append(result.freshnessState());
        }
        out.append(" — ").append(result.steps().size()).append(" step(s)\n\n");
        if (result.summary() != null && !result.summary().isBlank()) {
            out.append("> ").append(result.summary()).append("\n\n");
        }
        if (result.steps().isEmpty()) {
            out.append(emoji("🔴", "[NONE]"))
                    .append(" No flow steps found. Try a different entry artifact.\n\n");
        } else {
            for (FlowStep step : result.steps()) {
                ConfidenceBand band = ConfidenceBand.fromConfidence(step.confidence());
                out.append("## Step ").append(step.order()).append(": ")
                        .append(symbol(band)).append(" ").append(step.artifactId()).append('\n');
                out.append("- distance=").append(step.distance())
                        .append(" weight=").append(String.format(java.util.Locale.ROOT, "%.2f",
                                step.confidenceWeight())).append('\n');
                out.append("- kind: ").append(step.artifactKind()).append('\n');
                if (step.architecturalRole() != null && !step.architecturalRole().isBlank()) {
                    out.append("- role: ").append(step.architecturalRole()).append('\n');
                }
                if (step.linkType() != null && !step.linkType().isBlank()) {
                    out.append("- via: ").append(arrow()).append(" [")
                            .append(step.linkType()).append("] from ")
                            .append(step.sourceArtifactId()).append('\n');
                }
                out.append('\n');
            }
        }
        if (!result.dataStoresReached().isEmpty()) {
            out.append("## Data stores reached (").append(result.dataStoresReached().size()).append(")\n");
            for (FlowDataStore ds : result.dataStoresReached()) {
                out.append("- ").append(ds.artifactId());
                if (ds.name() != null && !ds.name().isBlank()) {
                    out.append(" — ").append(ds.name());
                }
                out.append(" (").append(ds.kind());
                if (ds.accessMode() != null) {
                    out.append(", access=").append(ds.accessMode());
                }
                out.append(")\n");
            }
            out.append('\n');
        }
        if (!result.diagnostics().isEmpty()) {
            out.append("## Diagnostics\n");
            for (Diagnostic d : result.diagnostics()) {
                out.append("- ").append(d.code()).append(": ").append(d.message()).append('\n');
            }
            out.append('\n');
        }
        if (result.continuation() != null && result.continuation().cursor() != null
                && !result.continuation().cursor().isBlank()) {
            out.append(followUpHint()).append(" Continue with cursor=")
                    .append(result.continuation().cursor()).append('\n');
        }
        return out.toString();
    }

    private String symbol(ConfidenceBand band) {
        return format == ResponseFormat.PLAIN ? band.ascii() : band.emoji();
    }

    private String emoji(String emoji, String ascii) {
        return format == ResponseFormat.PLAIN ? ascii : emoji;
    }

    private String arrow() {
        return format == ResponseFormat.PLAIN ? "->" : "→";
    }

    private String followUpHint() {
        return format == ResponseFormat.PLAIN ? "Next:" : "💡 Next:";
    }
}
