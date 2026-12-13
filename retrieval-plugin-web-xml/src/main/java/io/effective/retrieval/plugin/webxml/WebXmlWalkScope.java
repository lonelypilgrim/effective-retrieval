package io.effective.retrieval.plugin.webxml;

import java.util.List;

/**
 * Feature 477 (FR-009): what this run's {@link WebXmlArtifactExtractor} read from, kept in the run's
 * {@link io.effective.retrieval.core.api.plugin.ParseRunState} so {@link WebXmlWithdrawals} can prove that a
 * prior artifact is absent because of the 477 rules and not for some other reason.
 *
 * @param rootPrefixes   the resolved roots, project-relative with {@code /} separators ({@code ""} is the
 *                       project root itself)
 * @param walkSuppressed whether a valid {@code pluginSettings.web-xml.roots} fixed the scope, so the
 *                       project-root walk did not run
 */
record WebXmlWalkScope(List<String> rootPrefixes, boolean walkSuppressed) {

    static final String RUN_SLOT = "web-xml.walk-scope";

    WebXmlWalkScope {
        rootPrefixes = List.copyOf(rootPrefixes);
    }

    /** Whether {@code relativePath} lies under one of the resolved roots, which the rooted walk reads unfiltered. */
    boolean underResolvedRoot(String relativePath) {
        for (String prefix : rootPrefixes) {
            if (prefix.isEmpty() || relativePath.equals(prefix) || relativePath.startsWith(prefix + "/")) {
                return true;
            }
        }
        return false;
    }
}
