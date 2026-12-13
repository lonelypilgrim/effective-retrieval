package io.effective.retrieval.mcp.render;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.runtime.trace.EntrypointTraceResult;
import io.effective.retrieval.core.runtime.trace.EntrypointTraceResult.EntrypointCandidate;
import io.effective.retrieval.core.runtime.trace.TraceHop;
import java.util.List;

/**
 * Feature 169 — renders {@link EntrypointTraceResult} to markdown/plain (FR-017). Every hop renders
 * producer/source/confidence; EXACT hops are hard signal, INFERRED/HEURISTIC hops are marked
 * {@code (advisory)}; honest-empty sections render WITH their diagnostic.
 */
public final class TraceFromEntrypointRenderer {

    private final ResponseFormat format;

    public TraceFromEntrypointRenderer(ResponseFormat format) {
        this.format = format == null ? ResponseFormat.MARKDOWN : format;
    }

    public String render(EntrypointTraceResult result) {
        if (result == null) {
            return "";
        }
        StringBuilder out = new StringBuilder();
        out.append("# trace_from_entrypoint — ").append(result.envelope().subject());
        out.append(" — freshness=").append(result.envelope().freshnessState()).append("\n\n");

        out.append("## Candidates (").append(result.candidates().size()).append(")\n");
        if (result.candidates().isEmpty()) {
            out.append("- (none matched)\n");
        }
        for (EntrypointCandidate candidate : result.candidates()) {
            out.append("- ").append(candidate.artifactId())
                    .append(" [rank=").append(candidate.specificityRank())
                    .append(", ").append(candidate.specificityReason()).append("]\n");
            if (candidate.handler() != null) {
                out.append("    handler: ").append(hop(candidate.handler())).append('\n');
            } else if (candidate.unresolvedReason() != null) {
                out.append("    handler: (unresolved) ").append(candidate.unresolvedReason()).append('\n');
            }
        }
        out.append('\n');

        section(out, "Downstream calls", result.downstreamCalls());
        section(out, "Tables", result.tables());
        section(out, "Tests", result.tests());

        diagnostics(out, result.envelope().diagnostics());
        cursor(out, result.envelope().continuation() == null ? null
                : result.envelope().continuation().cursor());
        return out.toString();
    }

    private void section(StringBuilder out, String title, List<TraceHop> hops) {
        out.append("## ").append(title).append(" (").append(hops.size()).append(")\n");
        if (hops.isEmpty()) {
            out.append("- (honestly empty)\n");
        }
        for (TraceHop hop : hops) {
            out.append("- ").append(hop(hop)).append('\n');
        }
        out.append('\n');
    }

    private String hop(TraceHop hop) {
        StringBuilder b = new StringBuilder();
        b.append(hop.artifactId());
        if (hop.linkType() != null) {
            b.append(" via [").append(hop.linkType()).append(']');
        }
        b.append(" (").append(hop.confidence());
        if (hop.advisory()) {
            b.append(", advisory");
        }
        b.append(", producer=").append(hop.producer());
        if (hop.sourcePath() != null && !hop.sourcePath().isBlank()) {
            b.append(", ").append(hop.sourcePath());
            if (hop.sourceLine() != null) {
                b.append(':').append(hop.sourceLine());
            }
        }
        b.append(')');
        return b.toString();
    }

    private void diagnostics(StringBuilder out, List<Diagnostic> diagnostics) {
        if (diagnostics.isEmpty()) {
            return;
        }
        out.append("## Diagnostics\n");
        for (Diagnostic d : diagnostics) {
            out.append("- ").append(d.code()).append(": ").append(d.message()).append('\n');
        }
        out.append('\n');
    }

    private void cursor(StringBuilder out, String cursor) {
        if (cursor != null && !cursor.isBlank()) {
            String hint = format == ResponseFormat.PLAIN ? "Next:" : "💡 Next:";
            out.append(hint).append(" continue with cursor=").append(cursor).append('\n');
        }
    }
}
