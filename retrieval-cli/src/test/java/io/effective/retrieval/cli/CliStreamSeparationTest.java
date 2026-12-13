package io.effective.retrieval.cli;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 126 T006: stream-separation contract — under {@code --format json}, stdout MUST contain only the
 * JSON document; any human text (progress, warnings, usage hints) MUST appear on stderr.
 *
 * <p>Covers two representative commands:
 * <ul>
 *   <li>{@code index} — historically printed progress to stdout</li>
 *   <li>{@code status} — historically printed human "key=value" text to stdout</li>
 * </ul>
 *
 * <p>Must fail BEFORE T005 fixes the stdout leaks.
 */
class CliStreamSeparationTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    // index --format json must emit parseable JSON on stdout (no human text before {)
    @Test
    void indexUnderJsonFormatEmitsOnlyJsonOnStdout() throws Exception {
        // Arrange: stub facade that returns a successful index result
        CliTestFixture.StubFacade facade = CliTestFixture.facade();

        // Act: index with --format json (using /tmp as a placeholder dir the stub ignores)
        CliTestFixture.Invocation inv = CliTestFixture.run(facade,
                "index", "/tmp", "--format", "json");

        // Assert: stdout parses as exactly one JSON document
        assertThat(inv.exitCode()).isEqualTo(0);
        String stdout = inv.stdout().strip();
        assertThat(stdout).isNotEmpty();
        // Must start with { (no leading human text)
        assertThat(stdout.charAt(0)).isEqualTo('{');
        // Must parse as JSON
        assertThat(MAPPER.readTree(stdout)).isNotNull();
        // Must NOT contain human-format key=value text on stdout
        assertThat(inv.stdout()).doesNotContain("freshness=");
        assertThat(inv.stdout()).doesNotContain("artifactGenerationId=");
    }

    // status --format json must emit parseable JSON on stdout (not "key=value, key=value")
    @Test
    void statusUnderJsonFormatEmitsOnlyJsonOnStdout() throws Exception {
        // Arrange
        CliTestFixture.StubFacade facade = CliTestFixture.facade();

        // Act
        CliTestFixture.Invocation inv = CliTestFixture.run(facade, "status", "--format", "json");

        // Assert
        assertThat(inv.exitCode()).isEqualTo(0);
        String stdout = inv.stdout().strip();
        assertThat(stdout).isNotEmpty();
        assertThat(stdout.charAt(0)).isEqualTo('{');
        assertThat(MAPPER.readTree(stdout)).isNotNull();
        // Must NOT contain human-format key=value text on stdout
        assertThat(inv.stdout()).doesNotContain("freshness=");
        assertThat(inv.stdout()).doesNotContain("artifactGenerationId=");
    }

    // diagnostics --format json must emit parseable JSON on stdout (not "Recovery hint types:")
    @Test
    void diagnosticsUnderJsonFormatEmitsOnlyJsonOnStdout() throws Exception {
        CliTestFixture.StubFacade facade = CliTestFixture.facade();
        CliTestFixture.Invocation inv = CliTestFixture.run(facade, "diagnostics", "--format", "json");

        assertThat(inv.exitCode()).isEqualTo(0);
        String stdout = inv.stdout().strip();
        assertThat(stdout).isNotEmpty();
        assertThat(MAPPER.readTree(stdout)).isNotNull();
        assertThat(inv.stdout()).doesNotContain("Recovery hint types:");
    }

    // plugins --format json must emit parseable JSON on stdout (not "Plugin commands:")
    @Test
    void pluginsUnderJsonFormatEmitsOnlyJsonOnStdout() throws Exception {
        CliTestFixture.StubFacade facade = CliTestFixture.facade();
        CliTestFixture.Invocation inv = CliTestFixture.run(facade, "plugins", "--format", "json");

        assertThat(inv.exitCode()).isEqualTo(0);
        String stdout = inv.stdout().strip();
        assertThat(stdout).isNotEmpty();
        assertThat(MAPPER.readTree(stdout)).isNotNull();
        assertThat(inv.stdout()).doesNotContain("Plugin commands:");
    }

}
