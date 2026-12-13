package io.effective.retrieval.plugin.markdown;

import io.effective.retrieval.core.api.plugin.sdk.AntPathMatcher;

/**
 * Feature 161 (FR-016) — one ordered classification rule from {@code pluginSettings.markdown.docs.rules}.
 * A rule may set {@code kind}, {@code status}, both, neither, {@code docStatusFromFrontmatter}
 * (+{@code docStatusDefault}), or {@code exclude}. First matching rule's non-null fields apply; partial
 * overrides are allowed (a status-only rule keeps a later-layer kind). {@code exclude=true} stops
 * classification and marks the file excluded.
 *
 * @param pattern the raw Ant glob (kept for diagnostics)
 * @param matcher the compiled {@link AntPathMatcher} for {@code pattern}
 * @param kind nullable {@link DocKind} override
 * @param status nullable {@link DocStatus} override
 * @param docStatusFromFrontmatter when true, status comes from the frontmatter {@code status:} (or
 *     {@code docStatusDefault} when absent)
 * @param docStatusDefault nullable default status used when {@code docStatusFromFrontmatter} and the
 *     frontmatter has no status
 * @param exclude when true, the file is excluded (pre-parse skip)
 */
record DocRule(String pattern, AntPathMatcher matcher, DocKind kind, DocStatus status,
        boolean docStatusFromFrontmatter, DocStatus docStatusDefault, boolean exclude) {

    boolean matches(String relativePath) {
        return matcher != null && matcher.matches(relativePath);
    }
}
