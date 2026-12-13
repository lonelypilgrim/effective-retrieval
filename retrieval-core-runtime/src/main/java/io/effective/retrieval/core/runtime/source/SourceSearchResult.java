package io.effective.retrieval.core.runtime.source;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.PageInfo;
import java.util.List;

/**
 * Bounded, deterministic source-content search result (feature 105). Immutable.
 *
 * <p>{@code hits} are ordered by (path, line) ascending. {@code total} is the TRUE number of matching lines
 * within the scanned/narrowed scope (>= {@code returned}); {@code returned} is the number actually returned
 * after the max-results AND max-response-size bounds; {@code hasMore} is {@code total > returned}.
 * {@code followupHandles} are {@code path:line} for the returned hits. {@code diagnostics} carry stable
 * source-search codes ({@code source.empty_query}, {@code source.scope_empty}).
 *
 * @since 105
 */
public record SourceSearchResult(
        List<SourceHit> hits,
        int total,
        int returned,
        boolean hasMore,
        List<String> followupHandles,
        List<Diagnostic> diagnostics,
        PageInfo pageInfo
) {
    public SourceSearchResult {
        hits = List.copyOf(hits == null ? List.of() : hits);
        followupHandles = List.copyOf(followupHandles == null ? List.of() : followupHandles);
        diagnostics = List.copyOf(diagnostics == null ? List.of() : diagnostics);
        // pageInfo (feature 083) is nullable: populated by the source shaping path; null otherwise.
    }

    /** Back-compatible 6-arg constructor — pageInfo defaults to null. */
    public SourceSearchResult(
            List<SourceHit> hits,
            int total,
            int returned,
            boolean hasMore,
            List<String> followupHandles,
            List<Diagnostic> diagnostics
    ) {
        this(hits, total, returned, hasMore, followupHandles, diagnostics, null);
    }

    /** Feature 083: a copy of this result with the given {@link PageInfo} attached. */
    public SourceSearchResult withPageInfo(PageInfo pageInfo) {
        return new SourceSearchResult(hits, total, returned, hasMore, followupHandles, diagnostics, pageInfo);
    }
}
