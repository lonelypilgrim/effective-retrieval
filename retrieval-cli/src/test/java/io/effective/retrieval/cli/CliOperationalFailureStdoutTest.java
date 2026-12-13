package io.effective.retrieval.cli;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.core.api.model.AgentNavigationResponse;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.RetrievalControls;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 126 T017a: the global {@code catch (RuntimeException)} in
 * {@code JavaRetrievalCli.execute} MUST emit a JSON failure object to stdout in JSON mode
 * (C6 / FR-006 / D7 critical cross-cutting fix).
 *
 * <p>Before T018 the catch wrote only to {@code err} and nothing to stdout — this test
 * proves the fix: a command-execution RuntimeException under {@code --format json} must
 * emit {@code {"ok":false,"command":"<name>","message":...}} to stdout AND the error text
 * on stderr AND exit code {@code 1}.
 */
class CliOperationalFailureStdoutTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    // RuntimeException from search facade → JSON failure object on stdout + error on stderr + exit 1
    @Test
    void runtimeExceptionEmitsJsonFailureToStdoutAndErrorToStderrWithExitOne() throws Exception {
        // Arrange: facade that throws on searchForAgent
        CliTestFixture.StubFacade throwingFacade = new CliTestFixture.StubFacade() {
            @Override
            public AgentNavigationResponse<RankedResult> searchForAgent(
                    String query, String kindFilter, String moduleFilter, RetrievalControls controls) {
                throw new RuntimeException("Stub runtime failure for test");
            }

            @Override
            public AgentNavigationResponse<RankedResult> searchForAgent(
                    String query, String kindFilter, String moduleFilter,
                    RetrievalControls controls, String cursor) {
                throw new RuntimeException("Stub runtime failure for test");
            }

            @Override
            public AgentNavigationResponse<RankedResult> searchForAgent(
                    String query, String kindFilter, String moduleFilter,
                    RetrievalControls controls, String cursor, boolean invalidTestScope) {
                throw new RuntimeException("Stub runtime failure for test");
            }
        };

        // Act
        CliTestFixture.Invocation inv = CliTestFixture.run(throwingFacade,
                "search", "OrderService", "--format", "json");

        // Assert: exit code 1 (FAILURE)
        assertThat(inv.exitCode()).isEqualTo(1);

        // Assert: stdout contains one JSON failure object
        String stdout = inv.stdout().strip();
        assertThat(stdout).isNotEmpty();
        JsonNode tree = MAPPER.readTree(stdout);
        assertThat(tree.isObject()).isTrue();
        assertThat(tree.get("ok").asBoolean()).isFalse();
        assertThat(tree.get("command").asText()).isEqualTo("search");
        assertThat(tree.has("message")).isTrue();
        assertThat(tree.get("message").asText()).contains("Stub runtime failure for test");

        // Assert: error text is ALSO on stderr
        assertThat(inv.stderr()).contains("Stub runtime failure for test");
    }

    // RuntimeException from index → JSON failure on stdout with correct command name
    @Test
    void runtimeExceptionFromIndexEmitsCorrectCommandNameInJsonFailure() throws Exception {
        CliTestFixture.StubFacade throwingFacade = new CliTestFixture.StubFacade() {
            // Feature 174 (Fix 1): the CLI index command now routes through index(Path, boolean force).
            @Override
            public io.effective.retrieval.core.api.model.RetrievalStatus index(java.nio.file.Path projectRoot,
                    boolean force) {
                throw new RuntimeException("Index operation failed");
            }
        };

        CliTestFixture.Invocation inv = CliTestFixture.run(throwingFacade,
                "index", "/tmp", "--format", "json");

        assertThat(inv.exitCode()).isEqualTo(1);
        JsonNode tree = MAPPER.readTree(inv.stdout().strip());
        assertThat(tree.get("ok").asBoolean()).isFalse();
        assertThat(tree.get("command").asText()).isEqualTo("index");
        assertThat(tree.get("message").asText()).contains("Index operation failed");
    }

    // RuntimeException in plain format → nothing written to stdout (no JSON fallback for non-JSON mode)
    @Test
    void runtimeExceptionInPlainFormatWritesNothingToStdout() {
        CliTestFixture.StubFacade throwingFacade = new CliTestFixture.StubFacade() {
            @Override
            public AgentNavigationResponse<RankedResult> searchForAgent(
                    String query, String kindFilter, String moduleFilter, RetrievalControls controls) {
                throw new RuntimeException("Error in plain mode");
            }

            @Override
            public AgentNavigationResponse<RankedResult> searchForAgent(
                    String query, String kindFilter, String moduleFilter,
                    RetrievalControls controls, String cursor) {
                throw new RuntimeException("Error in plain mode");
            }

            @Override
            public AgentNavigationResponse<RankedResult> searchForAgent(
                    String query, String kindFilter, String moduleFilter,
                    RetrievalControls controls, String cursor, boolean invalidTestScope) {
                throw new RuntimeException("Error in plain mode");
            }
        };

        CliTestFixture.Invocation inv = CliTestFixture.run(throwingFacade,
                "search", "OrderService", "--format", "plain");

        assertThat(inv.exitCode()).isEqualTo(1);
        // In plain mode, nothing should be written to stdout for the failure
        assertThat(inv.stdout()).isEmpty();
        assertThat(inv.stderr()).contains("Error in plain mode");
    }

    // 126 C-1: with NO explicit --format (default is now JSON), an operational failure must STILL
    // emit the JSON failure object to stdout + exit 1. Locks the default-is-JSON behavior on the
    // failure path; a regression of the default to PLAIN would break this.
    @Test
    void runtimeExceptionWithDefaultFormatEmitsJsonFailureToStdout() throws Exception {
        CliTestFixture.StubFacade throwingFacade = new CliTestFixture.StubFacade() {
            @Override
            public AgentNavigationResponse<RankedResult> searchForAgent(
                    String query, String kindFilter, String moduleFilter, RetrievalControls controls) {
                throw new RuntimeException("Default-format runtime failure");
            }

            @Override
            public AgentNavigationResponse<RankedResult> searchForAgent(
                    String query, String kindFilter, String moduleFilter,
                    RetrievalControls controls, String cursor) {
                throw new RuntimeException("Default-format runtime failure");
            }

            @Override
            public AgentNavigationResponse<RankedResult> searchForAgent(
                    String query, String kindFilter, String moduleFilter,
                    RetrievalControls controls, String cursor, boolean invalidTestScope) {
                throw new RuntimeException("Default-format runtime failure");
            }
        };

        // No --format flag at all
        CliTestFixture.Invocation inv = CliTestFixture.run(throwingFacade, "search", "OrderService");

        assertThat(inv.exitCode()).isEqualTo(1);
        JsonNode tree = MAPPER.readTree(inv.stdout().strip());
        assertThat(tree.isObject()).isTrue();
        assertThat(tree.get("ok").asBoolean()).isFalse();
        assertThat(tree.get("command").asText()).isEqualTo("search");
        assertThat(tree.get("message").asText()).contains("Default-format runtime failure");
        assertThat(inv.stderr()).contains("Default-format runtime failure");
    }

    // Usage error (missing arg) → stdout empty even in JSON mode (D3: usage errors don't emit JSON)
    @Test
    void usageErrorInJsonModeDoesNotWriteJsonToStdout() {
        CliTestFixture.StubFacade facade = CliTestFixture.facade();

        // get with no args is a usage error
        CliTestFixture.Invocation inv = CliTestFixture.run(facade, "get", "--format", "json");

        assertThat(inv.exitCode()).isEqualTo(2);
        assertThat(inv.stdout()).isEmpty();
        assertThat(inv.stderr()).isNotEmpty();
    }
}
