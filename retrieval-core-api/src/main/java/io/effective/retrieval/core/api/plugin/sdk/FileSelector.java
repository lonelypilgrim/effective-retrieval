package io.effective.retrieval.core.api.plugin.sdk;

import java.util.List;

/**
 * Pure, deterministic project-wide file-selection filter (feature 098).
 *
 * <p>A path is accepted iff {@code (include is empty OR matches any include glob)
 * AND it does NOT match any exclude glob} — <strong>exclude always wins</strong>,
 * and an empty include list means "everything under the configured roots".
 *
 * <p>Globs are {@link AntPathMatcher} patterns matched against
 * <strong>project-root-relative paths with NO leading slash</strong>
 * (e.g. {@code **}{@code /generated/}{@code **}, {@code src/main/**}). A
 * leading-slash pattern ({@code /generated/}{@code **}) never matches a relative
 * path; the loader diagnoses that so it is not a silent no-match.
 *
 * <p>The instance is immutable and reusable. {@link #acceptAll()} is the
 * back-compat default (no include/exclude configured → today's behavior). The
 * type is deliberately minimal: per-plugin composition ({@code refinedBy}) is
 * deferred to feature 099, when it has a consumer.
 *
 * @since 098
 */
public class FileSelector {

    private static final FileSelector ACCEPT_ALL = new FileSelector(List.of(), List.of());

    private final List<AntPathMatcher> includes;
    private final List<AntPathMatcher> excludes;

    private FileSelector(List<AntPathMatcher> includes, List<AntPathMatcher> excludes) {
        this.includes = includes;
        this.excludes = excludes;
    }

    /** The default accept-all selector: empty include/exclude → every (non-null) path is accepted. */
    public static FileSelector acceptAll() {
        return ACCEPT_ALL;
    }

    /**
     * Builds a selector from project-root-relative include/exclude glob lists. Null lists are
     * treated as empty. Blank patterns are ignored (an empty/whitespace glob carries no intent).
     */
    public static FileSelector of(List<String> includePatterns, List<String> excludePatterns) {
        List<AntPathMatcher> includes = compile(includePatterns);
        List<AntPathMatcher> excludes = compile(excludePatterns);
        if (includes.isEmpty() && excludes.isEmpty()) {
            return ACCEPT_ALL;
        }
        return new FileSelector(includes, excludes);
    }

    /**
     * Feature 157 (D3): a selector that accepts a path ONLY when it is an exact member of
     * {@code paths} (project-root-relative, no leading slash). Used by the incremental re-index to
     * restrict extraction to the changed-file set via {@link #refinedBy}. Membership is an exact
     * string match — NOT a glob — so a path containing glob metacharacters cannot be mis-matched.
     * An empty/null set accepts NOTHING (a no-op run extracts no files).
     */
    public static FileSelector matchingExactly(java.util.Set<String> paths) {
        java.util.Set<String> accepted = paths == null ? java.util.Set.of() : java.util.Set.copyOf(paths);
        return new FileSelector(List.of(), List.of()) {
            @Override
            public boolean accepts(String relativePath) {
                return relativePath != null && accepted.contains(relativePath);
            }
        };
    }

    /**
     * Feature 164: a selector whose acceptance of a project-root-relative path is delegated to
     * {@code predicate}. Used by {@code PluginTypeDomain} to expose a {@link FilePatternSelector}
     * file-NAME match (the bare file name of the relative path) as a path-keyed {@link FileSelector},
     * without widening the otherwise-private constructor. A null predicate accepts nothing; a null path
     * is never accepted.
     */
    public static FileSelector matching(java.util.function.Predicate<String> predicate) {
        java.util.function.Predicate<String> test = predicate == null ? path -> false : predicate;
        return new FileSelector(List.of(), List.of()) {
            @Override
            public boolean accepts(String relativePath) {
                return relativePath != null && test.test(relativePath);
            }
        };
    }

    /**
     * Returns a selector that accepts a path only when this selector and {@code pluginSelector}
     * accept it. This models feature 099's global AND plugin refinement rule without merging
     * include lists as an OR.
     */
    public FileSelector refinedBy(FileSelector pluginSelector) {
        FileSelector other = pluginSelector == null ? ACCEPT_ALL : pluginSelector;
        if (this == ACCEPT_ALL) {
            return other;
        }
        if (other == ACCEPT_ALL) {
            return this;
        }
        FileSelector self = this;
        return new FileSelector(List.of(), List.of()) {
            @Override
            public boolean accepts(String relativePath) {
                return self.accepts(relativePath) && other.accepts(relativePath);
            }
        };
    }

    /** True when the directory path and its descendants cannot contain a selected input. */
    public boolean excludesSubtree(String relativeDirectory) {
        if (excludes.stream().anyMatch(matcher -> (matcher.pattern().endsWith("/**")
                || matcher.pattern().equals("**")) && matcher.matches(relativeDirectory))) {
            return true;
        }
        return !includes.isEmpty() && includes.stream().noneMatch(matcher ->
                canReachSubtree(matcher.pattern(), relativeDirectory));
    }

    private static boolean canReachSubtree(String pattern, String directory) {
        String directoryPrefix = directory + "/";
        int literalEnd = 0;
        while (literalEnd < pattern.length() && pattern.charAt(literalEnd) != '*'
                && pattern.charAt(literalEnd) != '?') {
            literalEnd++;
        }
        if (literalEnd == pattern.length()) {
            return pattern.equals(directory) || pattern.startsWith(directoryPrefix);
        }
        // A wildcard can consume an arbitrary suffix here. Only prune disjoint literal prefixes.
        String literal = pattern.substring(0, literalEnd);
        return literal.startsWith(directoryPrefix) || directoryPrefix.startsWith(literal)
                || directory.equals(literal);
    }

    private static List<AntPathMatcher> compile(List<String> patterns) {
        if (patterns == null || patterns.isEmpty()) {
            return List.of();
        }
        return patterns.stream()
                .filter(pattern -> pattern != null && !pattern.isBlank())
                .map(AntPathMatcher::new)
                .toList();
    }

    /**
     * Returns true iff the project-root-relative {@code relativePath} should be processed:
     * {@code (include empty OR matches any include) AND NOT matches any exclude}. A null path
     * is never accepted.
     */
    public boolean accepts(String relativePath) {
        if (relativePath == null) {
            return false;
        }
        for (AntPathMatcher exclude : excludes) {
            if (exclude.matches(relativePath)) {
                return false;
            }
        }
        if (includes.isEmpty()) {
            return true;
        }
        for (AntPathMatcher include : includes) {
            if (include.matches(relativePath)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Why {@link #accepts(String)} rejected a path, or {@code null} when it did not reject it.
     *
     * <p>Feature 317 (FR-004): {@code accepts} answers <em>whether</em>, this answers <em>which
     * rule</em> — the fact a query-time exclusion diagnostic must name. It is a pure read that
     * mirrors {@code accepts}' own evaluation order (excludes before includes).
     *
     * <p><b>The guarantee is one-directional, deliberately.</b> A non-{@code null} result implies
     * {@code accepts(relativePath) == false}; the converse does <b>not</b> hold. {@link
     * #matchingExactly(java.util.Set)}, {@link #matching(java.util.function.Predicate)} and {@link
     * #refinedBy(FileSelector)} return subclasses that override {@code accepts} with their own
     * predicate, and no include/exclude glob explains those rejections. Rather than invent a rule
     * name for them, this method returns {@code null} — "rejected, but not by a nameable glob".
     * Callers MUST treat {@code null} as <em>no exclusion claim can be made</em>, never as
     * <em>the path was accepted</em>. That asymmetry is what keeps a diagnostic from asserting a
     * rule that did not fire, which is the failure mode FR-004's proof rule exists to prevent.
     *
     * <p>An {@code accepts}-first guard makes the safe direction airtight: a path the selector
     * actually accepts can never be reported as excluded, whatever the subclass does.
     *
     * <p>A {@code null} path returns {@code null}: {@code accepts} rejects it, but no <em>rule</em>
     * did, and naming a glob there would be a fabrication.
     *
     * @since 317
     */
    public Rejection inspectRejection(String relativePath) {
        if (relativePath == null || accepts(relativePath)) {
            return null;
        }
        for (AntPathMatcher exclude : excludes) {
            if (exclude.matches(relativePath)) {
                // First match in declared list order — the same one accepts() short-circuits on.
                return new Rejection(RejectionReason.EXCLUDE_MATCH, exclude.pattern());
            }
        }
        if (includes.isEmpty()) {
            return null;
        }
        for (AntPathMatcher include : includes) {
            if (include.matches(relativePath)) {
                return null;
            }
        }
        // No pattern admitted the path, so there is no matched pattern to name. Reporting "the
        // first include" would name a pattern that did not decide anything (FR-004).
        return new Rejection(RejectionReason.INCLUDE_MISS, null);
    }

    /**
     * The closed set of reasons {@link #inspectRejection(String)} can report.
     *
     * @since 317
     */
    public enum RejectionReason {
        /** An exclude pattern matched the path. {@link Rejection#pattern()} names it. */
        EXCLUDE_MATCH,
        /** A non-empty include list did not admit the path. {@link Rejection#pattern()} is null. */
        INCLUDE_MISS
    }

    /**
     * A rejection and, where one exists, the glob responsible for it.
     *
     * @param reason  which branch of {@link #accepts(String)} rejected the path
     * @param pattern the matched exclude glob, or {@code null} for {@link RejectionReason#INCLUDE_MISS}
     * @since 317
     */
    public record Rejection(RejectionReason reason, String pattern) {
    }
}
