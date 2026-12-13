package io.effective.retrieval.core.runtime.impact.diff;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 531 (plan D5): the production {@link ProcessLauncher#system()} on real processes. Every command is a fixed
 * argument vector; {@code /bin/sh -c} only supplies the child's behaviour.
 */
@EnabledOnOs({OS.LINUX, OS.MAC})
class SystemProcessLauncherTest {

    private static final Duration TEN_SECONDS = Duration.ofSeconds(10);
    private static final long ONE_MIB = 1L << 20;

    @TempDir
    Path dir;

    @Test
    void theExitStatusIsPassedThroughWithTheStdoutWritten() {
        ProcessLauncher.Result result = sh("printf out; exit 7", null, TEN_SECONDS, ONE_MIB);

        assertThat(result.exitCode()).isEqualTo(7);
        assertThat(text(result)).isEqualTo("out");
        assertFlags(result, false, false, false);
    }

    @Test
    void aProcessKilledByASignalReportsTheShellConventionStatus() {
        ProcessLauncher.Result result = sh("kill -9 $$", null, TEN_SECONDS, ONE_MIB);

        assertThat(result.exitCode()).isEqualTo(128 + 9);
        assertFlags(result, false, false, false);
    }

    @Test
    void stdoutBytesArriveExactlyIncludingNulAndHighBytes() {
        ProcessLauncher.Result result = sh("printf '\\000\\001\\377A'", null, TEN_SECONDS, ONE_MIB);

        assertThat(result.exitCode()).isZero();
        assertThat(result.stdout()).containsExactly(new byte[] {0, 1, (byte) 0xff, 'A'});
    }

    @Test
    void stdinIsFedToTheProcessAndEchoedBack() {
        byte[] input = "line one\nline two\n".getBytes(StandardCharsets.UTF_8);

        ProcessLauncher.Result result = sh("cat", input, TEN_SECONDS, ONE_MIB);

        assertThat(result.exitCode()).isZero();
        assertThat(result.stdout()).containsExactly(input);
    }

    @Test
    void aStdinLargerThanAPipeBufferIsFedWhileStdoutIsReadWithoutDeadlock() {
        byte[] input = new byte[(int) ONE_MIB];
        for (int i = 0; i < input.length; i++) {
            input[i] = (byte) (i % 251);
        }

        ProcessLauncher.Result result = sh("cat", input, TEN_SECONDS, 2 * ONE_MIB);

        assertThat(result.exitCode()).isZero();
        assertThat(result.stdout().length).isEqualTo(input.length);
        assertThat(Arrays.equals(result.stdout(), input)).isTrue();
        assertFlags(result, false, false, false);
    }

    @Test
    void aProcessThatIgnoresItsStdinStillReportsItsOwnExitStatus() {
        byte[] input = new byte[(int) (4 * ONE_MIB)];

        ProcessLauncher.Result result = sh("exit 5", input, TEN_SECONDS, ONE_MIB);

        assertThat(result.exitCode()).isEqualTo(5);
        assertFlags(result, false, false, false);
    }

    @Test
    void aNullStdinReadsAsEndOfFile() {
        ProcessLauncher.Result result = sh("cat; printf 'eof:%s' $?", null, TEN_SECONDS, ONE_MIB);

        assertThat(result.exitCode()).isZero();
        assertThat(text(result)).isEqualTo("eof:0");
    }

    @Test
    void theEnvironmentIsExactlyTheGivenMap() {
        ProcessLauncher.Result result = ProcessLauncher.system().run(List.of("/usr/bin/env"), dir,
                Map.of("ER531_A", "1", "ER531_B", "two words"), null, TEN_SECONDS, ONE_MIB);

        assertThat(result.exitCode()).isZero();
        assertThat(text(result).split("\n")).containsExactlyInAnyOrder("ER531_A=1", "ER531_B=two words");
    }

    @Test
    void theProcessRunsInTheGivenWorkingDirectory() throws Exception {
        Path work = Files.createDirectories(dir.resolve("work dir"));

        ProcessLauncher.Result result = ProcessLauncher.system().run(List.of("/bin/sh", "-c", "pwd -P"), work,
                Map.of("PATH", path()), null, TEN_SECONDS, ONE_MIB);

        assertThat(text(result)).isEqualTo(work.toRealPath() + "\n");
    }

    @Test
    void outputExactlyAtTheCapIsNotTruncated() {
        ProcessLauncher.Result result = sh("printf 0123456789", null, TEN_SECONDS, 10);

        assertThat(result.exitCode()).isZero();
        assertThat(text(result)).isEqualTo("0123456789");
        assertFlags(result, false, false, false);
    }

    @Test
    void oneByteOverTheCapIsTruncatedToExactlyTheCap() {
        ProcessLauncher.Result result = sh("printf 0123456789", null, TEN_SECONDS, 9);

        assertThat(result.exitCode()).isEqualTo(-1);
        assertThat(text(result)).isEqualTo("012345678");
        assertFlags(result, false, false, true);
    }

    @Test
    void anEndlessWriterIsCutAtTheCapAndStopped() {
        long start = System.nanoTime();

        ProcessLauncher.Result result = sh("exec yes abc", null, TEN_SECONDS, 1000);

        assertThat(text(result)).isEqualTo("abc\n".repeat(250));
        assertThat(result.exitCode()).isEqualTo(-1);
        assertFlags(result, false, false, true);
        assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(8));
    }

    @Test
    void aCapAcrossSeveralReadBuffersKeepsExactlyTheLeadingBytes() {
        ProcessLauncher.Result result = sh("head -c 200000 /dev/zero", null, TEN_SECONDS, 100_000);

        assertThat(result.stdout().length).isEqualTo(100_000);
        assertThat(Arrays.equals(result.stdout(), new byte[100_000])).isTrue();
        assertFlags(result, false, false, true);
    }

    @Test
    void aProcessHoldingStdoutOpenPastTheTimeoutIsTimedOutQuickly() {
        long start = System.nanoTime();

        ProcessLauncher.Result result = sh("exec sleep 30", null, Duration.ofMillis(200), ONE_MIB);

        Duration elapsed = Duration.ofNanos(System.nanoTime() - start);
        assertThat(result.exitCode()).isEqualTo(-1);
        assertThat(result.stdout()).isEmpty();
        assertFlags(result, false, true, false);
        assertThat(elapsed).isLessThan(Duration.ofSeconds(10));
    }

    @Test
    void aProcessThatClosesStdoutButKeepsRunningIsTimedOutWithItsPartialOutput() {
        long start = System.nanoTime();

        ProcessLauncher.Result result = sh("printf partial; exec 1>&-; exec sleep 30", null,
                Duration.ofMillis(1500), ONE_MIB);

        Duration elapsed = Duration.ofNanos(System.nanoTime() - start);
        assertThat(result.exitCode()).isEqualTo(-1);
        assertThat(text(result)).isEqualTo("partial");
        assertFlags(result, false, true, false);
        assertThat(elapsed).isLessThan(Duration.ofSeconds(10));
    }

    @Test
    void aMissingOrNonExecutableBinaryIsAStartFailure() throws Exception {
        Path script = Files.writeString(dir.resolve("not-executable.sh"), "#!/bin/sh\nexit 0\n");

        for (String binary : List.of(dir.resolve("missing-binary").toString(), script.toString())) {
            ProcessLauncher.Result result = ProcessLauncher.system().run(List.of(binary), dir, Map.of("PATH", path()),
                    null, TEN_SECONDS, ONE_MIB);

            assertThat(result.exitCode()).as("exit of %s", binary).isEqualTo(-1);
            assertThat(result.stdout()).as("stdout of %s", binary).isEmpty();
            assertFlags(result, true, false, false);
        }
    }

    @Test
    void aMissingWorkingDirectoryIsAStartFailure() {
        ProcessLauncher.Result result = ProcessLauncher.system().run(List.of("/bin/sh", "-c", "exit 0"),
                dir.resolve("no-such-dir"), Map.of("PATH", path()), null, TEN_SECONDS, ONE_MIB);

        assertThat(result.exitCode()).isEqualTo(-1);
        assertFlags(result, true, false, false);
    }

    @Test
    void stderrLargerThanAPipeBufferDoesNotBlockTheProcess() {
        ProcessLauncher.Result result = sh("head -c 300000 /dev/zero >&2; printf done", null, TEN_SECONDS, ONE_MIB);

        assertThat(result.exitCode()).isZero();
        assertThat(text(result)).isEqualTo("done");
        assertFlags(result, false, false, false);
    }

    private ProcessLauncher.Result sh(String script, byte[] stdin, Duration timeout, long cap) {
        return ProcessLauncher.system().run(List.of("/bin/sh", "-c", script), dir, Map.of("PATH", path()), stdin,
                timeout, cap);
    }

    private static void assertFlags(ProcessLauncher.Result result, boolean startFailed, boolean timedOut,
            boolean truncated) {
        assertThat(result.startFailed()).as("startFailed").isEqualTo(startFailed);
        assertThat(result.timedOut()).as("timedOut").isEqualTo(timedOut);
        assertThat(result.truncated()).as("truncated").isEqualTo(truncated);
    }

    private static String path() {
        return System.getenv().getOrDefault("PATH", "/usr/bin:/bin");
    }

    private static String text(ProcessLauncher.Result result) {
        return new String(result.stdout(), StandardCharsets.UTF_8);
    }
}
