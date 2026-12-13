package io.effective.retrieval.core.runtime.impact.diff;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Assumptions;

/** Feature 531: a real temporary git repository for the diff tests (set up outside the launcher under test). */
public final class TempGitRepo {

    private final Path root;

    private TempGitRepo(Path root) {
        this.root = root;
    }

    /** Skips the calling test with a named reason only when {@code git --version} cannot run. */
    public static TempGitRepo init(Path root) {
        Assumptions.assumeTrue(gitAvailable(), "531: git --version failed; the git-backed diff tests need git");
        try {
            Files.createDirectories(root);
        } catch (IOException ex) {
            throw new IllegalStateException(ex);
        }
        TempGitRepo repo = new TempGitRepo(root);
        repo.git("init", "-q", "-b", "main");
        repo.git("config", "user.email", "fixture@example.invalid");
        repo.git("config", "user.name", "fixture");
        repo.git("config", "commit.gpgsign", "false");
        return repo;
    }

    public Path root() {
        return root;
    }

    public TempGitRepo write(String path, String content) {
        try {
            Path file = root.resolve(path);
            Files.createDirectories(file.getParent());
            Files.writeString(file, content, StandardCharsets.UTF_8);
            return this;
        } catch (IOException ex) {
            throw new IllegalStateException(ex);
        }
    }

    public TempGitRepo writeBytes(String path, byte[] content) {
        try {
            Path file = root.resolve(path);
            Files.createDirectories(file.getParent());
            Files.write(file, content);
            return this;
        } catch (IOException ex) {
            throw new IllegalStateException(ex);
        }
    }

    /** Stages everything and commits; returns the new commit id. */
    public String commit(String message) {
        git("add", "-A");
        git("commit", "-q", "-m", message);
        return git("rev-parse", "HEAD").trim();
    }

    public String git(String... args) {
        List<String> command = new ArrayList<>(List.of("git", "-C", root.toString()));
        command.addAll(List.of(args));
        try {
            ProcessBuilder builder = new ProcessBuilder(command).redirectErrorStream(true);
            builder.environment().keySet().removeIf(key -> key.startsWith("GIT_"));
            builder.environment().put("HOME", root.toString());
            builder.environment().put("GIT_CONFIG_NOSYSTEM", "1");
            builder.environment().put("LC_ALL", "C");
            Process process = builder.start();
            String out = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            if (process.waitFor() != 0) {
                throw new IllegalStateException("git " + String.join(" ", args) + " failed: " + out);
            }
            return out;
        } catch (IOException ex) {
            throw new IllegalStateException(ex);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(ex);
        }
    }

    private static boolean gitAvailable() {
        try {
            Process process = new ProcessBuilder("git", "--version").redirectErrorStream(true).start();
            process.getInputStream().readAllBytes();
            return process.waitFor() == 0;
        } catch (IOException ex) {
            return false;
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return false;
        }
    }
}
