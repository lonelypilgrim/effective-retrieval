package io.effective.retrieval.core.runtime.index;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 349 (T014–T016) — one walk, three products, pruned.
 *
 * <p>The once-per-{@code resolve()} assertion is deliberately NOT here: at this point resolution
 * does not call the scan, so a visitor count taken here measures a direct invocation and is
 * structurally incapable of catching a second {@code walkFileTree} opened later by the locator or by
 * empty-module discovery. It lives in {@code ProjectProfileResolverTest} instead.
 */
class ProjectDirectoryScanTest {

    @TempDir
    Path root;

    // ---- T014: pruning (rule 42, prune half) ------------------------------------------------

    @Test
    void doesNotDescendIntoARefusedSubtree() throws Exception {
        mkdirs("build/nested/deep/src/main/java", "target/x/src/main/java",
                ".git/objects/src/main/java", "ok/src/main/java");

        ProjectDirectoryScan.Result result = new ProjectDirectoryScan().scan(root);

        assertThat(result.candidatePaths()).containsExactly("ok/src/main/java");
        // Asserted on ENTERED, not on visited: every descendant of `build/` is itself refused, so a
        // walk that fails to prune still adds nothing to `visited` and the assertion cannot fail.
        // Found by sabotage — the first version of this test passed with SKIP_SUBTREE removed.
        assertThat(result.enteredDirectories())
                .doesNotContain("build/nested", "build/nested/deep", "target/x", ".git/objects");
        assertThat(result.enteredDirectories()).contains("build", "target", ".git", "ok");
    }

    @Test
    void doesNotDescendIntoAnAcceptedConventionalDirectory() throws Exception {
        // FR-026a. Measured figures live in measurements/walk-cost.md, not here.
        mkdirs("a/src/main/java/com/example/deep/deeper", "a/src/main/java/com/example/other");

        ProjectDirectoryScan.Result result = new ProjectDirectoryScan().scan(root);

        assertThat(result.candidatePaths()).containsExactly("a/src/main/java");
        assertThat(result.enteredDirectories()).doesNotContain("a/src/main/java/com");
    }

    @Test
    void prunesAtAnAcceptedRootEvenWhenAConventionalDirectoryIsNestedBelowIt() throws Exception {
        // camel has 6 of these, cxf/nifi/karaf 3 each. Production never enumerates them; the census
        // walks unpruned and counts them (FR-026b).
        mkdirs("a/src/test/resources/projects/p/src/main/java");

        ProjectDirectoryScan.Result result = new ProjectDirectoryScan().scan(root);

        assertThat(result.candidatePaths()).containsExactly("a/src/test/resources");
    }

    // ---- T015: the partial walk -------------------------------------------------------------

    @Test
    void reportsACompleteWalkAsComplete() throws Exception {
        mkdirs("a/src/main/java");

        assertThat(new ProjectDirectoryScan().scan(root).partialWalk()).isFalse();
    }

    @Test
    void anUnreadableSubtreeSetsThePartialFlagAndDoesNotFailTheRun() throws Exception {
        // Asserted on the OBSERVABLE FLAG, not on an exception type: walkFileTree reports a failure
        // through visitFileFailed, unlike Files.walk, which throws UncheckedIOException out of its
        // terminal operation. Pinning the exception type would pin the wrong API's contract.
        mkdirs("ok/src/main/java", "locked/inner");
        Path locked = root.resolve("locked");
        assertThat(locked.toFile().setReadable(false, false)).isTrue();
        try {
            ProjectDirectoryScan.Result result = new ProjectDirectoryScan().scan(root);

            assertThat(result.partialWalk()).isTrue();
            assertThat(result.candidatePaths()).contains("ok/src/main/java");
        } finally {
            locked.toFile().setReadable(true, false);
        }
    }

    // ---- T016: the other two products -------------------------------------------------------

    @Test
    void locatesSettingsFilesAtAndBelowTheRootInDeterministicOrder() throws Exception {
        write("settings.gradle", "");
        write("sub/settings.gradle", "");
        write("a/b/settings.gradle.kts", "");
        write("build/settings.gradle", "");

        ProjectDirectoryScan.Result result = new ProjectDirectoryScan().scan(root);

        // Ascending project-root-relative path; the build-output one is never located at all.
        assertThat(result.settingsPaths())
                .containsExactly("a/b/settings.gradle.kts", "settings.gradle", "sub/settings.gradle");
    }

    @Test
    void recordsDirectoriesCarryingABuildFile() throws Exception {
        write("pom.xml", "");
        write("mod/build.gradle", "");
        write("kts/build.gradle.kts", "");
        write("plain/readme.md", "");

        ProjectDirectoryScan.Result result = new ProjectDirectoryScan().scan(root);

        assertThat(result.buildFileDirectories()).containsExactly("", "kts", "mod");
    }

    @Test
    void producesAllThreeProductsFromASingleWalk() throws Exception {
        write("sub/settings.gradle", "include \"a\"\n");
        write("sub/a/build.gradle", "");
        mkdirs("sub/a/src/main/java");

        ProjectDirectoryScan scan = new ProjectDirectoryScan();
        ProjectDirectoryScan.Result result = scan.scan(root);

        assertThat(result.candidatePaths()).containsExactly("sub/a/src/main/java");
        assertThat(result.settingsPaths()).containsExactly("sub/settings.gradle");
        assertThat(result.buildFileDirectories()).containsExactly("sub/a");
        assertThat(scan.invocations()).isEqualTo(1);
    }

    private void write(String relative, String content) throws Exception {
        Path file = root.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }

    private void mkdirs(String... relative) throws Exception {
        for (String path : relative) {
            Files.createDirectories(root.resolve(path));
        }
    }
}
