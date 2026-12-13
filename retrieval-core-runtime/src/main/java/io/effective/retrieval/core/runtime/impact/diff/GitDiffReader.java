package io.effective.retrieval.core.runtime.impact.diff;

import io.effective.retrieval.core.api.model.DiffSeedRequest;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Feature 531 (FR-010..FR-012, plan D5): reads the local git diff for a {@code seedsFromDiff} request, read-only,
 * through an injected {@link ProcessLauncher} (never a shell, a scrubbed environment, validated refs and paths).
 */
public final class GitDiffReader {

    /** A refusal (code and cause) or a diff that was read. */
    public sealed interface Outcome permits Refused, Read {
    }

    /** {@code impact.diff_bad_ref}, {@code impact.diff_bad_path} or {@code impact.diff_unavailable}. */
    public record Refused(String code, String message) implements Outcome {
    }

    /**
     * A diff: the resolved base commit, the head commit ({@code null} = the working tree), the changed files, and
     * the untracked count with at most 20 untracked paths.
     */
    public record Read(String baseCommit, String headCommit, List<UnifiedDiffParser.FileDiff> files,
            int untrackedCount, List<String> untrackedPaths) implements Outcome {
        public Read {
            files = List.copyOf(files);
            untrackedPaths = List.copyOf(untrackedPaths);
        }
    }

    /** One text file's two sides ({@code null} when that side does not exist), or {@code tooLarge}. */
    public record FileContent(byte[] base, byte[] head, boolean tooLarge) {
    }

    /**
     * The read contents, or the refusal of a {@code cat-file} step that failed, timed out or overran its bound.
     * A refused read never reaches the side rule, so it is {@code impact.diff_unavailable}, never {@code STALE_FILE}.
     */
    public record Contents(Map<UnifiedDiffParser.FileDiff, FileContent> files, Refused refused) {
        static Contents of(Map<UnifiedDiffParser.FileDiff, FileContent> files) {
            return new Contents(files, null);
        }

        static Contents refusedBy(Refused refused) {
            return new Contents(Map.of(), refused);
        }
    }

    private final ProcessLauncher launcher;
    private final String gitExecutable;

    /** A side larger than this is {@code TOO_LARGE} and never read (FR-013, plan D5). */
    public static final long MAX_SIDE_BYTES = 16L * 1024 * 1024;

    private final long maxSideBytes;

    public GitDiffReader(ProcessLauncher launcher, String gitExecutable) {
        this(launcher, gitExecutable, MAX_SIDE_BYTES);
    }

    /** Tests lower {@code maxSideBytes} to reach {@code TOO_LARGE} without a 16 MB fixture. */
    public GitDiffReader(ProcessLauncher launcher, String gitExecutable, long maxSideBytes) {
        this.launcher = launcher;
        this.gitExecutable = gitExecutable;
        this.maxSideBytes = maxSideBytes;
    }

    /** {@code headCommit} of a diff against the working tree. */
    public static final String WORKTREE = "WORKTREE";

    static final String BAD_REF = "impact.diff_bad_ref";
    static final String BAD_PATH = "impact.diff_bad_path";
    static final String UNAVAILABLE = "impact.diff_unavailable";

    private static final Duration TIMEOUT = Duration.ofSeconds(30);
    private static final long MAX_DIFF_BYTES = 64L * 1024 * 1024;
    private static final long MAX_SMALL_BYTES = 1024L * 1024;
    private static final int UNTRACKED_LISTED = 20;
    /** The index workspace under the project root; never reported as untracked. */
    private static final String WORKSPACE_DIR = ".effective-retrieval/";

    /**
     * FR-010..FR-012: validates the refs and paths without a process, checks the repository, verifies each ref, then
     * reads the diff and the untracked list.
     */
    public Outcome read(Path projectRoot, DiffSeedRequest request) {
        String baseRef = request.baseRef() == null ? "HEAD" : request.baseRef();
        String headRef = request.headRef();
        if (!validRef(baseRef) || (headRef != null && !validRef(headRef))) {
            return new Refused(BAD_REF, "A diff ref must be a non-empty revision with no whitespace, control "
                    + "characters or leading '-'.");
        }
        List<String> paths = request.diffPaths() == null ? List.of() : request.diffPaths();
        for (String path : paths) {
            if (!validPath(path)) {
                return new Refused(BAD_PATH, "A diff path must be a project-relative path with no '..' segment, no "
                        + "leading '/' or '-', and no control characters.");
            }
        }
        ProcessLauncher.Result inside = git(projectRoot, List.of("rev-parse", "--is-inside-work-tree"), null,
                MAX_SMALL_BYTES);
        Refused failed = failure(inside, "rev-parse");
        if (failed != null) {
            return failed.code().equals(UNAVAILABLE) && !inside.startFailed() && !inside.timedOut() && !inside.truncated()
                    ? new Refused(UNAVAILABLE, "The project root is not inside a git working tree (git exit status "
                            + inside.exitCode() + ").")
                    : failed;
        }
        if (!"true".equals(text(inside).trim())) {
            return new Refused(UNAVAILABLE, "The project root is not inside a git working tree.");
        }
        String baseCommit = verify(projectRoot, baseRef);
        if (baseCommit == null) {
            return new Refused(BAD_REF, "The base ref does not name a commit in this repository.");
        }
        String headCommit = WORKTREE;
        if (headRef != null) {
            headCommit = verify(projectRoot, headRef);
            if (headCommit == null) {
                return new Refused(BAD_REF, "The head ref does not name a commit in this repository.");
            }
        }
        List<String> diff = new ArrayList<>(List.of("diff", "--no-ext-diff", "--no-textconv", "--no-color",
                "--unified=0", "-M", "--relative", "--src-prefix=a/", "--dst-prefix=b/", baseCommit));
        if (headRef != null) {
            diff.add(headCommit);
        }
        diff.add("--");
        diff.addAll(paths);
        ProcessLauncher.Result diffResult = git(projectRoot, diff, null, MAX_DIFF_BYTES);
        Refused diffFailed = failure(diffResult, "diff");
        if (diffFailed != null) {
            return diffFailed;
        }
        List<UnifiedDiffParser.FileDiff> files = UnifiedDiffParser.parse(text(diffResult));
        List<String> lsFiles = new ArrayList<>(List.of("ls-files", "--others", "--exclude-standard", "-z", "--"));
        lsFiles.addAll(paths);
        ProcessLauncher.Result untracked = git(projectRoot, lsFiles, null, MAX_DIFF_BYTES);
        Refused untrackedFailed = failure(untracked, "ls-files");
        if (untrackedFailed != null) {
            return untrackedFailed;
        }
        List<String> untrackedPaths = new ArrayList<>();
        int untrackedCount = 0;
        for (String path : text(untracked).split("\0")) {
            if (path.isEmpty() || path.startsWith(WORKSPACE_DIR)) {
                continue;
            }
            untrackedCount++;
            if (untrackedPaths.size() < UNTRACKED_LISTED) {
                untrackedPaths.add(path);
            }
        }
        return new Read(baseCommit, headCommit, files, untrackedCount, untrackedPaths);
    }

    /**
     * The contents of the read diff's {@code TEXT} files that have hunks, keyed by file. Sizes are checked first; a
     * side over the bound is {@code tooLarge} and neither side is read. A {@code cat-file} step that fails, times out
     * or overruns its output bound refuses the whole read ({@link Contents#refused()}): its files were never read, so
     * the side rule must not call them stale.
     */
    public Contents contents(Path projectRoot, Read read) {
        List<UnifiedDiffParser.FileDiff> text = new ArrayList<>();
        for (UnifiedDiffParser.FileDiff file : read.files()) {
            if (file.kind() == UnifiedDiffParser.Kind.TEXT && !file.hunks().isEmpty() && batchSafe(file)) {
                text.add(file);
            }
        }
        Map<UnifiedDiffParser.FileDiff, FileContent> out = new LinkedHashMap<>();
        if (text.isEmpty()) {
            return Contents.of(out);
        }
        boolean worktree = WORKTREE.equals(read.headCommit());
        List<String> objects = new ArrayList<>();
        for (UnifiedDiffParser.FileDiff file : text) {
            objects.add(file.oldPath() == null ? null : read.baseCommit() + ":./" + file.oldPath());
            objects.add(worktree || file.newPath() == null ? null : read.headCommit() + ":./" + file.newPath());
        }
        List<Long> sizes = new ArrayList<>();
        Refused sizeFailure = sizes(projectRoot, objects, sizes);
        if (sizeFailure != null) {
            return Contents.refusedBy(sizeFailure);
        }
        List<String> toRead = new ArrayList<>();
        List<UnifiedDiffParser.FileDiff> readable = new ArrayList<>();
        List<Long> worktreeSizes = new ArrayList<>();
        for (int i = 0; i < text.size(); i++) {
            UnifiedDiffParser.FileDiff file = text.get(i);
            long baseSize = sizes.get(2 * i);
            long headSize = worktree ? worktreeSize(projectRoot, file.newPath()) : sizes.get(2 * i + 1);
            if (baseSize > maxSideBytes || headSize > maxSideBytes) {
                out.put(file, new FileContent(null, null, true));
                continue;
            }
            readable.add(file);
            worktreeSizes.add(headSize);
            if (objects.get(2 * i) != null && baseSize >= 0) {
                toRead.add(objects.get(2 * i));
            }
            if (objects.get(2 * i + 1) != null && headSize >= 0) {
                toRead.add(objects.get(2 * i + 1));
            }
        }
        Map<String, byte[]> blobs = new LinkedHashMap<>();
        Refused blobFailure = toRead.isEmpty() ? null : blobs(projectRoot, toRead, blobs);
        if (blobFailure != null) {
            return Contents.refusedBy(blobFailure);
        }
        for (int i = 0; i < readable.size(); i++) {
            UnifiedDiffParser.FileDiff file = readable.get(i);
            int index = text.indexOf(file);
            byte[] base = objects.get(2 * index) == null ? null : blobs.get(objects.get(2 * index));
            byte[] head = worktree ? worktreeBytes(projectRoot, file.newPath(), worktreeSizes.get(i))
                    : objects.get(2 * index + 1) == null ? null : blobs.get(objects.get(2 * index + 1));
            out.put(file, new FileContent(base, head, false));
        }
        return Contents.of(out);
    }

    /**
     * Fills {@code sizes} from {@code cat-file --batch-check}, {@code -1} for a missing object or a side that does not
     * exist; returns the refusal when the step fails.
     */
    private Refused sizes(Path projectRoot, List<String> objects, List<Long> sizes) {
        StringBuilder input = new StringBuilder();
        for (String object : objects) {
            if (object != null) {
                input.append(object).append('\n');
            }
        }
        if (input.isEmpty()) {
            objects.forEach(o -> sizes.add(-1L));
            return null;
        }
        ProcessLauncher.Result result = git(projectRoot, List.of("cat-file", "--batch-check"),
                input.toString().getBytes(StandardCharsets.UTF_8), MAX_DIFF_BYTES);
        Refused failed = failure(result, "cat-file --batch-check");
        if (failed != null) {
            return failed;
        }
        String[] lines = text(result).split("\n");
        int line = 0;
        for (String object : objects) {
            if (object == null) {
                sizes.add(-1L);
                continue;
            }
            String answer = line < lines.length ? lines[line++] : "";
            String[] fields = answer.split(" ");
            sizes.add(fields.length == 3 && fields[1].equals("blob") ? Long.parseLong(fields[2]) : -1L);
        }
        return null;
    }

    /**
     * Fills {@code out} from one {@code cat-file --batch} stream ({@code <oid> blob <size>\n<bytes>\n} per object, or
     * {@code missing}); returns the refusal when the step fails, times out or overruns its bound.
     */
    private Refused blobs(Path projectRoot, List<String> objects, Map<String, byte[]> out) {
        StringBuilder input = new StringBuilder();
        objects.forEach(o -> input.append(o).append('\n'));
        ProcessLauncher.Result result = git(projectRoot, List.of("cat-file", "--batch"),
                input.toString().getBytes(StandardCharsets.UTF_8), MAX_DIFF_BYTES + objects.size() * 128L);
        Refused failed = failure(result, "cat-file --batch");
        if (failed != null) {
            return failed;
        }
        byte[] stream = result.stdout();
        int at = 0;
        for (String object : objects) {
            int newline = indexOf(stream, (byte) '\n', at);
            if (newline < 0) {
                return new Refused(UNAVAILABLE, "git cat-file --batch output ended before every object was read.");
            }
            String[] header = new String(stream, at, newline - at, StandardCharsets.UTF_8).split(" ");
            at = newline + 1;
            if (header.length != 3 || header[2].isEmpty() || !header[2].chars().allMatch(Character::isDigit)) {
                continue; // "<name> missing" (a name may contain spaces): no content follows
            }
            int size = Integer.parseInt(header[2]);
            if (at + size > stream.length) {
                return new Refused(UNAVAILABLE, "git cat-file --batch output ended before every object was read.");
            }
            if (header[1].equals("blob")) {
                out.put(object, java.util.Arrays.copyOfRange(stream, at, at + size));
            }
            at += size + 1;
        }
        return null;
    }

    private static int indexOf(byte[] bytes, byte value, int from) {
        for (int i = from; i < bytes.length; i++) {
            if (bytes[i] == value) {
                return i;
            }
        }
        return -1;
    }

    /** The working-tree file's size, {@code -1} when it is absent, not a regular file, or resolves outside the root. */
    private static long worktreeSize(Path projectRoot, String path) {
        Path file = worktreeFile(projectRoot, path);
        try {
            return file == null ? -1 : Files.size(file);
        } catch (IOException ex) {
            return -1;
        }
    }

    private static byte[] worktreeBytes(Path projectRoot, String path, long size) {
        Path file = size < 0 ? null : worktreeFile(projectRoot, path);
        try {
            return file == null ? null : Files.readAllBytes(file);
        } catch (IOException ex) {
            return null;
        }
    }

    private static Path worktreeFile(Path projectRoot, String path) {
        if (path == null) {
            return null;
        }
        try {
            Path root = projectRoot.toRealPath();
            Path file = root.resolve(path).normalize();
            if (!file.startsWith(root) || !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)
                    || !file.toRealPath().startsWith(root)) {
                return null;
            }
            return file;
        } catch (IOException ex) {
            return null;
        }
    }

    /** A path that cannot be written on one {@code cat-file} input line is never read. */
    private static boolean batchSafe(UnifiedDiffParser.FileDiff file) {
        return (file.oldPath() == null || file.oldPath().indexOf('\n') < 0)
                && (file.newPath() == null || file.newPath().indexOf('\n') < 0);
    }

    private String verify(Path projectRoot, String ref) {
        ProcessLauncher.Result result = git(projectRoot,
                List.of("rev-parse", "--verify", "--quiet", "--end-of-options", ref + "^{commit}"), null,
                MAX_SMALL_BYTES);
        if (result.startFailed() || result.timedOut() || result.truncated() || result.exitCode() != 0) {
            return null;
        }
        String commit = text(result).trim();
        return commit.matches("[0-9a-f]{40,64}") ? commit : null;
    }

    private ProcessLauncher.Result git(Path projectRoot, List<String> arguments, byte[] stdin, long maxStdout) {
        List<String> command = new ArrayList<>(List.of(gitExecutable, "-C", projectRoot.toString(), "--no-pager",
                "-c", "core.quotepath=off", "-c", "diff.external=", "-c", "color.ui=never", "--literal-pathspecs"));
        command.addAll(arguments);
        return launcher.run(command, projectRoot, environment(), stdin, TIMEOUT, maxStdout);
    }

    /** A {@code null} result is success; otherwise the coded refusal naming the cause (never the environment). */
    private static Refused failure(ProcessLauncher.Result result, String step) {
        if (result.startFailed()) {
            return new Refused(UNAVAILABLE, "git could not be started (is it installed and on PATH?).");
        }
        if (result.timedOut()) {
            return new Refused(UNAVAILABLE, "git " + step + " timed out after " + TIMEOUT.toSeconds() + " s.");
        }
        if (result.truncated()) {
            return new Refused(UNAVAILABLE, "git " + step + " output exceeded the size bound; narrow diffPaths.");
        }
        if (result.exitCode() != 0) {
            return new Refused(UNAVAILABLE, "git " + step + " failed (exit status " + result.exitCode() + ").");
        }
        return null;
    }

    /** No inherited {@code GIT_*} variable; only {@code PATH} is kept from the parent environment. */
    static Map<String, String> environment() {
        Map<String, String> env = new LinkedHashMap<>();
        String path = System.getenv("PATH");
        env.put("PATH", path == null ? "/usr/local/bin:/usr/bin:/bin" : path);
        env.put("GIT_PAGER", "cat");
        env.put("GIT_TERMINAL_PROMPT", "0");
        env.put("GIT_OPTIONAL_LOCKS", "0");
        env.put("GIT_CONFIG_NOSYSTEM", "1");
        // Local-first: in a partial clone, a missing blob is unreadable (an honest refusal), never fetched.
        env.put("GIT_NO_LAZY_FETCH", "1");
        env.put("LC_ALL", "C");
        return env;
    }

    static boolean validRef(String ref) {
        if (ref == null || ref.isEmpty() || ref.length() > 256 || ref.charAt(0) == '-') {
            return false;
        }
        for (int i = 0; i < ref.length(); i++) {
            char c = ref.charAt(i);
            if (c <= ' ' || c == 0x7f) {
                return false;
            }
        }
        return true;
    }

    static boolean validPath(String path) {
        if (path == null || path.isEmpty() || path.startsWith("/") || path.startsWith("-") || path.length() > 4096) {
            return false;
        }
        for (int i = 0; i < path.length(); i++) {
            char c = path.charAt(i);
            if (c < ' ' || c == 0x7f) {
                return false;
            }
        }
        for (String segment : path.split("/", -1)) {
            if (segment.equals("..")) {
                return false;
            }
        }
        return true;
    }

    private static String text(ProcessLauncher.Result result) {
        return new String(result.stdout(), StandardCharsets.UTF_8);
    }
}
