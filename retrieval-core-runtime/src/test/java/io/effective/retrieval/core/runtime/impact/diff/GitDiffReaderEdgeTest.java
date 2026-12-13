package io.effective.retrieval.core.runtime.impact.diff;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.DiffSeedRequest;
import io.effective.retrieval.core.runtime.impact.diff.GitDiffReader.FileContent;
import io.effective.retrieval.core.runtime.impact.diff.GitDiffReader.Outcome;
import io.effective.retrieval.core.runtime.impact.diff.GitDiffReader.Read;
import io.effective.retrieval.core.runtime.impact.diff.GitDiffReader.Refused;
import io.effective.retrieval.core.runtime.impact.diff.UnifiedDiffParser.FileDiff;
import io.effective.retrieval.core.runtime.impact.diff.UnifiedDiffParser.Hunk;
import io.effective.retrieval.core.runtime.impact.diff.UnifiedDiffParser.Kind;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 531 (FR-010..FR-012, plan D5): the git reader's refusal messages, argument vectors and bounds (driven by
 * a scripted launcher), and the real-repository shapes {@code GitDiffReaderTest} does not reach.
 */
class GitDiffReaderEdgeTest {

    private static final String V1 = "class A {\n  void a() {\n    one();\n  }\n}\n";
    private static final String V2 = "class A {\n  void a() {\n    two();\n  }\n}\n";
    private static final String V3 = "class A {\n  void a() {\n    three();\n  }\n}\n";
    private static final String BASE = "a".repeat(40);
    private static final String HEAD = "b".repeat(40);
    private static final String BAD_REF_MESSAGE = "A diff ref must be a non-empty revision with no whitespace, control "
            + "characters or leading '-'.";
    private static final String BAD_PATH_MESSAGE = "A diff path must be a project-relative path with no '..' segment, "
            + "no leading '/' or '-', and no control characters.";
    private static final String BASE_NOT_COMMIT = "The base ref does not name a commit in this repository.";
    private static final String DIFF_TEXT = """
            diff --git a/src/a/A.java b/src/a/A.java
            index 1111111..2222222 100644
            --- a/src/a/A.java
            +++ b/src/a/A.java
            @@ -3 +3 @@ class A {
            -x
            +y
            """;

    @TempDir
    Path dir;

    @Test
    void aFailingWorkTreeCheckReportsTheGitExitStatus() {
        Scripted launcher = new Scripted(exit(128));

        assertRefused(read(launcher, null, null, null), "impact.diff_unavailable",
                "The project root is not inside a git working tree (git exit status 128).");
    }

    @Test
    void aWorkTreeCheckAnsweringFalseIsUnavailableWithoutAnExitStatus() {
        Scripted launcher = new Scripted(ok("false\n"));

        assertRefused(read(launcher, null, null, null), "impact.diff_unavailable",
                "The project root is not inside a git working tree.");
        assertThat(launcher.commands).hasSize(1);
    }

    @Test
    void aVerifiedRefThatIsNotAFullLowercaseObjectIdIsABadRef() {
        for (String answer : List.of("a".repeat(39), "A".repeat(40), "g".repeat(40), "a".repeat(65), "")) {
            Scripted launcher = new Scripted(ok("true\n"), ok(answer + "\n"));

            assertRefused(read(launcher, "main", null, null), "impact.diff_bad_ref", BASE_NOT_COMMIT);
            assertThat(launcher.commands).as("processes for answer '%s'", answer).hasSize(2);
        }
    }

    @Test
    void aSha256ObjectIdIsAcceptedAsTheBaseCommit() {
        String sha256 = "c".repeat(64);
        Scripted launcher = new Scripted(ok("true\n"), ok(sha256 + "\n"), ok(""), ok(""));

        Read read = (Read) read(launcher, null, null, null);

        assertThat(read.baseCommit()).isEqualTo(sha256);
        assertThat(launcher.commands.get(2)).contains(sha256);
    }

    @Test
    void aHeadRefThatDoesNotVerifyIsRefusedBeforeTheDiff() {
        Scripted launcher = new Scripted(ok("true\n"), ok(BASE + "\n"), exit(1));

        assertRefused(read(launcher, "main", "topic", null), "impact.diff_bad_ref",
                "The head ref does not name a commit in this repository.");
        assertThat(launcher.commands).hasSize(3);
        assertThat(launcher.commands.get(2)).endsWith("topic^{commit}");
    }

    @Test
    void eachDiffFailureIsUnavailableAndNamesItsCause() {
        Map<ProcessLauncher.Result, String> cases = Map.of(
                exit(129), "git diff failed (exit status 129).",
                truncated(), "git diff output exceeded the size bound; narrow diffPaths.",
                timedOut(), "git diff timed out after 30 s.",
                startFailed(), "git could not be started (is it installed and on PATH?).");
        cases.forEach((result, message) -> {
            Scripted launcher = new Scripted(ok("true\n"), ok(BASE + "\n"), result);

            assertRefused(read(launcher, null, null, null), "impact.diff_unavailable", message);
            assertThat(launcher.commands).as("processes for %s", message).hasSize(3);
        });
    }

    @Test
    void anUntrackedListingFailureIsUnavailableAfterASuccessfulDiff() {
        Scripted launcher = new Scripted(ok("true\n"), ok(BASE + "\n"), ok(DIFF_TEXT), timedOut());

        assertRefused(read(launcher, null, null, null), "impact.diff_unavailable",
                "git ls-files timed out after 30 s.");
        assertThat(launcher.commands).hasSize(4);
    }

    @Test
    void aTwoCommitReadRunsExactlyTheseArgumentVectorsAndBounds() {
        Scripted launcher = new Scripted(ok("true\n"), ok(BASE + "\n"), ok(HEAD + "\n"), ok(DIFF_TEXT),
                ok("src/a/U.java\0.effective-retrieval/cache/x\0.effective-retrieval-notes\0"));
        GitDiffReader reader = new GitDiffReader(launcher, "/opt/git/bin/git");

        Read read = (Read) reader.read(dir, new DiffSeedRequest("v1", "v2", List.of("src/a", "docs")));

        List<String> prefix = List.of("/opt/git/bin/git", "-C", dir.toString(), "--no-pager", "-c",
                "core.quotepath=off", "-c", "diff.external=", "-c", "color.ui=never", "--literal-pathspecs");
        assertThat(launcher.commands).containsExactly(
                concat(prefix, "rev-parse", "--is-inside-work-tree"),
                concat(prefix, "rev-parse", "--verify", "--quiet", "--end-of-options", "v1^{commit}"),
                concat(prefix, "rev-parse", "--verify", "--quiet", "--end-of-options", "v2^{commit}"),
                concat(prefix, "diff", "--no-ext-diff", "--no-textconv", "--no-color", "--unified=0", "-M",
                        "--relative", "--src-prefix=a/", "--dst-prefix=b/", BASE, HEAD, "--", "src/a", "docs"),
                concat(prefix, "ls-files", "--others", "--exclude-standard", "-z", "--", "src/a", "docs"));
        assertThat(launcher.caps).containsExactly(1L << 20, 1L << 20, 1L << 20, 64L << 20, 64L << 20);
        assertThat(launcher.timeouts).containsOnly(Duration.ofSeconds(30)).hasSize(5);
        assertThat(launcher.stdins).containsOnlyNulls();
        assertThat(launcher.cwds).containsOnly(dir);
        assertThat(read.baseCommit()).isEqualTo(BASE);
        assertThat(read.headCommit()).isEqualTo(HEAD);
        assertThat(read.files()).containsExactly(
                new FileDiff("src/a/A.java", "src/a/A.java", Kind.TEXT, List.of(new Hunk(3, 1, 3, 1))));
        assertThat(read.untrackedCount()).isEqualTo(2);
        assertThat(read.untrackedPaths()).containsExactly("src/a/U.java", ".effective-retrieval-notes");
    }

    @Test
    void anOmittedBaseIsHeadAndAnOmittedHeadIsTheWorkingTreeWithNoSecondCommit() {
        Scripted launcher = new Scripted(ok("true\n"), ok(BASE + "\n"), ok(""), ok(""));

        Read read = (Read) read(launcher, null, null, null);

        assertThat(read.headCommit()).isEqualTo(GitDiffReader.WORKTREE);
        assertThat(launcher.commands.get(1)).endsWith("--end-of-options", "HEAD^{commit}");
        assertThat(launcher.commands.get(2)).endsWith("--dst-prefix=b/", BASE, "--");
        assertThat(launcher.commands.get(3)).endsWith("-z", "--");
        assertThat(read.files()).isEmpty();
        assertThat(read.untrackedCount()).isZero();
        assertThat(read.untrackedPaths()).isEmpty();
    }

    @Test
    void refValidationBoundaries() {
        assertThat(GitDiffReader.validRef("a".repeat(256))).isTrue();
        assertThat(GitDiffReader.validRef("a".repeat(257))).isFalse();
        assertThat(GitDiffReader.validRef("main~2")).isTrue();
        assertThat(GitDiffReader.validRef("HEAD@{1}")).isTrue();
        assertThat(GitDiffReader.validRef("feature/\u00e9t\u00e9")).isTrue();
        assertThat(GitDiffReader.validRef("main-")).isTrue();
        assertThat(GitDiffReader.validRef("a\u007fb")).isFalse();
        assertThat(GitDiffReader.validRef(null)).isFalse();
    }

    @Test
    void pathValidationBoundaries() {
        assertThat(GitDiffReader.validPath("a".repeat(4096))).isTrue();
        assertThat(GitDiffReader.validPath("a".repeat(4097))).isFalse();
        assertThat(GitDiffReader.validPath("a/..")).isFalse();
        assertThat(GitDiffReader.validPath("..")).isFalse();
        assertThat(GitDiffReader.validPath("..foo/bar..")).isTrue();
        assertThat(GitDiffReader.validPath("...")).isTrue();
        assertThat(GitDiffReader.validPath("a/./b")).isTrue();
        assertThat(GitDiffReader.validPath("a//b")).isTrue();
        assertThat(GitDiffReader.validPath("src/with space-x")).isTrue();
        assertThat(GitDiffReader.validPath("x\u007f")).isFalse();
        assertThat(GitDiffReader.validPath(null)).isFalse();
    }

    @Test
    void refusalsCarryTheirExactMessagesAndABadRefWinsOverABadPath() {
        assertRefused(read(new Scripted(), "-x", null, List.of("/abs")), "impact.diff_bad_ref", BAD_REF_MESSAGE);
        assertRefused(read(new Scripted(), null, "a\u007fb", null), "impact.diff_bad_ref", BAD_REF_MESSAGE);
        assertRefused(read(new Scripted(), null, null, List.of("src/ok", "src/../../x")), "impact.diff_bad_path",
                BAD_PATH_MESSAGE);
        assertRefused(read(new Scripted(), null, null, List.of("a/..")), "impact.diff_bad_path", BAD_PATH_MESSAGE);
    }

    @Test
    void theGitDirectoryItselfIsNotAWorkingTree() {
        TempGitRepo.init(dir).write("src/A.java", V1).commit("one");

        Outcome outcome = reader(CountingLauncher.system()).read(dir.resolve(".git"),
                new DiffSeedRequest(null, null, null));

        assertRefused(outcome, "impact.diff_unavailable", "The project root is not inside a git working tree.");
    }

    @Test
    void aRepositoryWithNoCommitsHasNoBaseCommit() {
        TempGitRepo.init(dir).write("src/A.java", V1);
        CountingLauncher launcher = CountingLauncher.system();

        Outcome outcome = reader(launcher).read(dir, new DiffSeedRequest(null, null, null));

        assertRefused(outcome, "impact.diff_bad_ref", BASE_NOT_COMMIT);
        assertThat(launcher.subcommands()).containsExactly("rev-parse", "rev-parse");
    }

    @Test
    void anAnnotatedTagBaseIsPeeledToItsCommit() {
        TempGitRepo repo = TempGitRepo.init(dir).write("src/A.java", V1);
        String commit = repo.commit("one");
        repo.git("tag", "-a", "v1", "-m", "release");
        String tagObject = repo.git("rev-parse", "v1").trim();
        repo.write("src/A.java", V2);

        Read read = (Read) reader(CountingLauncher.system()).read(dir, new DiffSeedRequest("v1", null, null));

        assertThat(read.baseCommit()).isEqualTo(commit).isNotEqualTo(tagObject);
        assertThat(read.files()).containsExactly(
                new FileDiff("src/A.java", "src/A.java", Kind.TEXT, List.of(new Hunk(3, 1, 3, 1))));
    }

    @Test
    void aPureRenameHasBothPathsNoHunksAndReadsNoContent() {
        TempGitRepo repo = TempGitRepo.init(dir).write("src/Old.java", V1);
        String first = repo.commit("one");
        repo.git("mv", "src/Old.java", "src/New.java");
        String second = repo.commit("two");
        CountingLauncher contentLauncher = CountingLauncher.system();

        Read read = (Read) reader(CountingLauncher.system()).read(dir, new DiffSeedRequest(first, second, null));
        Map<FileDiff, FileContent> contents = reader(contentLauncher).contents(dir, read).files();

        assertThat(read.files()).containsExactly(new FileDiff("src/Old.java", "src/New.java", Kind.TEXT, List.of()));
        assertThat(contents).isEmpty();
        assertThat(contentLauncher.calls()).isEmpty();
    }

    @Test
    void aFileDeletedFromTheWorkingTreeHasOnlyABaseSide() throws Exception {
        TempGitRepo repo = TempGitRepo.init(dir).write("src/A.java", V1);
        repo.commit("one");
        Files.delete(dir.resolve("src/A.java"));

        Read read = (Read) reader(CountingLauncher.system()).read(dir, new DiffSeedRequest(null, null, null));
        FileContent content = single(reader(CountingLauncher.system()).contents(dir, read).files());

        assertThat(read.files()).containsExactly(new FileDiff("src/A.java", null, Kind.TEXT,
                List.of(new Hunk(1, 5, 0, 0))));
        assertThat(utf8(content.base())).isEqualTo(V1);
        assertThat(content.head()).isNull();
        assertThat(content.tooLarge()).isFalse();
    }

    @Test
    void aFileAddedBetweenCommitsHasOnlyAHeadSide() {
        TempGitRepo repo = TempGitRepo.init(dir).write("src/A.java", V1);
        String first = repo.commit("one");
        repo.write("src/N.java", V2);
        String second = repo.commit("two");

        Read read = (Read) reader(CountingLauncher.system()).read(dir, new DiffSeedRequest(first, second, null));
        FileContent content = single(reader(CountingLauncher.system()).contents(dir, read).files());

        assertThat(read.files()).containsExactly(new FileDiff(null, "src/N.java", Kind.TEXT,
                List.of(new Hunk(0, 0, 1, 5))));
        assertThat(content.base()).isNull();
        assertThat(utf8(content.head())).isEqualTo(V2);
    }

    @Test
    void aSpacedNonAsciiPathIsReadUnquotedAndSelectableAsADiffPath() {
        Assumptions.assumeTrue("UTF-8".equalsIgnoreCase(System.getProperty("sun.jnu.encoding")),
                "531: non-ASCII file names need a UTF-8 file-name encoding");
        String path = "src/\u00dcn\u00ef code.java";
        TempGitRepo repo = TempGitRepo.init(dir).write(path, V1).write("src/A.java", V1);
        repo.commit("one");
        repo.write(path, V2).write("src/A.java", V2);

        Read read = (Read) reader(CountingLauncher.system()).read(dir, new DiffSeedRequest(null, null, List.of(path)));
        FileContent content = single(reader(CountingLauncher.system()).contents(dir, read).files());

        assertThat(read.files()).containsExactly(new FileDiff(path, path, Kind.TEXT, List.of(new Hunk(3, 1, 3, 1))));
        assertThat(utf8(content.base())).isEqualTo(V1);
        assertThat(utf8(content.head())).isEqualTo(V2);
    }

    @Test
    void diffPathsAreLiteralSoAGlobMatchesNothing() {
        TempGitRepo repo = TempGitRepo.init(dir).write("src/A.java", V1);
        repo.commit("one");
        repo.write("src/A.java", V2).write("src/U.java", V1);

        Read glob = (Read) reader(CountingLauncher.system()).read(dir,
                new DiffSeedRequest(null, null, List.of("src/*.java")));
        Read exact = (Read) reader(CountingLauncher.system()).read(dir,
                new DiffSeedRequest(null, null, List.of("src/A.java", "src/U.java")));

        assertThat(glob.files()).isEmpty();
        assertThat(glob.untrackedCount()).isZero();
        assertThat(exact.files()).extracting(FileDiff::newPath).containsExactly("src/A.java");
        assertThat(exact.untrackedPaths()).containsExactly("src/U.java");
    }

    @Test
    void untrackedListingSkipsTheWorkspaceAndIgnoredFilesButNotLookalikes() {
        TempGitRepo repo = TempGitRepo.init(dir).write("src/A.java", V1).write(".gitignore", "*.log\n");
        repo.commit("one");
        repo.write(".effective-retrieval/index/segments", "x").write(".effective-retrieval/x.bin", "x")
                .write(".effective-retrieval-notes.txt", "x").write("build.log", "x").write("new/U.java", V1);

        Read read = (Read) reader(CountingLauncher.system()).read(dir, new DiffSeedRequest(null, null, null));

        assertThat(read.untrackedCount()).isEqualTo(2);
        assertThat(read.untrackedPaths()).containsExactly(".effective-retrieval-notes.txt", "new/U.java");
    }

    @Test
    void aPathWithANewlineIsDiffedButNeverSentToTheBatchReader() {
        TempGitRepo repo = TempGitRepo.init(dir).write("src/A.java", V1).write("src/x\ny.java", V1);
        String head = repo.commit("one");
        repo.write("src/A.java", V2).write("src/x\ny.java", V2);
        CountingLauncher contentLauncher = CountingLauncher.system();

        Read read = (Read) reader(CountingLauncher.system()).read(dir, new DiffSeedRequest(null, null, null));
        Map<FileDiff, FileContent> contents = reader(contentLauncher).contents(dir, read).files();

        assertThat(read.files()).extracting(FileDiff::newPath).containsExactly("src/A.java", "src/x\ny.java");
        assertThat(contents.keySet()).extracting(FileDiff::newPath).containsExactly("src/A.java");
        assertThat(contentLauncher.calls()).extracting(c -> utf8(c.stdin()))
                .containsExactly(head + ":./src/A.java\n", head + ":./src/A.java\n");
    }

    @Test
    void aSubdirectoryRootReadsBothSidesRelativeToItself() {
        TempGitRepo repo = TempGitRepo.init(dir).write("sub/src/A.java", V1).write("src/A.java", "other\n");
        String first = repo.commit("one");
        repo.write("sub/src/A.java", V2);
        String second = repo.commit("two");
        repo.write("sub/src/A.java", V3);
        Path sub = dir.resolve("sub");

        Read commits = (Read) reader(CountingLauncher.system()).read(sub, new DiffSeedRequest(first, second, null));
        Read worktree = (Read) reader(CountingLauncher.system()).read(sub, new DiffSeedRequest(null, null, null));
        FileContent betweenCommits = single(reader(CountingLauncher.system()).contents(sub, commits).files());
        FileContent againstWorktree = single(reader(CountingLauncher.system()).contents(sub, worktree).files());

        assertThat(utf8(betweenCommits.base())).isEqualTo(V1);
        assertThat(utf8(betweenCommits.head())).isEqualTo(V2);
        assertThat(utf8(againstWorktree.base())).isEqualTo(V2);
        assertThat(utf8(againstWorktree.head())).isEqualTo(V3);
    }

    private Outcome read(ProcessLauncher launcher, String base, String head, List<String> paths) {
        return reader(launcher).read(dir, new DiffSeedRequest(base, head, paths));
    }

    private static GitDiffReader reader(ProcessLauncher launcher) {
        return new GitDiffReader(launcher, "git");
    }

    private static void assertRefused(Outcome outcome, String code, String message) {
        assertThat(outcome).isEqualTo(new Refused(code, message));
    }

    private static FileContent single(Map<FileDiff, FileContent> contents) {
        assertThat(contents).hasSize(1);
        return contents.values().iterator().next();
    }

    private static List<String> concat(List<String> prefix, String... rest) {
        List<String> out = new ArrayList<>(prefix);
        out.addAll(List.of(rest));
        return out;
    }

    private static ProcessLauncher.Result exit(int status) {
        return new ProcessLauncher.Result(status, new byte[0], false, false, false);
    }

    private static ProcessLauncher.Result timedOut() {
        return new ProcessLauncher.Result(-1, new byte[0], false, true, false);
    }

    private static ProcessLauncher.Result truncated() {
        return new ProcessLauncher.Result(-1, new byte[0], false, false, true);
    }

    private static ProcessLauncher.Result startFailed() {
        return new ProcessLauncher.Result(-1, new byte[0], true, false, false);
    }

    private static ProcessLauncher.Result ok(String stdout) {
        return new ProcessLauncher.Result(0, stdout.getBytes(StandardCharsets.UTF_8), false, false, false);
    }

    private static String utf8(byte[] bytes) {
        return bytes == null ? null : new String(bytes, StandardCharsets.UTF_8);
    }

    /** Answers each process with the next canned result and records what it was asked; an extra call fails. */
    @Test
    void aTruncatedBatchReadRefusesTheWholeReadInsteadOfLeavingFilesUnread() {
        Read read = editedWorkingTree();
        Intercepting launcher = new Intercepting("--batch", new ProcessLauncher.Result(-1, new byte[0], false, false,
                true));

        GitDiffReader.Contents contents = reader(launcher).contents(dir, read);

        assertThat(contents.refused()).isEqualTo(new Refused("impact.diff_unavailable",
                "git cat-file --batch output exceeded the size bound; narrow diffPaths."));
        assertThat(contents.files()).isEmpty();
    }

    @Test
    void aFailingSizeCheckRefusesTheReadAndNeverStartsTheBatchRead() {
        Read read = editedWorkingTree();
        Intercepting launcher = new Intercepting("--batch-check", exit(128));

        GitDiffReader.Contents contents = reader(launcher).contents(dir, read);

        assertThat(contents.refused()).isEqualTo(new Refused("impact.diff_unavailable",
                "git cat-file --batch-check failed (exit status 128)."));
        assertThat(contents.files()).isEmpty();
        assertThat(launcher.intercepted).hasSize(1);
        assertThat(launcher.delegate.calls()).isEmpty();
    }

    @Test
    void aBatchStreamThatEndsBeforeItsDeclaredBytesIsRefused() {
        Read read = editedWorkingTree();
        Intercepting launcher = new Intercepting("--batch", new ProcessLauncher.Result(0,
                (BASE + " blob 400\nclass A {").getBytes(StandardCharsets.UTF_8), false, false, false));

        GitDiffReader.Contents contents = reader(launcher).contents(dir, read);

        assertThat(contents.refused()).isEqualTo(new Refused("impact.diff_unavailable",
                "git cat-file --batch output ended before every object was read."));
    }

    @Test
    void aCompleteReadCarriesNoRefusal() {
        Read read = editedWorkingTree();

        GitDiffReader.Contents contents = reader(CountingLauncher.system()).contents(dir, read);

        assertThat(contents.refused()).isNull();
        assertThat(single(contents.files()).base()).isEqualTo(V1.getBytes(StandardCharsets.UTF_8));
        assertThat(single(contents.files()).head()).isEqualTo(V2.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void aTrackedFileReplacedByASymlinkOutOfTheRootIsNeverRead(@TempDir Path outside) throws Exception {
        TempGitRepo repo = TempGitRepo.init(dir).write("src/A.java", V1);
        repo.commit("one");
        Path secret = Files.writeString(outside.resolve("secret.txt"), "outside the project\n");
        Files.delete(dir.resolve("src/A.java"));
        Files.createSymbolicLink(dir.resolve("src/A.java"), secret);

        Read read = (Read) reader(CountingLauncher.system()).read(dir, new DiffSeedRequest(null, null, null));
        GitDiffReader.Contents contents = reader(CountingLauncher.system()).contents(dir, read);

        assertThat(contents.refused()).isNull();
        assertThat(contents.files().values()).isNotEmpty().allSatisfy(content ->
                assertThat(content.head()).isNull());
    }

    private Read editedWorkingTree() {
        TempGitRepo repo = TempGitRepo.init(dir).write("src/A.java", V1);
        repo.commit("one");
        repo.write("src/A.java", V2);
        return (Read) reader(CountingLauncher.system()).read(dir, new DiffSeedRequest(null, null, null));
    }

    /** Runs real git, except that the one call carrying {@code flag} is answered with a fixed result. */
    private static final class Intercepting implements ProcessLauncher {
        final CountingLauncher delegate = CountingLauncher.system();
        final List<List<String>> intercepted = new ArrayList<>();
        private final String flag;
        private final Result answer;

        Intercepting(String flag, Result answer) {
            this.flag = flag;
            this.answer = answer;
        }

        @Override
        public Result run(List<String> command, Path cwd, Map<String, String> env, byte[] stdin, Duration timeout,
                long maxStdoutBytes) {
            if (command.contains(flag)) {
                intercepted.add(List.copyOf(command));
                return answer;
            }
            return delegate.run(command, cwd, env, stdin, timeout, maxStdoutBytes);
        }
    }

    private static final class Scripted implements ProcessLauncher {
        private final Deque<Result> answers;
        final List<List<String>> commands = new ArrayList<>();
        final List<Path> cwds = new ArrayList<>();
        final List<Long> caps = new ArrayList<>();
        final List<Duration> timeouts = new ArrayList<>();
        final List<byte[]> stdins = new ArrayList<>();

        Scripted(Result... answers) {
            this.answers = new ArrayDeque<>(List.of(answers));
        }

        @Override
        public Result run(List<String> command, Path cwd, Map<String, String> env, byte[] stdin, Duration timeout,
                long maxStdoutBytes) {
            commands.add(List.copyOf(command));
            cwds.add(cwd);
            caps.add(maxStdoutBytes);
            timeouts.add(timeout);
            stdins.add(stdin);
            if (answers.isEmpty()) {
                throw new AssertionError("unexpected process: " + command);
            }
            return answers.poll();
        }
    }
}
