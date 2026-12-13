package io.effective.retrieval.cli.commands;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.runtime.source.SourceHit;
import io.effective.retrieval.core.runtime.source.SourceSearchRequest;
import io.effective.retrieval.core.runtime.source.SourceSearchResult;

/**
 * Feature 105: the {@code source-search} CLI command — a lexical/source-content FALLBACK, subordinate to
 * typed {@code search}. It calls the SHARED {@code SourceContentSearchService} (the same path the MCP
 * {@code search_source} tool uses), so the two surfaces return consistent results.
 *
 * <p>Use ONLY when no typed plugin owns the domain or {@code search} is empty (deterministic facts &gt;
 * lexical hits). Output is bounded {@code path:line} hits with snippet windows.
 */
public record SourceSearchCommand(SourceSearchRequest request) {

    /** One-line usage banner stating the subordinate-fallback purpose. */
    public static String usageLine() {
        return "  source-search <query> --project-root <dir> [--max-results N] [--max-response-size N] "
                + "[--path-prefix P] [--path-glob G] [--extension EXT]\n"
                + "      Lexical source-content FALLBACK, subordinate to typed search. Use when no typed "
                + "plugin owns the domain or search is empty.";
    }

    /** Renders the bounded result for the terminal (deterministic path:line + snippet). */
    public String render(SourceSearchResult result) {
        StringBuilder out = new StringBuilder();
        out.append("source-search (lexical fallback, subordinate to typed search): ")
                .append(result.total()).append(" match(es), returned ").append(result.returned())
                .append(result.hasMore() ? " (more available)" : "").append('\n');
        for (SourceHit hit : result.hits()) {
            out.append("  ").append(hit.handle()).append(" (col ").append(hit.column()).append(")\n");
            for (String line : hit.snippet().split("\n", -1)) {
                out.append("      ").append(line).append('\n');
            }
        }
        for (Diagnostic diagnostic : result.diagnostics()) {
            out.append("  [").append(diagnostic.severity()).append("] ").append(diagnostic.code())
                    .append(": ").append(diagnostic.message()).append('\n');
            // Feature 397 (FR-013): the recommended action is the actionable half of every source.*
            // diagnostic and this renderer dropped it, so a CLI caller has never seen feature 317's
            // remediation text. It reaches --format json today and now reaches the human rendering
            // too; without it, feature 397's own hint would name a lane on one surface and not the
            // other, which FR-008 forbids. NOTE: feature 317's `ruleKind` is a different field and is
            // still rendered by NEITHER surface -- SearchSourceTool.toPayload does not emit it
            // either. This line closes one gap, not both.
            if (diagnostic.recommendedAction() != null && !diagnostic.recommendedAction().isBlank()) {
                out.append("      -> ").append(diagnostic.recommendedAction()).append('\n');
            }
        }
        return out.toString();
    }
}
