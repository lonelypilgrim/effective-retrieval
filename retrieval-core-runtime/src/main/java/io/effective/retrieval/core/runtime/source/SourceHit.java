package io.effective.retrieval.core.runtime.source;

/**
 * One source-content search hit — a matching LINE (feature 105). Immutable.
 *
 * <p>By construction a hit carries NO ranking score, NO confidence band, and NO artifact/link id, so it
 * is structurally distinct from a ranked typed result and can never be merged into or confused with a typed
 * ranking tier (subordination invariant, spec FR-009). It is pure lexical evidence: {@code path:line:column}
 * plus a bounded snippet. The stable follow-up handle is {@link #handle()} ({@code path:line}).
 *
 * @param path    project-root-relative path, forward-slash, no leading slash
 * @param line    1-based line number of the match
 * @param column  1-based index of the FIRST match on that line
 * @param snippet the match line plus a bounded context window, each line truncated to the request's max line length
 * @since 105
 */
public record SourceHit(String path, int line, int column, String snippet) {

    /** Stable agent follow-up handle: {@code path:line}. */
    public String handle() {
        return path + ":" + line;
    }
}
