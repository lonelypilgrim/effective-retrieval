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
}
