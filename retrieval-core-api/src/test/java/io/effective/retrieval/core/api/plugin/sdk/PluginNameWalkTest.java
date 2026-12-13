package io.effective.retrieval.core.api.plugin.sdk;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.effective.retrieval.core.api.model.TestScopePredicate;
import java.io.IOException;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.Predicate;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 466: the {@link PluginNameWalk} contract ({@code contracts/name-walk-contract.md}). Every
 * fixture is built in a {@code @TempDir}; every expectation is an exact, ordered list.
 */
class PluginNameWalkTest {

    private static final Predicate<String> FTL = name -> name.endsWith(".ftl");
    private static final Predicate<String> JS = name -> name.endsWith(".js");
    private static final Set<String> WEB_ANCESTORS = Set.of("webapp", "static");

    @TempDir
    Path tmp;

    @Test
    void returnsMatchingFilesSortedByRelativePathString() throws IOException {
        Path base = dir("proj");
        touch(base, "b/x.ftl");
        touch(base, "a/z.ftl");
        touch(base, "a/b/w.ftl");
        touch(base, "a-b/y.ftl");

        PluginNameWalk.Result result = PluginNameWalk.walk(base, FTL, Set.of(), List.of(), rel -> true);

        assertThat(relatives(base, result)).containsExactly("a-b/y.ftl", "a/b/w.ftl", "a/z.ftl", "b/x.ftl");
        assertThat(result.acceptedFiles()).containsExactly(
                abs(base, "a-b/y.ftl"), abs(base, "a/b/w.ftl"), abs(base, "a/z.ftl"), abs(base, "b/x.ftl"));
        assertThat(result.admittedCount()).isEqualTo(4);
    }

    @Test
    void prunedDirectoriesAreNeverDescended() throws IOException {
        Path base = dir("proj");
        List<String> pruned = List.of("target/x.ftl", "build/x.ftl", "node_modules/x.ftl", ".git/x.ftl",
                ".cache/x.ftl");
        for (String rel : pruned) {
            touch(base, rel);
        }
        touch(base, "keep/x.ftl");
        for (String rel : pruned) {
            assertThat(base.resolve(rel)).isRegularFile();
            assertThat(FTL.test(base.resolve(rel).getFileName().toString())).isTrue();
            assertThat(TestScopePredicate.isTestSourceLocation(rel)).as(rel).isFalse();
        }

        PluginNameWalk.Result result = PluginNameWalk.walk(base, FTL, Set.of(), List.of(), rel -> true);

        assertThat(relatives(base, result)).containsExactly("keep/x.ftl");
        assertThat(result.admittedCount()).isEqualTo(1);
    }

    @Test
    void hiddenProjectRootIsStillWalked() throws IOException {
        Path base = dir(".proj");
        touch(base, "a/x.ftl");

        PluginNameWalk.Result result = PluginNameWalk.walk(base, FTL, Set.of(), List.of(), rel -> true);

        assertThat(relatives(base, result)).containsExactly("a/x.ftl");
    }

    @Test
    void testScopedPathsAreSkippedByTheCanonicalPredicate() throws IOException {
        Path base = dir("proj");
        List<String> testScoped = List.of("src/test/resources/static/x.js", "web/src/test/webapp/spec.js",
                "src/integrationTest/static/y.js", "modA/src/test/resources/fixture.ftl");
        String production = "web/src/main/webapp/js/test/x.js";
        for (String rel : testScoped) {
            touch(base, rel);
            assertThat(TestScopePredicate.isTestSourceLocation(rel)).as(rel).isTrue();
        }
        touch(base, production);
        assertThat(TestScopePredicate.isTestSourceLocation(production)).as(production).isFalse();

        PluginNameWalk.Result result = PluginNameWalk.walk(base, FTL.or(JS), Set.of(), List.of(), rel -> true);

        assertThat(relatives(base, result)).containsExactly(production);
        // Test scope is applied after admission, so the four test-scoped files are still counted.
        assertThat(result.admittedCount()).isEqualTo(5);
    }

    @Test
    void filesUnderExcludedRootsAreNotVisited() throws IOException {
        Path base = dir("proj");
        touch(base, "a/root1/x.ftl");
        touch(base, "a/root1/deep/y.ftl");
        touch(base, "b/root2/z.ftl");
        touch(base, "a/keep.ftl");
        touch(base, "b/keep.ftl");
        List<String> calls = new ArrayList<>();

        PluginNameWalk.Result result = PluginNameWalk.walk(base, FTL, Set.of(),
                List.of(abs(base, "a/root1"), abs(base, "b/root2")), recording(calls, rel -> true));

        assertThat(relatives(base, result)).containsExactly("a/keep.ftl", "b/keep.ftl");
        assertThat(result.admittedCount()).isEqualTo(2);
        assertThat(calls).containsExactly("a/keep.ftl", "b/keep.ftl");
    }

    @Test
    void rootContainmentIsSegmentWise() throws IOException {
        Path base = dir("proj");
        touch(base, "a/static/x.js");
        touch(base, "a/static2/y.js");
        assertThat(base.resolve("a/static")).isDirectory();
        assertThat(base.resolve("a/static2")).isDirectory();

        PluginNameWalk.Result result = PluginNameWalk.walk(base, JS, Set.of(),
                List.of(abs(base, "a/static")), rel -> true);

        assertThat(relatives(base, result)).containsExactly("a/static2/y.js");
    }

    @Test
    void projectRootAsExcludedRootYieldsNothing() throws IOException {
        Path base = dir("proj");
        touch(base, "a/x.ftl");
        touch(base, "y.ftl");
        List<String> calls = new ArrayList<>();

        PluginNameWalk.Result result = PluginNameWalk.walk(base, FTL, Set.of(),
                List.of(base.toAbsolutePath().normalize()), recording(calls, rel -> true));

        assertThat(result.acceptedFiles()).isEmpty();
        assertThat(result.admittedCount()).isZero();
        assertThat(calls).isEmpty();
    }

    @Test
    void ancestorRuleCountsOnlySegmentsBelowTheRoot() throws IOException {
        Path base = dir("static/proj");
        touch(base, "lib/a.js");
        touch(base, "web/static/c.js");
        touch(base, "web/webapp-old/d.js");
        touch(base, "lib/static.js");
        assertThat(base.toAbsolutePath().normalize().getParent().getFileName().toString()).isEqualTo("static");

        PluginNameWalk.Result result = PluginNameWalk.walk(base, JS, WEB_ANCESTORS, List.of(), rel -> true);

        assertThat(relatives(base, result)).containsExactly("web/static/c.js");
        assertThat(result.admittedCount()).isEqualTo(1);
    }

    @Test
    void emptyAncestorSetAdmitsAnyDirectory() throws IOException {
        Path base = dir("proj");
        touch(base, "x.js");
        touch(base, "lib/y.js");
        touch(base, "web/static/z.js");

        PluginNameWalk.Result empty = PluginNameWalk.walk(base, JS, Set.of(), List.of(), rel -> true);
        PluginNameWalk.Result absent = PluginNameWalk.walk(base, JS, null, List.of(), rel -> true);

        assertThat(relatives(base, empty)).containsExactly("lib/y.js", "web/static/z.js", "x.js");
        assertThat(relatives(base, absent)).containsExactly("lib/y.js", "web/static/z.js", "x.js");
    }

    @Test
    void symlinkEscapingTheProjectRootIsSkippedBeforeAccept() throws IOException {
        Path outside = touch(dir("outside"), "evil.js");
        Path base = dir("proj");
        touch(base, "ok.js");
        Path link = symlink(base.resolve("link.js"), outside);
        assertThat(Files.isSymbolicLink(link)).isTrue();
        assertThat(Files.isRegularFile(link)).isTrue();
        assertThat(link.toRealPath().startsWith(base.toRealPath())).isFalse();
        List<String> calls = new ArrayList<>();

        PluginNameWalk.Result result = PluginNameWalk.walk(base, JS, Set.of(), List.of(),
                recording(calls, rel -> true));

        assertThat(relatives(base, result)).containsExactly("ok.js");
        assertThat(calls).containsExactly("ok.js");
        // The escape is admitted by name, then dropped by the real-path filter.
        assertThat(result.admittedCount()).isEqualTo(2);
    }

    @Test
    void inProjectSymlinkToFileIsWalked() throws IOException {
        Path base = dir("proj");
        Path target = touch(base, "real/target.ftl");
        Path link = symlink(base.resolve("link.ftl"), target);
        assertThat(Files.isSymbolicLink(link)).isTrue();

        PluginNameWalk.Result result = PluginNameWalk.walk(base, FTL, Set.of(), List.of(), rel -> true);

        assertThat(relatives(base, result)).containsExactly("link.ftl", "real/target.ftl");
    }

    @Test
    void symlinkedDirectoryIsNotFollowed() throws IOException {
        Path base = dir("proj");
        touch(base, "other/web/a.js");
        Path link = symlink(base.resolve("web"), base.resolve("other/web"));
        assertThat(Files.isDirectory(link)).isTrue();

        PluginNameWalk.Result result = PluginNameWalk.walk(base, JS, Set.of(), List.of(), rel -> true);

        assertThat(relatives(base, result)).containsExactly("other/web/a.js");
    }

    @Test
    void acceptIsCalledOncePerCandidateInSortedOrder() throws IOException {
        Path base = dir("proj");
        List<String> sorted = List.of("a.ftl", "b.ftl", "c.ftl", "d.ftl", "p-q.ftl", "p/x.ftl", "s.ftl",
                "s/x.ftl", "t/x.ftl", "t0.ftl");
        for (int i = sorted.size() - 1; i >= 0; i--) {
            touch(base, sorted.get(i));   // created in reverse order
        }
        List<String> calls = new ArrayList<>();

        PluginNameWalk.Result result = PluginNameWalk.walk(base, FTL, Set.of(), List.of(),
                recording(calls, rel -> !rel.equals("c.ftl")));

        assertThat(calls).containsExactlyElementsOf(sorted);
        assertThat(relatives(base, result)).containsExactly("a.ftl", "b.ftl", "d.ftl", "p-q.ftl", "p/x.ftl",
                "s.ftl", "s/x.ftl", "t/x.ftl", "t0.ftl");
    }

    @Test
    void admittedCountIsTakenBeforeAccept() throws IOException {
        Path base = dir("proj");
        touch(base, "a.ftl");
        touch(base, "b/c.ftl");
        touch(base, "d/e/f.ftl");

        PluginNameWalk.Result result = PluginNameWalk.walk(base, FTL, Set.of(), List.of(), rel -> false);

        assertThat(result.acceptedFiles()).isEmpty();
        assertThat(result.admittedCount()).isEqualTo(3);
    }

    @Test
    void nonRegularAndNonMatchingEntriesAreIgnored() throws IOException {
        Path base = dir("proj");
        Files.createDirectories(base.resolve("x.ftl"));
        touch(base, "a/notes.txt");
        touch(base, "a/real.ftl");

        PluginNameWalk.Result result = PluginNameWalk.walk(base, FTL, Set.of(), List.of(), rel -> true);

        assertThat(relatives(base, result)).containsExactly("a/real.ftl");
        assertThat(result.admittedCount()).isEqualTo(1);
    }

    @Test
    void missingProjectRootYieldsEmptyResult() throws IOException {
        Path missing = tmp.resolve("nope");
        Path regularFile = touch(tmp, "root.ftl");
        List<String> calls = new ArrayList<>();

        PluginNameWalk.Result fromMissing = PluginNameWalk.walk(missing, FTL, Set.of(), List.of(),
                recording(calls, rel -> true));
        PluginNameWalk.Result fromFile = PluginNameWalk.walk(regularFile, FTL, Set.of(), List.of(),
                recording(calls, rel -> true));

        assertThat(fromMissing).isEqualTo(PluginNameWalk.Result.empty());
        assertThat(fromFile).isEqualTo(PluginNameWalk.Result.empty());
        assertThat(calls).isEmpty();
    }

    @Test
    void unreadableSubdirectoryDoesNotAbortWalk() throws IOException {
        Assumptions.assumeFalse(System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win"),
                "POSIX permissions are not available on Windows");
        Assumptions.assumeTrue(FileSystems.getDefault().supportedFileAttributeViews().contains("posix"),
                "the filesystem has no POSIX permissions");
        Assumptions.assumeFalse("root".equals(System.getProperty("user.name")),
                "root ignores directory permissions");
        Path base = dir("proj");
        touch(base, "locked/x.ftl");
        touch(base, "open/y.ftl");
        Path locked = base.resolve("locked");
        Set<PosixFilePermission> original = Files.getPosixFilePermissions(locked);
        Files.setPosixFilePermissions(locked, PosixFilePermissions.fromString("---------"));
        try {
            assertThat(Files.isReadable(locked)).isFalse();

            PluginNameWalk.Result result = PluginNameWalk.walk(base, FTL, Set.of(), List.of(), rel -> true);

            assertThat(relatives(base, result)).containsExactly("open/y.ftl");
        } finally {
            Files.setPosixFilePermissions(locked, original);
        }
    }

    @Test
    void symlinkedProjectRootYieldsEmptyResult() throws IOException {
        Path real = dir("real");
        touch(real, "a/x.ftl");
        Path rootLink = symlink(tmp.resolve("rootlink"), real);
        assertThat(Files.isDirectory(rootLink)).isTrue();
        List<String> calls = new ArrayList<>();

        PluginNameWalk.Result result = PluginNameWalk.walk(rootLink, FTL, Set.of(), List.of(),
                recording(calls, rel -> true));

        assertThat(result).isEqualTo(PluginNameWalk.Result.empty());
        assertThat(calls).isEmpty();
    }

    @Test
    void argumentValidation() throws IOException {
        Path base = dir("proj");
        touch(base, "a/x.ftl");

        assertThatThrownBy(() -> PluginNameWalk.walk(null, FTL, Set.of(), List.of(), rel -> true))
                .isInstanceOf(NullPointerException.class).hasMessageContaining("projectRoot");
        assertThatThrownBy(() -> PluginNameWalk.walk(base, null, Set.of(), List.of(), rel -> true))
                .isInstanceOf(NullPointerException.class).hasMessageContaining("fileNamePredicate");
        assertThatThrownBy(() -> PluginNameWalk.walk(base, FTL, Set.of(), List.of(), null))
                .isInstanceOf(NullPointerException.class).hasMessageContaining("accept");
        assertThatThrownBy(() -> PluginNameWalk.walk(base, FTL, Set.of(), List.of(Path.of("a")), rel -> true))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> PluginNameWalk.walk(base, FTL, Set.of(), Arrays.asList((Path) null),
                rel -> true))
                .isInstanceOf(IllegalArgumentException.class);
        PluginNameWalk.Result nullCollections = PluginNameWalk.walk(base, FTL, null, null, rel -> true);
        assertThat(relatives(base, nullCollections)).containsExactly("a/x.ftl");
    }

    @Test
    void resultIsImmutableAndRejectsNegativeCount() {
        List<Path> source = new ArrayList<>(List.of(Path.of("/a.ftl")));

        PluginNameWalk.Result result = new PluginNameWalk.Result(source, 1);
        source.add(Path.of("/b.ftl"));

        assertThat(result.acceptedFiles()).containsExactly(Path.of("/a.ftl"));
        assertThatThrownBy(() -> result.acceptedFiles().add(Path.of("/c.ftl")))
                .isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> new PluginNameWalk.Result(List.of(), -1))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(PluginNameWalk.Result.empty()).isEqualTo(new PluginNameWalk.Result(List.of(), 0));
    }

    private Path dir(String relative) throws IOException {
        return Files.createDirectories(tmp.resolve(relative));
    }

    private static Path touch(Path base, String relative) throws IOException {
        Path file = base.resolve(relative);
        Files.createDirectories(file.getParent());
        return Files.writeString(file, "content of " + relative);
    }

    private static Path symlink(Path link, Path target) {
        try {
            return Files.createSymbolicLink(link, target);
        } catch (IOException | UnsupportedOperationException ex) {
            Assumptions.abort("symbolic links are not supported here: " + ex);
            throw new AssertionError("unreachable");
        }
    }

    private static Path abs(Path base, String relative) {
        return base.toAbsolutePath().normalize().resolve(relative);
    }

    private static List<String> relatives(Path base, PluginNameWalk.Result result) {
        Path normalized = base.toAbsolutePath().normalize();
        return result.acceptedFiles().stream()
                .map(p -> normalized.relativize(p).toString().replace('\\', '/'))
                .toList();
    }

    private static Predicate<String> recording(List<String> calls, Predicate<String> verdict) {
        return rel -> {
            calls.add(rel);
            return verdict.test(rel);
        };
    }
}
