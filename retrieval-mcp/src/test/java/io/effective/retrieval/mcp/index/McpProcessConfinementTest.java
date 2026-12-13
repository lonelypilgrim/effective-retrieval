package io.effective.retrieval.mcp.index;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * Feature 532 (T009, plan D12): only {@code ChildIndexLauncher} may start a process in {@code retrieval-mcp}, so the
 * child-death guarantees cannot be bypassed by a second launcher. Mirrors 531's confinement test.
 */
class McpProcessConfinementTest {

    @Test
    void onlyTheChildLauncherTouchesProcessBuilderOrRuntimeExec() throws IOException {
        Path main = Path.of("src/main/java");
        List<String> offenders;
        try (Stream<Path> files = Files.walk(main)) {
            offenders = files.filter(p -> p.toString().endsWith(".java"))
                    .filter(p -> !p.getFileName().toString().equals("ChildIndexLauncher.java"))
                    .filter(McpProcessConfinementTest::startsAProcess)
                    .map(Path::toString)
                    .toList();
        }

        assertThat(Files.isDirectory(main.resolve("io/effective/retrieval/mcp/index"))).isTrue();
        assertThat(offenders).isEmpty();
    }

    @Test
    void theLauncherItselfDoesStartProcesses() {
        assertThat(startsAProcess(Path.of("src/main/java/io/effective/retrieval/mcp/index/ChildIndexLauncher.java")))
                .isTrue();
    }

    private static boolean startsAProcess(Path file) {
        try {
            // ISO-8859-1 never fails to decode; the tokens searched for are ASCII.
            return Files.readAllLines(file, java.nio.charset.StandardCharsets.ISO_8859_1).stream()
                    .map(String::strip)
                    .filter(line -> !line.startsWith("*") && !line.startsWith("//") && !line.startsWith("/*"))
                    .anyMatch(line -> line.contains("ProcessBuilder") || line.contains("Runtime.getRuntime().exec"));
        } catch (IOException ex) {
            throw new IllegalStateException(ex);
        }
    }
}
