package io.effective.retrieval.mcp.render;

import io.effective.retrieval.core.api.model.AgentNavigationResponse;
import io.effective.retrieval.core.api.model.ContentSourceStatus;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.RefinementHint;
import io.effective.retrieval.core.api.model.SourceLocation;

/**
 * Feature 053 D7: renders {@link AgentNavigationResponse} of search results
 * to markdown or plain text. Mirrors the shape of
 * {@link TraverseRenderer}: header → per-item with confidence band → diagnostics
 * → follow-up hints. Empty-result banner when no data.
 */
public final class SearchResultsRenderer {

    private final ResponseFormat format;

    public SearchResultsRenderer(ResponseFormat format) {
        this.format = format == null ? ResponseFormat.MARKDOWN : format;
    }

    public String render(AgentNavigationResponse<RankedResult> response) {
        if (response == null) return "";
        StringBuilder out = new StringBuilder();
        out.append("# search — ").append(response.summary());
        if (response.truncated()) out.append(" (truncated)");
        out.append("\n\n");
        // Feature 384: the guard rewrote the caller's query, so this surface must SAY SO. This is
        // the LIVE non-JSON path for both `er search --format plain|markdown` and the MCP markdown
        // rendering — SearchCommand.render, which also carries the notice, is reached only from
        // tests. Without this line an operator gets rows for a query they did not type, with no
        // notice at all, which is exactly the "a guard that silently searches for something else"
        // failure the reduction report exists to prevent.
        // Feature 385: one line per applied bound, so the non-JSON surface says what was cut too.
        if (response.queryBounds() != null) {
            for (io.effective.retrieval.core.api.model.QueryBound bound : response.queryBounds()) {
                out.append("> Query bounded (").append(bound.reason()).append("): kept ")
                        .append(String.valueOf(bound.retained())).append(", dropped ")
                        .append(String.valueOf(bound.dropped()));
                if (bound.minimumMatchingNameLength() != null) {
                    out.append("; a contains match would have needed an artifact name of at least ")
                            .append(String.valueOf(bound.minimumMatchingNameLength()))
                            .append(" characters");
                }
                out.append('\n');
            }
        }
        if (response.queryReduction() != null) {
            var reduction = response.queryReduction();
            out.append("> Query reduced (").append(reduction.mode()).append('/')
                    .append(reduction.reason()).append("): searched ")
                    .append(reduction.extractedTermCount())
                    .append(" identifier term(s) from ").append(reduction.originalLength())
                    .append(" code points. Re-run with --query-mode verbatim to search the text "
                            + "exactly as given.\n")
                    .append("> executedQuery: ").append(reduction.executedQuery()).append("\n\n");
        }
        // Feature 386 (RC-005): give the operator the COUNT of what was withheld.
        //
        // This renderer does not print followupQuery at all -- its continuation block emits only the
        // cursor -- so the earlier version of this comment, which claimed the notice stopped a
        // truncated command line reading as the command that ran, described a surface this file does
        // not render. The final review caught that. The notice still earns its place: the count lives
        // in a JSON key a human reading plain or markdown output never sees, and a bounded response
        // that says nothing about being bounded is the honesty gap the project's bounded-response
        // rule exists to close. (SearchCommand also prints the command line and now carries its own notice, but it
        // is reached only from tests -- this renderer is the one an operator sees.)
        if (response.continuation() != null && response.continuation().omittedQueryCharacters() != null) {
            out.append("> Follow-up query echo shortened: ")
                    .append(response.continuation().omittedQueryCharacters())
                    .append(" character(s) of the executed query were withheld from the follow-up echo to "
                            + "keep the response within its size budget; the follow-up now names your "
                            + "query symbolically instead. Paging is unaffected — continue with "
                            + "pageInfo.cursor."
                            + "\n\n");
        }
        if (response.data().isEmpty()) {
            out.append(emoji("🔴", "[NONE]"))
                    .append(" No results found. Try broader query, raise maxResults, or relax kind filter.\n\n");
        } else {
            for (RankedResult result : response.data()) {
                ConfidenceBand band = ConfidenceBand.fromScore(result.score());
                out.append("## [").append(result.rank()).append("] ")
                        .append(symbol(band))
                        .append(" ").append(result.artifactId()).append('\n');
                out.append("- phase=").append(result.matchPhase())
                        .append(" score=").append(format("%.2f", result.score()))
                        .append(" confidence=").append(result.confidence()).append('\n');
                // Feature 146: defines/references relationship for a CONTENT match on a structured entity.
                if (result.contentMatch() != null) {
                    out.append("- role=").append(result.contentMatch().role())
                            .append(" table=").append(result.contentMatch().matchedTable());
                    if (result.contentMatch().sourceStatus() != ContentSourceStatus.UNSPECIFIED) {
                        out.append(" sourceStatus=").append(result.contentMatch().sourceStatus());
                    }
                    out.append('\n');
                }
                if (!result.matchedTokens().isEmpty()) {
                    out.append("- matchedTokens=").append(result.matchedTokens()).append('\n');
                }
                // Feature 127: prefer the structured location for the human display (file:line or file only)
                String locationDisplay = structuredLocationDisplay(result);
                if (locationDisplay != null) {
                    out.append("- source: ").append(locationDisplay).append('\n');
                } else if (!result.sourceLocation().isBlank()) {
                    out.append("- source: ").append(result.sourceLocation()).append('\n');
                }
                if (!result.members().isEmpty()) {
                    out.append("- members:\n");
                    for (RankedResult child : result.members()) {
                        out.append("  - ").append(child.artifactId())
                                .append(" rank=").append(child.rank())
                                .append(" score=").append(format("%.2f", child.score())).append('\n');
                    }
                }
                if (result.omittedMemberCount() > 0) {
                    out.append("- omittedMemberCount=").append(result.omittedMemberCount())
                            .append(" (use describe_artifact_structure on ").append(result.artifactId())
                            .append(")\n");
                }
                out.append('\n');
            }
        }
        if (!response.diagnostics().isEmpty()) {
            out.append("## Diagnostics\n");
            for (String d : response.diagnostics()) {
                out.append("- ").append(d).append('\n');
            }
            out.append('\n');
        }
        if (!response.refinementHints().isEmpty()) {
            out.append("## Refinement hints\n");
            for (RefinementHint hint : response.refinementHints()) {
                out.append("- ").append(hint.reason()).append(": ").append(hint.expectedEffect()).append('\n');
            }
            out.append('\n');
        }
        if (response.continuation() != null && response.continuation().cursor() != null) {
            out.append(followUpHint()).append(" Continue with cursor=")
                    .append(response.continuation().cursor()).append('\n');
        }
        return out.toString();
    }

    private String symbol(ConfidenceBand band) {
        return format == ResponseFormat.PLAIN ? band.ascii() : band.emoji();
    }

    private String emoji(String emoji, String ascii) {
        return format == ResponseFormat.PLAIN ? ascii : emoji;
    }

    private String followUpHint() {
        return format == ResponseFormat.PLAIN ? "Next:" : "💡 Next:";
    }

    private static String format(String fmt, Object... args) {
        return String.format(java.util.Locale.ROOT, fmt, args);
    }

    /**
     * Feature 127 (T018): derives a human-readable file:line display from the structured
     * {@link SourceLocation}. Returns {@code null} when no location or path is available (caller
     * falls back to the flat {@code sourceLocation} string).
     */
    private static String structuredLocationDisplay(RankedResult result) {
        SourceLocation loc = result.location();
        if (loc == null || loc.path() == null) {
            return null;
        }
        if (loc.startLine() != null) {
            if (loc.endLine() != null && !loc.endLine().equals(loc.startLine())) {
                return loc.path() + ":" + loc.startLine() + "-" + loc.endLine();
            }
            return loc.path() + ":" + loc.startLine();
        }
        return loc.path();
    }
}
