package contract;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class McpServeOperatorPathContractTest {
    private static final ObjectMapper JSON = new ObjectMapper();

    @Test
    void distributionJarServeCommandStartsMcpJsonLineServer() throws Exception {
        ProcessResult result = invokeWithStdin("""
                {"jsonrpc":"2.0","id":"init","method":"initialize","params":{}}
                """, "serve");

        assertThat(result.exitCode()).isZero();
        // Feature 120 (G2): on serve-loop exit the server now logs exactly one low-noise STDERR line naming
        // the cause (here: clean EOF after the single request). Assert that the ONLY stderr content is that
        // shutdown-diagnostic line — no other noise, and stdout framing is untouched.
        assertThat(stderrWithoutShutdownDiagnostic(JvmAdvisoryStderr.strip(result.stderr())))
                .isEmpty();
        assertThat(result.stdout()).doesNotContain("Content-Length");
        JsonNode response = JSON.readTree(result.stdout());
        assertThat(response.path("id").textValue()).isEqualTo("init");
        assertThat(response.path("result").path("serverInfo").path("name").textValue())
                .isEqualTo("effective-retrieval");
        assertThat(response.path("result").path("capabilities").path("tools").path("listChanged").booleanValue())
                .isFalse();
    }

    /**
     * Feature 120 (G2): strips at-most-one {@code MCP serve loop exited (...)} shutdown-diagnostic line and
     * returns the remaining stderr, so the historical "no stderr noise" invariant becomes "no OTHER noise
     * besides the single shutdown line". Throws if more than one shutdown line appears.
     */
    private static String stderrWithoutShutdownDiagnostic(String stderr) {
        List<String> remainder = new ArrayList<>();
        int shutdownLines = 0;
        for (String line : stderr.split("\\R")) {
            if (line.isBlank()) {
                continue;
            }
            if (line.startsWith("MCP serve loop exited (")) {
                shutdownLines++;
            } else {
                remainder.add(line);
            }
        }
        if (shutdownLines > 1) {
            throw new AssertionError("expected at most one shutdown-diagnostic line, saw " + shutdownLines
                    + ": " + stderr);
        }
        return String.join("\n", remainder);
    }


    private static ProcessResult invokeWithStdin(String stdin, String... args) throws Exception {
        List<String> command = new ArrayList<>();
        command.add(Path.of(System.getProperty("java.home")).resolve("bin/java").toString());
        command.add("-XX:+PerfDisableSharedMem");
        command.add("-jar");
        command.add(distributionJar().toString());
        command.addAll(List.of(args));

        Process process = new ProcessBuilder(command)
                .directory(repoRoot().toFile())
                .start();
        process.getOutputStream().write(stdin.getBytes(StandardCharsets.UTF_8));
        process.getOutputStream().close();
        String stdout = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        String stderr = new String(process.getErrorStream().readAllBytes(), StandardCharsets.UTF_8);
        return new ProcessResult(process.waitFor(), stdout, stderr);
    }

    private static Path distributionJar() throws IOException {
        Path target = repoRoot().resolve("retrieval-distribution/target");
        try (var jars = Files.list(target)) {
            return jars.filter(Files::isRegularFile)
                    .filter(path -> {
                        String name = path.getFileName().toString();
                        return name.matches("retrieval-distribution-.+\\.jar")
                                && !name.endsWith("-sources.jar")
                                && !name.endsWith("-javadoc.jar");
                    })
                    .sorted()
                    .findFirst()
                    .orElseThrow(() -> new IllegalStateException("Distribution jar not found in " + target));
        }
    }

    private static Path repoRoot() {
        Path current = Path.of(System.getProperty("user.dir")).toAbsolutePath().normalize();
        return current.endsWith("retrieval-tests") ? current.getParent() : current;
    }

    private record ProcessResult(int exitCode, String stdout, String stderr) {
    }
}
