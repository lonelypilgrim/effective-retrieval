package io.effective.retrieval.core.api.plugin.sdk;

import java.util.Set;

/**
 * Single shared set of directory base-names that plugin file-walks {@code SKIP_SUBTREE} during a
 * project-root name-walk — a performance prune so extractors never descend into build output, VCS
 * metadata, dependency trees, IDE state, this tool's own index, competitor index output, or agent/editor
 * worktree state (e.g. Claude Code's {@code .claude/}, whose {@code worktrees/} can hold a large stale
 * shadow copy of the source tree).
 *
 * <p>Promoted out of the individual plugin extractors (web-xml, markdown, javadoc previously each kept a
 * byte-identical private copy) so the three walkers cannot drift apart.
 *
 * <p>This is the prune layer ONLY — NOT the authoritative file-selection gate. The authoritative exclude
 * is the per-file {@code accept} predicate, which routes through the profile's selector (whose defaults
 * come from core-runtime's {@code GeneratedDirExcludes}). Unlike that profile-gated glob list, this prune
 * applies UNCONDITIONALLY (it only skips descending; it never indexes). It is maintained as a SUPERSET of
 * {@code GeneratedDirExcludes}' simple {@code <dir>/**} excludes — a core-runtime test pins that invariant
 * so a newly excluded directory cannot be silently walked-into by the plugin file-walkers.
 *
 * <p>Feature 285: in addition to the enumerated {@link #NAMES}, {@link #isPruned(String)} treats ANY
 * directory whose base name starts with {@code "."} as pruned by default (agent/editor/tool scaffolding —
 * {@code .ai}, {@code .harness-mcp}, {@code .cursor}, {@code .vscode}, …). Callers still guard their own
 * walk BASE (e.g. {@code !dir.equals(base)}) before consulting this, so a walk explicitly rooted at a
 * hidden directory is not pruned — hidden dirs are excluded by default but indexable when explicitly
 * targeted by project config.
 */
public final class PrunedDirectoryNames {

    /**
     * Enumerated NON-hidden directory base-names pruned ({@code SKIP_SUBTREE}) during plugin project-root
     * name-walks. Hidden ({@code .}-prefixed) directories are covered generically by {@link #isPruned}, but
     * a representative set is retained here so the anti-drift superset invariant with {@code GeneratedDirExcludes}
     * keeps naming them explicitly.
     */
    public static final Set<String> NAMES = Set.of(
            ".git", ".claude", ".effective-retrieval", ".codebase-memory", ".codegraphcontext",
            "target", "build", "out", "node_modules", "bin", ".idea", ".gradle", "retrieval-snapshot");

    private PrunedDirectoryNames() {
    }

    /**
     * Feature 285: true iff a directory with base name {@code name} should be pruned by default — either it
     * is a hidden directory (base name starts with {@code "."}) or it is one of the enumerated {@link #NAMES}.
     * A null/blank name is never pruned. Callers guard their own walk base before consulting this.
     */
    public static boolean isPruned(String name) {
        if (name == null || name.isEmpty()) {
            return false;
        }
        return name.charAt(0) == '.' || NAMES.contains(name);
    }
}
