package io.effective.retrieval.core.runtime.impact.diff;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.DiffSeedRequest;
import io.effective.retrieval.core.runtime.impact.diff.GitDiffReader.FileContent;
import io.effective.retrieval.core.runtime.impact.diff.GitDiffReader.Read;
import io.effective.retrieval.core.runtime.impact.diff.GitDiffReader.Refused;
import io.effective.retrieval.core.runtime.impact.diff.UnifiedDiffParser.FileDiff;
import io.effective.retrieval.core.runtime.impact.diff.UnifiedDiffParser.Hunk;
import io.effective.retrieval.core.runtime.impact.diff.UnifiedDiffParser.Kind;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Feature 531 (T010, FR-010..FR-012, plan D5): the git reader, on real temporary repositories. */
class GitDiffReaderTest {

    private static final String V1 = "class A {\n  void a() {\n    one();\n  }\n}\n";
    private static final String V2 = "class A {\n  void a() {\n    two();\n  }\n}\n";
    private static final String V3 = "class A {\n  void a() {\n    three();\n  }\n}\n";

    @TempDir
    Path dir;

    @Test
    void theWorkingTreeDefaultSeesStagedAndUnstagedEditsAgainstHead() {
        TempGitRepo repo = TempGitRepo.init(dir).write("src/A.java", V1).write("src/B.java", V1)
                .write("src/C.java", V1);
        String head = repo.commit("one");
        repo.write("src/A.java", V2).write("src/B.java", V2).write("src/C.java", V2);
        repo.git("add", "src/A.java", "src/C.java");
        repo.write("src/C.java", V3);

        Read read = (Read) reader(CountingLauncher.system()).read(dir, new DiffSeedRequest(null, null, null));

        assertThat(read.baseCommit()).isEqualTo(head);
        assertThat(read.headCommit()).isEqualTo("WORKTREE");
        assertThat(read.files()).extracting(FileDiff::newPath).containsExactly("src/A.java", "src/B.java",
                "src/C.java");
        assertThat(read.files()).allSatisfy(f -> assertThat(f.hunks()).containsExactly(new Hunk(3, 1, 3, 1)));
        assertThat(new String(read(repo, read, "src/C.java").head(), StandardCharsets.UTF_8)).isEqualTo(V3);
    }

    @Test
    void aHeadRefDiffsTwoCommitsAndReadsBothSidesFromThem() {
        TempGitRepo repo = TempGitRepo.init(dir).write("src/A.java", V1);
        String first = repo.commit("one");
        repo.write("src/A.java", V2);
        String second = repo.commit("two");
        repo.write("src/A.java", V3);

        Read read = (Read) reader(CountingLauncher.system()).read(dir, new DiffSeedRequest(first, second, null));

        assertThat(read.baseCommit()).isEqualTo(first);
        assertThat(read.headCommit()).isEqualTo(second);
        FileContent content = read(repo, read, "src/A.java");
        assertThat(new String(content.base(), StandardCharsets.UTF_8)).isEqualTo(V1);
        assertThat(new String(content.head(), StandardCharsets.UTF_8)).isEqualTo(V2);
    }

    @Test
    void pathsAreRelativeToAProjectRootInASubdirectory() {
        TempGitRepo repo = TempGitRepo.init(dir).write("sub/src/A.java", V1).write("other/B.java", V1);
        repo.commit("one");
        repo.write("sub/src/A.java", V2).write("other/B.java", V2);

        Read read = (Read) reader(CountingLauncher.system()).read(dir.resolve("sub"),
                new DiffSeedRequest(null, null, null));

        assertThat(read.files()).extracting(FileDiff::newPath).containsExactly("src/A.java");
    }

    @Test
    void diffPathsRestrictTheDiff() {
        TempGitRepo repo = TempGitRepo.init(dir).write("src/a/A.java", V1).write("src/b/B.java", V1);
        repo.commit("one");
        repo.write("src/a/A.java", V2).write("src/b/B.java", V2);

        Read read = (Read) reader(CountingLauncher.system()).read(dir,
                new DiffSeedRequest(null, null, List.of("src/b")));

        assertThat(read.files()).extracting(FileDiff::newPath).containsExactly("src/b/B.java");
    }

    @Test
    void aSyntacticallyBadRefStartsNoProcess() {
        for (String bad : List.of("", " ", "-x", "a b", "a\u0007b", "a\tb")) {
            CountingLauncher launcher = CountingLauncher.system();

            GitDiffReader.Outcome base = reader(launcher).read(dir, new DiffSeedRequest(bad, null, null));
            GitDiffReader.Outcome head = reader(launcher).read(dir, new DiffSeedRequest(null, bad, null));

            assertThat(base).isInstanceOf(Refused.class).extracting("code").isEqualTo("impact.diff_bad_ref");
            assertThat(head).isInstanceOf(Refused.class).extracting("code").isEqualTo("impact.diff_bad_ref");
            assertThat(launcher.calls()).as("processes for ref %s", bad).isEmpty();
        }
    }

    @Test
    void aBadDiffPathStartsNoProcess() {
        for (String bad : List.of("../x", "src/../../x", "/abs", "-foo", "a\u0000b", "a\u001bb", "")) {
            CountingLauncher launcher = CountingLauncher.system();

            GitDiffReader.Outcome outcome = reader(launcher).read(dir, new DiffSeedRequest(null, null, List.of(bad)));

            assertThat(outcome).isInstanceOf(Refused.class).extracting("code").isEqualTo("impact.diff_bad_path");
            assertThat(launcher.calls()).as("processes for path %s", bad).isEmpty();
        }
    }

    @Test
    void anUnknownWellFormedRefRunsOnlyTheVerification() {
        TempGitRepo.init(dir).write("src/A.java", V1).commit("one");
        CountingLauncher launcher = CountingLauncher.system();

        GitDiffReader.Outcome outcome = reader(launcher).read(dir, new DiffSeedRequest("no-such-ref", null, null));

        assertThat(outcome).isInstanceOf(Refused.class).extracting("code").isEqualTo("impact.diff_bad_ref");
        assertThat(launcher.subcommands()).containsExactly("rev-parse", "rev-parse");
        assertThat(launcher.calls().get(1).command()).contains("--verify", "--quiet", "--end-of-options",
                "no-such-ref^{commit}");
    }

    @Test
    void aDirectoryOutsideAnyRepositoryIsUnavailable() throws Exception {
        Path plain = Files.createDirectories(dir.resolve("plain"));

        GitDiffReader.Outcome outcome = reader(CountingLauncher.system()).read(plain,
                new DiffSeedRequest(null, null, null));

        assertThat(outcome).isInstanceOf(Refused.class).extracting("code").isEqualTo("impact.diff_unavailable");
    }

    @Test
    void aMissingGitBinaryIsUnavailable() {
        GitDiffReader reader = new GitDiffReader(CountingLauncher.system(), dir.resolve("no-git").toString());

        GitDiffReader.Outcome outcome = reader.read(dir, new DiffSeedRequest(null, null, null));

        assertThat(outcome).isInstanceOf(Refused.class).extracting("code").isEqualTo("impact.diff_unavailable");
    }

    @Test
    void aTimedOutProcessIsUnavailableAndNamesTheCause() {
        ProcessLauncher timesOut = (command, cwd, env, stdin, timeout, max) ->
                new ProcessLauncher.Result(-1, new byte[0], false, true, false);

        GitDiffReader.Outcome outcome = new GitDiffReader(timesOut, "git").read(dir,
                new DiffSeedRequest(null, null, null));

        assertThat(outcome).isInstanceOf(Refused.class);
        assertThat(((Refused) outcome).code()).isEqualTo("impact.diff_unavailable");
        assertThat(((Refused) outcome).message()).contains("timed out");
    }

    @Test
    void everyProcessGetsAScrubbedEnvironmentAndFixedGlobalOptions() {
        TempGitRepo repo = TempGitRepo.init(dir).write("src/A.java", V1);
        repo.commit("one");
        repo.write("src/A.java", V2);
        CountingLauncher launcher = CountingLauncher.system();

        Read read = (Read) reader(launcher).read(dir, new DiffSeedRequest(null, null, null));
        reader(launcher).contents(dir, read).files();

        assertThat(launcher.calls()).isNotEmpty().allSatisfy(call -> {
            assertThat(call.env().keySet()).filteredOn(k -> k.startsWith("GIT_"))
                    .containsExactlyInAnyOrder("GIT_PAGER", "GIT_TERMINAL_PROMPT", "GIT_OPTIONAL_LOCKS",
                            "GIT_CONFIG_NOSYSTEM", "GIT_NO_LAZY_FETCH");
            assertThat(call.env()).containsEntry("GIT_NO_LAZY_FETCH", "1");
            assertThat(call.env()).containsEntry("GIT_PAGER", "cat").containsEntry("LC_ALL", "C");
            assertThat(call.command().subList(0, 7)).containsExactly("git", "-C", dir.toString(), "--no-pager",
                    "-c", "core.quotepath=off", "-c");
        });
        assertThat(launcher.calls()).filteredOn(c -> c.command().contains("diff")).singleElement()
                .satisfies(call -> assertThat(call.command()).contains("--no-ext-diff", "--no-textconv",
                        "--no-color", "--unified=0", "-M", "--relative", "--"));
    }

    @Test
    void theSystemLauncherPassesExactlyTheGivenEnvironment() {
        ProcessLauncher.Result result = ProcessLauncher.system().run(List.of("env"), dir,
                Map.of("PATH", System.getenv().getOrDefault("PATH", "/usr/bin:/bin"), "ER531_ONLY", "1"), null,
                java.time.Duration.ofSeconds(10), 1 << 20);

        String env = new String(result.stdout(), StandardCharsets.UTF_8);
        assertThat(env).contains("ER531_ONLY=1").doesNotContain("GIT_DIR=").doesNotContain("HOME=");
    }

    @Test
    void untrackedFilesAreCountedAndTheFirstTwentyListed() {
        TempGitRepo repo = TempGitRepo.init(dir).write("src/A.java", V1);
        repo.commit("one");
        IntStream.range(0, 21).forEach(i -> repo.write(String.format("new/U%02d.java", i), V1));

        Read read = (Read) reader(CountingLauncher.system()).read(dir, new DiffSeedRequest(null, null, null));

        assertThat(read.files()).isEmpty();
        assertThat(read.untrackedCount()).isEqualTo(21);
        assertThat(read.untrackedPaths()).hasSize(20).startsWith("new/U00.java");
    }

    @Test
    void headerOnlyKindsAreNeverReadForContent() throws Exception {
        TempGitRepo repo = TempGitRepo.init(dir).write("run.sh", "echo a\n").writeBytes("img.bin", new byte[] {0, 1, 2});
        repo.commit("one");
        Files.setPosixFilePermissions(dir.resolve("run.sh"), PosixFilePermissions.fromString("rwxr-xr-x"));
        repo.writeBytes("img.bin", new byte[] {0, 3, 4});
        CountingLauncher launcher = CountingLauncher.system();

        Read read = (Read) reader(launcher).read(dir, new DiffSeedRequest(null, null, null));
        Map<FileDiff, FileContent> contents = reader(launcher).contents(dir, read).files();

        assertThat(read.files()).extracting(FileDiff::kind).containsExactly(Kind.BINARY, Kind.MODE_ONLY);
        assertThat(contents).isEmpty();
        assertThat(launcher.subcommands()).doesNotContain("cat-file");
    }

    @Test
    void aSideOverTheSizeBoundIsTooLargeAndNeverRead() {
        TempGitRepo repo = TempGitRepo.init(dir).write("src/A.java", V1);
        repo.commit("one");
        repo.write("src/A.java", V2 + "// padding to pass the lowered bound\n".repeat(4));
        CountingLauncher launcher = CountingLauncher.system();
        GitDiffReader reader = new GitDiffReader(launcher, "git", 64);

        Read read = (Read) reader.read(dir, new DiffSeedRequest(null, null, null));
        FileContent content = reader.contents(dir, read).files().values().iterator().next();

        assertThat(content.tooLarge()).isTrue();
        assertThat(content.base()).isNull();
        assertThat(content.head()).isNull();
        assertThat(launcher.calls()).noneMatch(c -> c.command().contains("--batch"));
    }

    private static GitDiffReader reader(ProcessLauncher launcher) {
        return new GitDiffReader(launcher, "git");
    }

    private FileContent read(TempGitRepo repo, Read read, String path) {
        Map<FileDiff, FileContent> contents = reader(CountingLauncher.system()).contents(repo.root(), read).files();
        return contents.entrySet().stream().filter(e -> path.equals(e.getKey().newPath())).findFirst()
                .orElseThrow().getValue();
    }
}
