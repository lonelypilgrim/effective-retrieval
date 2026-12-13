package io.effective.retrieval.core.api.plugin.sdk;

import java.util.Set;

/**
 * Feature 091b (F-3): shared utility for matching an artifact's source location against an
 * OR-over-globs pathFilter using {@link AntPathMatcher}.
 *
 * <p>Single source of truth for the three call sites that previously duplicated the
 * {@code :L}-strip + {@code AntPathMatcher} OR-match pattern:
 * <ol>
 *   <li>{@code LuceneArtifactSearch.legacyPathFilterMatches} — legacy db.table fast path in the
 *       Lucene module.
 *   <li>{@code RetrievalService.pathFilterMatches} — in-memory fallback and service-level legacy
 *       fast path in the core-runtime module.
 * </ol>
 *
 * <p><strong>Null/blank {@code sourceLocation} semantics:</strong> a {@code null} or blank source
 * location is the "unknown" sentinel (artifact whose file could not be determined). Such an
 * artifact matches ONLY a bare {@code **} glob (which expands to "any path"). All other globs,
 * including {@code **&#47;*.java}, do NOT match the unknown sentinel.  Callers that previously
 * returned {@code false} unconditionally for {@code null} were over-restrictive for {@code **};
 * callers that returned {@code true} for any {@code **} glob via {@code AntPathMatcher("")} were
 * correct for the {@code **} case but would also match {@code **&#47;*.java} against {@code ""},
 * which is wrong. This implementation aligns all sites consistently.
 */
public final class PathFilterMatcher {

    private PathFilterMatcher() {}

    /**
     * Strips the optional {@code :L<n>...} line-range suffix from a source location (C2).
     * Returns an empty string for {@code null} input (treats null as blank/unknown).
     */
    public static String stripLSuffix(String sourceLocation) {
        if (sourceLocation == null) {
            return "";
        }
        int idx = sourceLocation.lastIndexOf(":L");
        return idx >= 0 ? sourceLocation.substring(0, idx) : sourceLocation;
    }

    /**
     * OR-over-globs match for a non-empty pathFilter over a {@code :L}-stripped source location.
     *
     * <p>Semantics:
     * <ul>
     *   <li>If {@code pathFilter} is null or empty — returns {@code true} (no-op, caller should
     *       guard on empty before calling if a no-op return is desired; this method is safe either
     *       way).
     *   <li>If {@code sourceLocation} is null or blank — the location is treated as the "unknown"
     *       sentinel. Only a bare {@code **} glob matches (AntPathMatcher("**").matches("") is
     *       {@code true}); all other globs return {@code false}.
     *   <li>Otherwise — strips the {@code :L} suffix and tests each glob in turn; returns
     *       {@code true} on the first match.
     * </ul>
     *
     * @param pathFilter     the set of Ant-style globs (must not be {@code null})
     * @param sourceLocation the artifact's stored source location (may be {@code null})
     * @return {@code true} if at least one glob matches the stripped location
     */
    public static boolean matches(Set<String> pathFilter, String sourceLocation) {
        if (pathFilter == null || pathFilter.isEmpty()) {
            return true;
        }
        String loc = stripLSuffix(sourceLocation);
        for (String glob : pathFilter) {
            if (new AntPathMatcher(glob).matches(loc)) {
                return true;
            }
        }
        return false;
    }
}
