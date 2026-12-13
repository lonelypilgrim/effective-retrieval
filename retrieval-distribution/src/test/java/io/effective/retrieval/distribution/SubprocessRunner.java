package io.effective.retrieval.distribution;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Feature 291 (T1.3) — test-scope helper that resolves the shaded distribution jar + the running JVM's
 * own {@code java} launcher, and runs a CLI verb against the jar as a real OS subprocess (no shell,
 * absolute paths, bounded wait, deadlock-free stream capture). Used by {@link PackagedGraphOpsSmokeIT}
 * and covered directly by {@link SubprocessRunnerTest} (jar-resolver AC-002 cases).
 *
 * <p>Isolation is intentionally a real {@code -jar} subprocess, never an in-JVM {@code URLClassLoader}:
 * only a real launch exercises the served {@code Main-Class} dispatch, the merged
 * {@code META-INF/services}, and the exact packaged classpath (see {@link PackagedGraphOpsSmokeIT}'s
 * class Javadoc for the full fidelity rationale).
 */
final class SubprocessRunner {

    /** FR-010 part 2 — the linkage-error signature the honesty triad scans stdout/stderr for. */
    static final Pattern LINKAGE_ERROR_PATTERN = Pattern.compile(
            "NoClassDefFoundError|LinkageError|ClassNotFoundException|ExceptionInInitializerError");

    private static final long TIMEOUT_SECONDS = 60;

    /**
     * FR-003 — the JVM args forwarded to the packaged-jar subprocess, sourced from the failsafe-passed
     * {@code subprocess.jvm.args} system property (wired to the root pom's {@code ${lucene.jvm.args}} so a
     * future change there cannot silently desync served-runtime fidelity). Falls back to the current Lucene
     * flags when the property is absent (e.g. running the IT directly from an IDE, outside failsafe).
     */
    private static final List<String> DEFAULT_SUBPROCESS_JVM_ARGS =
            List.of("--add-modules", "jdk.incubator.vector", "--enable-native-access=ALL-UNNAMED");

    private SubprocessRunner() {
    }

    /** FR-003 — resolve the subprocess JVM args from {@code subprocess.jvm.args}, else the Lucene defaults. */
    static List<String> subprocessJvmArgs() {
        String raw = System.getProperty("subprocess.jvm.args");
        if (raw == null || raw.isBlank()) {
            return DEFAULT_SUBPROCESS_JVM_ARGS;
        }
        return List.of(raw.trim().split("\\s+"));
    }

    /** The captured outcome of one subprocess invocation. */
    record Result(int exitCode, String stdout, String stderr) {
        /** FR-010 part 2 — true if either stream carries a linkage-error signature. */
        boolean hasLinkageError() {
            return LINKAGE_ERROR_PATTERN.matcher(stdout).find() || LINKAGE_ERROR_PATTERN.matcher(stderr).find();
        }
    }

    /**
     * Locates the shaded distribution jar under {@code targetDir} (a build-tool-provided directory —
     * failsafe passes {@code distribution.target.dir} = {@code ${project.build.directory}}).
     * FR-007/AC-002 (INV-3, no silent skip): throws {@link AssertionError} — NEVER skips/assumes — when
     * zero or more than one non-classifier {@code retrieval-distribution-*.jar} matches, so the test can
     * never accidentally launch a non-shaded or stale artifact.
     */
    static Path resolveShadedJar(Path targetDir) {
        List<Path> matches;
        try (Stream<Path> entries = Files.list(targetDir)) {
            matches = entries
                    .filter(Files::isRegularFile)
                    .filter(p -> p.getFileName().toString().matches("retrieval-distribution-.*\\.jar"))
                    .filter(p -> !p.getFileName().toString().endsWith("-sources.jar"))
                    .filter(p -> !p.getFileName().toString().endsWith("-javadoc.jar"))
                    .toList();
        } catch (IOException ex) {
            throw new AssertionError("Unable to list distribution.target.dir " + targetDir + ": "
                    + ex.getMessage(), ex);
        }
        if (matches.isEmpty()) {
            throw new AssertionError("shaded distribution jar not found in " + targetDir
                    + " (expected retrieval-distribution-*.jar; run 'package' first)");
        }
        if (matches.size() > 1) {
            throw new AssertionError("ambiguous distribution jars in " + targetDir + ": " + matches
                    + " (refusing to guess which is the real shaded artifact)");
        }
        // FR-002: the subprocess is launched with an absolute jar path (distribution.target.dir may be a
        // build-tool-relative value); normalize so cwd can never change which artifact is launched.
        return matches.get(0).toAbsolutePath().normalize();
    }

    /**
     * Resolves the launcher of the currently running JVM ({@code ProcessHandle.current().info().command()}),
     * falling back to {@code <java.home>/bin/java} (FR-002). Absolute path; no shell is ever invoked.
     */
    static Path resolveJavaLauncher() {
        return ProcessHandle.current().info().command()
                .map(command -> Path.of(command).toAbsolutePath())
                .orElseGet(() -> Path.of(System.getProperty("java.home"), "bin", "java"));
    }

    /**
     * Launches {@code java --add-modules jdk.incubator.vector --enable-native-access=ALL-UNNAMED -jar
     * <jar> <verbArgs...>} as a shell-less subprocess (FR-001/FR-002/FR-003), with {@code env} merged
     * into the child's environment (FR-004), stdout/stderr redirected to distinct files so neither
     * stream's pipe buffer can deadlock the other (FR-005), a bounded {@code waitFor(60, SECONDS)}, and
     * a forced kill + failure with the captured output on timeout (FR-006). Never returns before the
     * subprocess has exited (FR-011 / macOS {@code @TempDir} cleanup safety).
     */
    static Result run(Path javaLauncher, Path jar, Map<String, String> env,
            Path stdoutFile, Path stderrFile, String... verbArgs) throws IOException, InterruptedException {
        return run(javaLauncher, jar, List.of(), env, null, null, stdoutFile, stderrFile, verbArgs);
    }

    /**
     * Feature 368 (T013) — the {@code -jar} launch with the four capabilities the SC-004 matrix needs:
     * {@code extraJvmArgs} appended AFTER {@link #subprocessJvmArgs()} and BEFORE {@code -jar} (a flag
     * after {@code -jar} is a program argument, not a JVM option); {@code stdinFile}, without which
     * {@code serve} never sees EOF and blocks to the 60 s timeout; {@code workingDir}, so an ancestor
     * {@code .effective-retrieval/} cannot bind an index and inject a freshness string into the frame a
     * digest is taken from; and {@link #clearInheritedLaunchVariables} before the caller's {@code env} is
     * merged.
     */
    static Result run(Path javaLauncher, Path jar, List<String> extraJvmArgs, Map<String, String> env,
            Path stdinFile, Path workingDir, Path stdoutFile, Path stderrFile, String... verbArgs)
            throws IOException, InterruptedException {
        List<String> command = new ArrayList<>();
        command.add(javaLauncher.toString());
        command.addAll(subprocessJvmArgs());
        command.addAll(extraJvmArgs);
        command.add("-jar");
        command.add(jar.toString());
        command.addAll(List.of(verbArgs));
        return launch(command, env, stdinFile, workingDir, stdoutFile, stderrFile);
    }

    /**
     * Feature 368 (T013, M2.0) — the NON-{@code -jar} run mode. {@link #run} hardcodes {@code -jar}
     * between the JVM args and the jar path, so no combination of the other capabilities can produce a
     * {@code -cp} launch of a different main class, and M2.0's structured arm is inexpressible without
     * this. {@code subprocessJvmArgs()} is passed here too: it resolves {@code ${lucene.jvm.args}}, and
     * without {@code --add-modules jdk.incubator.vector} the probe may not start at all. The classpath
     * order {@code <jar>:<test-classes>} is contract, not a detail — the shaded jar is what supplies
     * Jackson to the probe's JSON writer.
     */
    static Result runOnClasspath(Path javaLauncher, String classpath, String mainClass,
            List<String> extraJvmArgs, Map<String, String> env, Path stdinFile, Path workingDir,
            Path stdoutFile, Path stderrFile, String... programArgs)
            throws IOException, InterruptedException {
        List<String> command = new ArrayList<>();
        command.add(javaLauncher.toString());
        command.addAll(subprocessJvmArgs());
        command.addAll(extraJvmArgs);
        command.add("-cp");
        command.add(classpath);
        command.add(mainClass);
        command.addAll(List.of(programArgs));
        return launch(command, env, stdinFile, workingDir, stdoutFile, stderrFile);
    }

    /**
     * Feature 368 (T013) — REMOVES the four variables from the child before the caller's {@code env} is
     * merged. {@code pb.environment()} is the INHERITED map, so a host exporting any of the first three
     * rewrites cells (i)/(iv)/(vii) and puts {@code Picked up JAVA_TOOL_OPTIONS: …} on the stderr those
     * cells assert. {@code ER_JVM_GATE} fails differently and is the one the plan gate added: the
     * diagnostic arm is {@code java -jar <jar> diagnostics}, a CLI launch, so an inherited {@code strict}
     * turns every violating cell into exit {@code 3} — and FR-007 names global CI export as the normal
     * case. {@code EFFECTIVE_RETRIEVAL_ROOT} goes with them because M1 requires an UNBOUND root.
     */
    static void clearInheritedLaunchVariables(Map<String, String> environment) {
        environment.remove("JAVA_TOOL_OPTIONS");
        environment.remove("_JAVA_OPTIONS");
        environment.remove("JDK_JAVA_OPTIONS");
        environment.remove("ER_JVM_GATE");
        environment.remove("EFFECTIVE_RETRIEVAL_ROOT");
    }

    private static Result launch(List<String> command, Map<String, String> env, Path stdinFile,
            Path workingDir, Path stdoutFile, Path stderrFile) throws IOException, InterruptedException {
        ProcessBuilder pb = new ProcessBuilder(command);
        clearInheritedLaunchVariables(pb.environment());
        pb.environment().putAll(env);
        if (stdinFile != null) {
            pb.redirectInput(stdinFile.toFile());
        }
        if (workingDir != null) {
            pb.directory(workingDir.toFile());
        }
        pb.redirectOutput(stdoutFile.toFile());
        pb.redirectError(stderrFile.toFile());

        Process process = pb.start();
        boolean exited = process.waitFor(TIMEOUT_SECONDS, TimeUnit.SECONDS);
        if (!exited) {
            process.destroyForcibly();
            // Best-effort: the process may still be flushing when destroyed, but we must not wait
            // further (the 60s bound is absolute).
            throw new AssertionError("subprocess timed out after " + TIMEOUT_SECONDS + "s: " + command
                    + "\n--- stdout ---\n" + safeRead(stdoutFile) + "\n--- stderr ---\n" + safeRead(stderrFile));
        }
        return new Result(process.exitValue(), safeRead(stdoutFile), safeRead(stderrFile));
    }

    private static String safeRead(Path file) {
        try {
            return Files.exists(file) ? Files.readString(file, StandardCharsets.UTF_8) : "";
        } catch (IOException ex) {
            return "<unreadable: " + ex.getMessage() + ">";
        }
    }
}
