package io.effective.retrieval.core.runtime.impact.diff;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;

/**
 * Feature 531 (plan D5): the only way production code starts a process. {@link #system()} is the one class allowed
 * to touch {@link ProcessBuilder} ({@code ProcessLauncherConfinementTest}); tests inject a counting launcher.
 */
public interface ProcessLauncher {

    /**
     * The outcome of one process. {@code startFailed} means the executable could not be started (missing binary);
     * {@code timedOut} and {@code truncated} mean a bound fired and the output is incomplete.
     */
    record Result(int exitCode, byte[] stdout, boolean startFailed, boolean timedOut, boolean truncated) {
    }

    /**
     * Runs {@code command} (a fixed argument vector, never a shell line) in {@code cwd} with exactly {@code env} as
     * its environment, feeding {@code stdin} (may be null), bounded by {@code timeout} and {@code maxStdoutBytes}.
     */
    Result run(List<String> command, Path cwd, Map<String, String> env, byte[] stdin, Duration timeout,
            long maxStdoutBytes);

    /**
     * The production launcher: a direct {@link ProcessBuilder} with a cleared environment, stdout read on this thread
     * up to the cap, stderr drained and discarded, and the process destroyed on timeout or truncation.
     */
    static ProcessLauncher system() {
        return SystemLauncher.INSTANCE;
    }

    /** The one {@link ProcessBuilder} user in this module. */
    final class SystemLauncher implements ProcessLauncher {
        private static final SystemLauncher INSTANCE = new SystemLauncher();

        private SystemLauncher() {
        }

        @Override
        public Result run(List<String> command, Path cwd, Map<String, String> env, byte[] stdin, Duration timeout,
                long maxStdoutBytes) {
            ProcessBuilder builder = new ProcessBuilder(command).directory(cwd.toFile())
                    .redirectError(ProcessBuilder.Redirect.DISCARD);
            builder.environment().clear();
            builder.environment().putAll(env);
            if (stdin == null) {
                builder.redirectInput(ProcessBuilder.Redirect.from(new java.io.File("/dev/null")));
            }
            Process process;
            try {
                process = builder.start();
            } catch (java.io.IOException ex) {
                return new Result(-1, new byte[0], true, false, false);
            }
            java.util.concurrent.CompletableFuture<Void> feeder = stdin == null
                    ? java.util.concurrent.CompletableFuture.completedFuture(null)
                    : java.util.concurrent.CompletableFuture.runAsync(() -> {
                        try (java.io.OutputStream in = process.getOutputStream()) {
                            in.write(stdin);
                        } catch (java.io.IOException ignored) {
                            // The process exited before reading all of stdin; its exit status says why.
                        }
                    });
            java.util.concurrent.atomic.AtomicBoolean truncated = new java.util.concurrent.atomic.AtomicBoolean();
            java.util.concurrent.CompletableFuture<byte[]> reader = java.util.concurrent.CompletableFuture.supplyAsync(
                    () -> readBounded(process, maxStdoutBytes, truncated));
            long deadline = System.nanoTime() + timeout.toNanos();
            try {
                byte[] out = reader.get(timeout.toMillis(), java.util.concurrent.TimeUnit.MILLISECONDS);
                if (truncated.get()) {
                    process.destroyForcibly();
                    return new Result(-1, out, false, false, true);
                }
                long remaining = Math.max(1, (deadline - System.nanoTime()) / 1_000_000L);
                if (!process.waitFor(remaining, java.util.concurrent.TimeUnit.MILLISECONDS)) {
                    process.destroyForcibly();
                    return new Result(-1, out, false, true, false);
                }
                feeder.join();
                return new Result(process.exitValue(), out, false, false, false);
            } catch (java.util.concurrent.TimeoutException ex) {
                process.destroyForcibly();
                return new Result(-1, new byte[0], false, true, false);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                process.destroyForcibly();
                return new Result(-1, new byte[0], false, true, false);
            } catch (java.util.concurrent.ExecutionException ex) {
                process.destroyForcibly();
                return new Result(-1, new byte[0], true, false, false);
            }
        }

        private static byte[] readBounded(Process process, long max, java.util.concurrent.atomic.AtomicBoolean truncated) {
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            byte[] buffer = new byte[64 * 1024];
            try (java.io.InputStream in = process.getInputStream()) {
                int n;
                while ((n = in.read(buffer)) >= 0) {
                    if (out.size() + (long) n > max) {
                        out.write(buffer, 0, (int) Math.max(0, max - out.size()));
                        truncated.set(true);
                        break;
                    }
                    out.write(buffer, 0, n);
                }
            } catch (java.io.IOException ex) {
                throw new java.io.UncheckedIOException(ex);
            }
            return out.toByteArray();
        }
    }

    /** Long-lived, operator-controlled workers. Caller owns deadlines, protocol and teardown. */
    static Process startWorker(List<String> command,Path directory) throws java.io.IOException {
        var builder=new ProcessBuilder(List.copyOf(command)).directory(directory.toFile())
                .redirectInput(ProcessBuilder.Redirect.from(new java.io.File("/dev/null")))
                .redirectOutput(ProcessBuilder.Redirect.DISCARD).redirectError(ProcessBuilder.Redirect.DISCARD);
        builder.environment().clear();
        return builder.start();
    }
}
