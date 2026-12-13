package io.effective.retrieval.core.runtime.index;

import io.effective.retrieval.core.api.plugin.sdk.FileSelector;
import io.effective.retrieval.core.api.plugin.sdk.PrunedDirectoryNames;
import io.effective.retrieval.core.runtime.profile.ProjectProfileLoader;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 105 (SPEC-CRITIQUE CRITICAL-1): the promoted single source of truth for the default generated-dir
 * excludes + the "defaults active?" rule, shared by the indexer and the source-content search service so the
 * two cannot drift. The set + rule are byte-for-byte the same as the Feature-104 coordinator behavior.
 */
class GeneratedDirExcludesTest {

    @Test
    void defaultsCoverTheKnownGeneratedAndLocalIndexDirectories() {
        assertThat(GeneratedDirExcludes.DEFAULT_GENERATED_DIR_EXCLUDES).containsExactly(
                ".effective-retrieval/**", ".codebase-memory/**", ".codegraphcontext/**", ".git/**",
                ".claude/**", "target/**", "**/target/**", "node_modules/**", "**/node_modules/**",
                // Feature 285: generic hidden-directory globs — top-level + nested, each requires a child so
                // the hidden segment is a directory (dot-FILE leaves stay indexed).
                ".*/**/*", "**/.*/**/*");
    }

    @Test
    void defaultHiddenDirGlobsExcludeAnyDotDirectoryButNotRealSource() {
        // Feature 285 (FR-002/AC-002): a FileSelector built from the active defaults rejects any path with a
        // hidden directory segment — at the project root AND at any depth — while real source is accepted.
        FileSelector selector = FileSelector.of(List.of(), GeneratedDirExcludes.DEFAULT_GENERATED_DIR_EXCLUDES);

        // hidden dirs the OLD enumerated list did not cover (the reported gap):
        assertThat(selector.accepts(".ai/notes.md")).isFalse();
        assertThat(selector.accepts(".harness-mcp/state.json")).isFalse();
        assertThat(selector.accepts(".cursor/rules")).isFalse();
        assertThat(selector.accepts(".vscode/settings.json")).isFalse();
        // hidden dir nested under a real source root:
        assertThat(selector.accepts("src/.cache/x.txt")).isFalse();
        assertThat(selector.accepts("a/b/.foo/deep/y.java")).isFalse();
        // still-enumerated hidden dirs remain excluded:
        assertThat(selector.accepts(".claude/worktrees/shadow/Foo.java")).isFalse();
        assertThat(selector.accepts(".effective-retrieval/lucene/segments")).isFalse();

        // real source and config are accepted:
        assertThat(selector.accepts("src/main/java/com/example/Foo.java")).isTrue();
        assertThat(selector.accepts("webapp/WEB-INF/config/opencms-system.xml")).isTrue();
        assertThat(selector.accepts("src/org/opencms/db/query.properties")).isTrue();
        // a NON-hidden segment that merely contains a dot is NOT excluded:
        assertThat(selector.accepts("src/main/resources/app.properties")).isTrue();
        assertThat(selector.accepts("module.core/src/Main.java")).isTrue();

        // FR-006: scope is DIRECTORIES only — a dot-FILE (last segment) under a real root is NOT excluded
        // by the hidden-dir globs. (Secret dot-files are handled by the separate secret-skip layer.)
        assertThat(selector.accepts(".gitignore")).isTrue();
        assertThat(selector.accepts(".editorconfig")).isTrue();
        assertThat(selector.accepts("src/.env")).isTrue();
        assertThat(selector.accepts("src/main/resources/.keep")).isTrue();
    }

    @Test
    void defaultsAreActiveOnlyWhenTheProfileConfiguresNeitherIncludeNorExclude() {
        ProjectProfileLoader.LoadedProfile none = ProjectProfileLoader.LoadedProfile.empty();
        assertThat(GeneratedDirExcludes.defaultsActive(none)).isTrue();

        ProjectProfileLoader.LoadedProfile withInclude = new ProjectProfileLoader.LoadedProfile(
                java.util.Map.of(), java.util.Map.of(), List.of("src/**"), List.of(), List.of());
        assertThat(GeneratedDirExcludes.defaultsActive(withInclude)).isFalse();

        ProjectProfileLoader.LoadedProfile withExclude = new ProjectProfileLoader.LoadedProfile(
                java.util.Map.of(), java.util.Map.of(), List.of(), List.of("build/**"), List.of());
        assertThat(GeneratedDirExcludes.defaultsActive(withExclude)).isFalse();
    }

    @Test
    void defaultsActiveIsNullSafe() {
        assertThat(GeneratedDirExcludes.defaultsActive(null)).isFalse();
    }

    @Test
    void everySimpleRootDirExcludeIsCoveredByThePluginWalkPruneSet() {
        // Anti-drift guard: the plugin file-walkers' shared perf-prune set (PrunedDirectoryNames, SDK) MUST
        // cover every simple "<dir>/**" exclude here, so a newly excluded directory can never be walked-into
        // (then merely file-rejected) by those walkers. This invariant is exactly what the .claude gap
        // (2026-06) violated. Wildcard forms like "**/target/**" are not required — their root form
        // "target/**" already supplies the directory name.
        java.util.regex.Pattern simpleRootDir = java.util.regex.Pattern.compile("^([^/*]+)/\\*\\*$");
        for (String glob : GeneratedDirExcludes.DEFAULT_GENERATED_DIR_EXCLUDES) {
            java.util.regex.Matcher m = simpleRootDir.matcher(glob);
            if (m.matches()) {
                assertThat(PrunedDirectoryNames.NAMES)
                        .as("plugin walk-prune set must cover excluded directory '%s'", m.group(1))
                        .contains(m.group(1));
            }
        }
    }
}
