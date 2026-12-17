package io.effective.retrieval.core.runtime.impact.diff;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * Feature 531 (T010, plan D5, sabotage S8): only {@code ProcessLauncher} may start a process in this module, so the
 * zero-process tests cannot pass by a bypass.
 */
class ProcessLauncherConfinementTest {

    @Test
    void onlyTheLauncherTouchesProcessBuilderOrRuntimeExec() throws IOException {
        Path main = Path.of("src/main/java");
        List<String> offenders;
        try (Stream<Path> files = Files.walk(main)) {
            offenders = files.filter(p -> p.toString().endsWith(".java"))
                    .filter(p -> !p.getFileName().toString().equals("ProcessLauncher.java"))
                    .filter(ProcessLauncherConfinementTest::startsAProcess)
                    .map(Path::toString)
                    .toList();
        }

        assertThat(Files.isDirectory(main.resolve("io/effective/retrieval/core/runtime/impact/diff"))).isTrue();
        assertThat(offenders).isEmpty();
    }

    @Test
    void theLauncherItselfDoesStartProcesses() throws IOException {
        Path launcher = Path.of("src/main/java/io/effective/retrieval/core/runtime/impact/diff/ProcessLauncher.java");

        assertThat(startsAProcess(launcher)).isTrue();
    }

    private static boolean startsAProcess(Path file) {
        try {
            return Files.readAllLines(file).stream()
                    .map(String::strip)
                    .filter(line -> !line.startsWith("*") && !line.startsWith("//") && !line.startsWith("/*"))
                    .anyMatch(line -> line.contains("ProcessBuilder") || line.contains("Runtime.getRuntime().exec"));
        } catch (IOException ex) {
            throw new IllegalStateException(ex);
        }
    }

    @Test
    @org.junit.jupiter.api.condition.EnabledOnOs(org.junit.jupiter.api.condition.OS.LINUX)
    void isolatedWorkerInheritsNoVariablesOrStreams(@org.junit.jupiter.api.io.TempDir Path temp) throws Exception {
        var process=ProcessLauncher.startWorker(List.of("/usr/bin/sleep","60"),temp);
        try {
            Path proc=Path.of("/proc",Long.toString(process.pid()));
            assertThat(process.isAlive()).isTrue();
            assertThat(Files.readAllBytes(proc.resolve("environ"))).isEmpty();
            assertThat(proc.resolve("cwd").toRealPath()).isEqualTo(temp.toRealPath());
            for(int fd=0;fd<=2;fd++) {
                assertThat(proc.resolve("fd/"+fd).toRealPath()).isEqualTo(Path.of("/dev/null"));
            }
            assertThat(process.getInputStream().read()).isEqualTo(-1);
            assertThat(process.getErrorStream().read()).isEqualTo(-1);
        } finally {
            process.destroyForcibly();
            assertThat(process.waitFor(10,java.util.concurrent.TimeUnit.SECONDS)).isTrue();
        }
    }
    @Test
    @org.junit.jupiter.api.condition.EnabledOnOs(org.junit.jupiter.api.condition.OS.LINUX)
    void missingWorkerFailsBeforeAnythingRuns(@org.junit.jupiter.api.io.TempDir Path temp) {
        var missing=temp.resolve("does-not-exist").toString();
        org.junit.jupiter.api.Assertions.assertThrows(IOException.class,
                ()->ProcessLauncher.startWorker(List.of(missing),temp));
        assertThat(temp).isEmptyDirectory();
    }
}
