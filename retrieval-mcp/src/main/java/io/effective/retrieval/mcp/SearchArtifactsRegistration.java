package io.effective.retrieval.mcp;

import io.effective.retrieval.mcp.render.RenderDispatch;
import io.effective.retrieval.mcp.render.SearchResultsRenderer;
import io.effective.retrieval.mcp.tools.DegradedSearchState;
import io.effective.retrieval.mcp.tools.RenderControls;
import io.effective.retrieval.mcp.tools.SearchArtifactsTool;
import java.util.Map;
import java.util.function.Function;

/**
 * Feature 407 (FR-007, research R10): the {@code search_artifacts} registration, moved out of
 * {@code McpServerMain} (hot-class ratchet).
 *
 * <p>The render controls are parsed from the RAW input once per call, in the outer lambda, and reach
 * the JSON adapter by closure — the feature-230 pattern {@code describe_artifact_structure} uses. The
 * adapter used to read {@code volatile} "last parsed" fields on the shared tool, so a call parked in
 * the search rendered with the controls of whichever call ran next. Parsing here also rejects an
 * unknown {@code groupBy}/{@code detailLevel} on every {@code responseFormat}, and a call that throws
 * leaves nothing behind for the next one.
 */
final class SearchArtifactsRegistration {

    private SearchArtifactsRegistration() {
    }

    static void register(McpToolGateway gateway, SearchArtifactsTool tool) {
        gateway.register(tool.descriptor(), handler(tool));
    }

    static Function<Map<String, Object>, Object> handler(SearchArtifactsTool tool) {
        return input -> {
            RenderControls render = RenderControls.of(input);
            return RenderDispatch.wrap(
                    tool::handle,
                    (result, fmt) -> new SearchResultsRenderer(fmt).render(result),
                    // Markdown/plain render the record and ignore `render`: groupBy is inert there.
                    // Feature 533 (FR-007): the degraded state, read once per call after the search.
                    (result, isJson) -> DegradedSearchState.decorate(SearchArtifactsTool.toPayload(result, render),
                            tool.servedStatus()))
                    .apply(input);
        };
    }
}
