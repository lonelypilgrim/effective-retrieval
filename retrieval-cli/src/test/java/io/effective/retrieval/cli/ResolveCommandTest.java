package io.effective.retrieval.cli;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;

/** Feature 292 (T032) — CLI resolve verb. */
class ResolveCommandTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    @TempDir
    Path projectRoot;

    @Test
    void usageExplainsCallerTargetKindAndSelection() {
        var result = CliTestFixture.run(null);
        assertThat(result.exitCode()).isEqualTo(2);
        assertThat(result.stderr()).contains("resolve --name <symbol>", "--caller-targets", "java.method");
        assertThat(result.stdout()).isEmpty();
    }

    @Test
    void resolveVerbDispatchesWithSharedPayload() throws Exception {
        RetrievalService service = ResolveCliTestSupport.indexedService(projectRoot, List.of(
                ResolveCliTestSupport.javaClass("java.class:a.A", "A", "a.A")));
        RetrievalCliFacade facade = new RetrievalCliFacade(service);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        int code = JavaRetrievalCli.execute(
                new String[]{"resolve", "--name", "A", "--format", "json"},
                facade, new PrintStream(out), new PrintStream(new ByteArrayOutputStream()));
        assertThat(code).isZero();
        var payload = JSON.readTree(out.toString(StandardCharsets.UTF_8));
        assertThat(payload.has("unique")).isTrue();
        assertThat(payload.get("unique").get("artifactId").asText()).isEqualTo("java.class:a.A");
    }
}
