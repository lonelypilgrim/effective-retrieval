package io.effective.retrieval.core.runtime.index;

import io.effective.retrieval.core.runtime.profile.ProjectProfileLoader;
import java.util.List;

/**
 * Single source of truth for the Feature-104 default generated/local-index exclude globs and the
 * "defaults active?" rule (feature 105).
 *
 * <p>Promoted out of {@link IndexingCoordinator} so that BOTH the indexer and the Feature-105
 * source-content search service compute the SAME selected file set — preventing copy-drift where the
 * source-search tool could return generated/local-index output (e.g. {@code .effective-retrieval/},
 * {@code target/}) that the indexer excludes. The glob set and the rule are byte-for-byte the same as
 * the coordinator's prior private members.
 *
 * <p>Generic (no project-specific paths). Defaults apply only as a base layer when the profile configures
 * NEITHER include NOR exclude; an explicit profile disables them (overridable), exactly as before.
 *
 * @since 105
 */
public final class GeneratedDirExcludes {

    /**
     * Generic DEFAULT generated/local-index exclude globs (project-root-relative Ant patterns) applied only
     * when the profile configures NEITHER include NOR exclude. Stops the indexer AND the source-search scan
     * from reading the tool's own prior output, build artifacts, and agent/editor worktree state (Claude
     * Code's {@code .claude/}, whose {@code worktrees/} can hold stale shadow copies of the source tree —
     * the graph indexer skips these via Maven-module scoping, so excluding them here keeps the lexical
     * source-search scan from drifting back into them).
     */
    public static final List<String> DEFAULT_GENERATED_DIR_EXCLUDES = List.of(
            ".effective-retrieval/**", ".codebase-memory/**", ".codegraphcontext/**", ".git/**",
            ".claude/**", "target/**", "**/target/**", "node_modules/**", "**/node_modules/**",
            // Feature 285: generic hidden-DIRECTORY exclusion — any path with a segment starting with '.'
            // (agent / editor / tool scaffolding: .ai, .harness-mcp, .cursor, .vscode, .idea, .gradle, …) that
            // has at least one path element BENEATH it. Two forms mirror the "target/**" + "**/target/**"
            // idiom above because this AntPathMatcher's leading "**/" requires a preceding slash (so it does
            // NOT match a project-root segment): ".*/**/*" covers a hidden dir at the project root, and
            // "**/.*/**/*" covers one nested at any depth. The trailing "/*" requires a CHILD, so the hidden
            // segment is a directory — a dot-FILE leaf (.gitignore, src/.env) is NOT excluded (FR-006,
            // directories only). Supersedes the enumerated hidden-dir entries above (kept for the anti-drift
            // superset invariant with PrunedDirectoryNames). Hidden dirs remain indexable when the profile
            // configures an explicit include/exclude (which disables these defaults) — i.e. only when
            // specified explicitly in project config.
            ".*/**/*", "**/.*/**/*");

    private GeneratedDirExcludes() {
    }

    /**
     * True iff the default generated-dir excludes are active for this loaded profile — i.e. the operator
     * configured NEITHER include NOR exclude (so selection falls back to the generic defaults). An explicit
     * include or exclude makes selection the operator's responsibility and disables the defaults.
     */
    public static boolean defaultsActive(ProjectProfileLoader.LoadedProfile loaded) {
        return loaded != null
                && loaded.includePatterns().isEmpty()
                && loaded.excludePatterns().isEmpty();
    }
}
