package io.effective.retrieval.cli;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

/**
 * 053 D14 FR-010..FR-011: pins that --format markdown|plain routes the
 * search command through SearchResultsRenderer (vs the existing
 * SearchCommand.render JSON-shaped output), and that --format with an
 * unknown value exits with USAGE.
 */
class JavaRetrievalCliFormatDispatchTest {

    @Test
    void searchDefaultFormatEmitsStrictJsonNotText() throws Exception {
        Invocation invocation = invoke(CliEntrypointFixture.facade(), "search", "order");

        // 126: No --format flag → defaults to JSON → SearchArtifactsTool.toPayload JSON, not text
        assertThat(invocation.exitCode()).isEqualTo(0);
        // Must be parseable JSON starting with {
        assertThat(invocation.stdout().strip().charAt(0)).isEqualTo('{');
        new com.fasterxml.jackson.databind.ObjectMapper().readTree(invocation.stdout().strip());
        // Must NOT emit the text renderer's "Confidence:" header
        assertThat(invocation.stdout()).doesNotContain("Confidence: highest=");
        assertThat(invocation.stdout()).doesNotContain("# search —");
    }

    @Test
    void searchFormatMarkdownEmitsRenderedHeaderAndConfidenceBadge() {
        Invocation invocation = invoke(CliEntrypointFixture.facade(),
                "search", "order", "--format", "markdown");

        assertThat(invocation.exitCode()).isEqualTo(0);
        assertThat(invocation.stdout()).contains("# search — 1 ranked result(s)");
        assertThat(invocation.stdout()).contains("## [1] 🟢 java.class:OrderService");
        // SearchCommand.render-specific header is absent.
        assertThat(invocation.stdout()).doesNotContain("Confidence: highest=");
    }

    @Test
    void searchFormatPlainEmitsAsciiBandAndNoEmoji() {
        Invocation invocation = invoke(CliEntrypointFixture.facade(),
                "search", "order", "--format", "plain");

        assertThat(invocation.exitCode()).isEqualTo(0);
        assertThat(invocation.stdout()).contains("[HIGH] java.class:OrderService");
        assertThat(invocation.stdout()).doesNotContain("🟢").doesNotContain("🟡").doesNotContain("🟠");
    }

    @Test
    void searchFormatUnknownReturnsUsageExitWithDescriptiveMessage() {
        Invocation invocation = invoke(CliEntrypointFixture.facade(),
                "search", "order", "--format", "yaml");

        // Options.parse + parseFormat throw IllegalArgumentException;
        // JavaRetrievalCli.run's catch clause maps to USAGE exit (FR-010).
        assertThat(invocation.exitCode()).isEqualTo(2);
        assertThat(invocation.stderr()).contains("--format").contains("yaml");
    }

    @Test
    void getFormatMarkdownRoutesThroughGetArtifactRenderer() {
        Invocation invocation = invoke(CliEntrypointFixture.facade(),
                "get", "java.class:com.example.Missing", "--format", "markdown");

        // The facade has no artifact at this id, so the rendered envelope
        // surfaces the not-found banner from GetArtifactRenderer.
        assertThat(invocation.exitCode()).isEqualTo(0);
        assertThat(invocation.stdout()).contains("# get_artifact").contains("🔴 Artifact not found");
    }

    @Test
    void traceFormatMarkdownAcceptsFlagAfterPositionalArguments() {
        // FR-010a: trace command refactored to consume Options after the two
        // positional arguments. Pass --format markdown to confirm dispatch.
        Invocation invocation = invoke(CliEntrypointFixture.facade(),
                "trace", "java.class:com.example.A", "java.class:com.example.B",
                "--format", "markdown");

        // The empty-state facade returns a TracePathResult with no paths;
        // the renderer surfaces the freshness header and no-path banner.
        assertThat(invocation.exitCode()).isEqualTo(0);
        assertThat(invocation.stdout()).contains("# trace_path").contains("🔴 No path found");
    }

    private static Invocation invoke(RetrievalCliFacade facade, String... args) {
        ByteArrayOutputStream stdout = new ByteArrayOutputStream();
        ByteArrayOutputStream stderr = new ByteArrayOutputStream();
        int exitCode = JavaRetrievalCli.execute(args, facade,
                new PrintStream(stdout, true, StandardCharsets.UTF_8),
                new PrintStream(stderr, true, StandardCharsets.UTF_8));
        return new Invocation(exitCode, stdout.toString(StandardCharsets.UTF_8),
                stderr.toString(StandardCharsets.UTF_8));
    }

    private record Invocation(int exitCode, String stdout, String stderr) {
    }
}
