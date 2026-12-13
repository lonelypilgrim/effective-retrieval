package io.effective.retrieval.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import io.effective.retrieval.mcp.index.ChildIndexLauncher;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 532 (T023; FR-012, SC-007): a real {@code serve} over pipes, in child mode, whose child writes 10 KiB
 * to its stdout and stderr. Every line on the MCP stdout is a JSON-RPC frame; the child's bytes are in its log.
 */
@Timeout(180)
class ChildServeStdoutPurityTest {
    private static final String NOISE = "x".repeat(1023);

    @TempDir
    Path root;

    @TempDir
    Path logs;

    @Test
    void theChildsOutputNeverReachesTheMcpStdout() throws Exception {
        ChildTestSupport.writeMultiPluginProject(root);
        Process server = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-cp", ChildTestSupport.CLASS_PATH,
                ChildProcessFixtureMains.NoisyChildServeMain.class.getName())
                .redirectError(logs.resolve("server.err").toFile())
                .start();
        List<String> lines = new ArrayList<>();
        try (OutputStream in = server.getOutputStream();
                BufferedReader out = new BufferedReader(
                        new InputStreamReader(server.getInputStream(), StandardCharsets.UTF_8))) {
            send(in, "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":{}}");
            lines.add(out.readLine());
            send(in, call(2, "reindex"));
            lines.add(out.readLine());
            String terminal = null;
            for (int id = 3; id < 200 && terminal == null; id++) {
                send(in, call(id, "inspect"));
                String line = out.readLine();
                lines.add(line);
                if (line.contains("FAILED")) {
                    terminal = line;
                } else {
                    Thread.sleep(250);
                }
            }
            assertThat(terminal).as("the noisy child's job ends FAILED; last frame %s", lines.get(lines.size() - 1))
                    .isNotNull();
        }
        assertThat(server.waitFor(30, TimeUnit.SECONDS)).isTrue();

        for (String line : lines) {
            JsonNode frame = ChildTestSupport.JSON.readTree(line);
            assertThat(frame.path("jsonrpc").asText()).as(line).isEqualTo("2.0");
            assertThat(line).doesNotContain(NOISE);
        }
        assertThat(lines.get(lines.size() - 1)).contains("index.child_exit_nonzero");
        try (var logsOfChild = Files.list(ChildIndexLauncher.childDirectory(root))) {
            Path log = logsOfChild.filter(p -> p.toString().endsWith(".log")).findFirst().orElseThrow();
            String bytes = Files.readString(log, StandardCharsets.ISO_8859_1);
            assertThat(bytes.split(NOISE, -1)).as("20 noise lines in the child log").hasSize(21);
        }
    }

    private String call(int id, String action) {
        return "{\"jsonrpc\":\"2.0\",\"id\":" + id + ",\"method\":\"tools/call\",\"params\":{\"name\":"
                + "\"manage_project_index\",\"arguments\":{\"action\":\"" + action + "\",\"projectRoot\":"
                + ChildTestSupport.JSON.valueToTree(root.toString())
                + ("inspect".equals(action) ? ",\"verbose\":true" : "") + "}}}";
    }

    private static void send(OutputStream in, String frame) throws Exception {
        in.write((frame + "\n").getBytes(StandardCharsets.UTF_8));
        in.flush();
    }
}
