package io.effective.retrieval.core.api.plugin.sdk;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/**
 * The single shared directory-prune set used by the plugin file-walkers (web-xml, markdown, javadoc).
 * Pins the canonical membership in one place so the three walkers cannot drift; the {@code .claude} entry
 * closes the 2026-06 gap where the walkers descended into Claude Code's worktree shadow tree. The
 * superset-of-{@code GeneratedDirExcludes} invariant is asserted in core-runtime (the only module that
 * sees both lists).
 */
class PrunedDirectoryNamesTest {

    @Test
    void coversTheGenericBuildVcsDepsIndexAndAgentWorktreeDirectories() {
        assertThat(PrunedDirectoryNames.NAMES).containsExactlyInAnyOrder(
                ".git", ".claude", ".effective-retrieval", ".codebase-memory", ".codegraphcontext",
                "target", "build", "out", "node_modules", "bin", ".idea", ".gradle", "retrieval-snapshot");
    }

    @Test
    void includesTheClaudeCodeWorktreeStateDirectory() {
        assertThat(PrunedDirectoryNames.NAMES).contains(".claude");
    }

    @Test
    void isPrunedGenericallyCoversAnyHiddenDirectoryBeyondTheEnumeratedSet() {
        // Feature 285 (FR-001/AC-001): any base name starting with '.' is pruned, including agent/editor/tool
        // dirs the enumerated NAMES set never listed.
        assertThat(PrunedDirectoryNames.isPruned(".ai")).isTrue();
        assertThat(PrunedDirectoryNames.isPruned(".harness-mcp")).isTrue();
        assertThat(PrunedDirectoryNames.isPruned(".cursor")).isTrue();
        assertThat(PrunedDirectoryNames.isPruned(".vscode")).isTrue();
        assertThat(PrunedDirectoryNames.isPruned(".anything-new")).isTrue();
        // enumerated members (hidden and non-hidden) remain pruned:
        assertThat(PrunedDirectoryNames.isPruned(".git")).isTrue();
        assertThat(PrunedDirectoryNames.isPruned("target")).isTrue();
        assertThat(PrunedDirectoryNames.isPruned("node_modules")).isTrue();
        assertThat(PrunedDirectoryNames.isPruned("retrieval-snapshot")).isTrue();
    }

    @Test
    void isPrunedDoesNotPruneRealSourceDirsOrBlankNames() {
        assertThat(PrunedDirectoryNames.isPruned("src")).isFalse();
        assertThat(PrunedDirectoryNames.isPruned("main")).isFalse();
        assertThat(PrunedDirectoryNames.isPruned("resources")).isFalse();
        // a name that merely contains a dot but does not start with one is not hidden:
        assertThat(PrunedDirectoryNames.isPruned("module.core")).isFalse();
        assertThat(PrunedDirectoryNames.isPruned("")).isFalse();
        assertThat(PrunedDirectoryNames.isPruned(null)).isFalse();
    }
}
