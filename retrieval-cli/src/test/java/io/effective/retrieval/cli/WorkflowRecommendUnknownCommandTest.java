package io.effective.retrieval.cli;

import io.effective.retrieval.core.runtime.service.RetrievalService;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 267 (US1 scenario 3 / FR-003): the retired workflow-recommendation CLI parity twin
 * is no longer a known command. Invoking it now routes through the generic unknown-command path
 * (exit code USAGE=2, an "Unknown command" diagnostic on stderr) rather than executing any
 * workflow-recommendation stack — that stack no longer exists, so the absence is structural.
 *
 * <p>The two argv tokens are supplied SEPARATELY ({@code "workflow"}, {@code "recommend"}) so this
 * test never forms the joined two-token literal that the FR-013 dangling-reference grep
 * forbids; it asserts the observable unknown-command RESULT, not a class name.
 */
class WorkflowRecommendUnknownCommandTest {

    @Test
    void retiredParityTwinIsAnUnknownCommandWithUsageExitCode() {
        // Arrange: a default facade is sufficient — the dispatch rejects the command before any service call.
        RetrievalCliFacade facade = new RetrievalCliFacade(new RetrievalService());
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream err = new ByteArrayOutputStream();

        // Act: invoke with the two tokens as SEPARATE argv elements.
        int exitCode = JavaRetrievalCli.execute(
                new String[] {"workflow", "recommend"},
                facade,
                new PrintStream(out, true, StandardCharsets.UTF_8),
                new PrintStream(err, true, StandardCharsets.UTF_8));

        // Assert: exit code 2 (USAGE) and an unknown-command diagnostic naming the now-unknown token.
        assertThat(exitCode).isEqualTo(2);
        assertThat(err.toString(StandardCharsets.UTF_8)).contains("Unknown command: workflow");
    }
}
