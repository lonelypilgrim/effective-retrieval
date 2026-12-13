package io.effective.retrieval.cli;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 126 T016: failure-contract tests (C6 / FR-006 / D3).
 *
 * <ul>
 *   <li>(a) operational failure: {@code get <unknown-id> --format json} → stdout is one JSON object
 *       {@code {"ok":false,"command":"get","message":...}}, exit code {@code 1}, no human prose on stdout</li>
 *   <li>(b) usage error (missing required arg): stdout empty, human message on stderr, exit code {@code 2}</li>
 *   <li>(b) usage error (unknown --format zzz): stdout empty, stderr non-empty, exit code {@code 2}</li>
 *   <li>(c) empty results: exit {@code 0} with empty collection</li>
 * </ul>
 */
class CliJsonFailureContractTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @TempDir
    Path tempDir;

    // 129: get with an unknown artifact id → the CLI serializes the RetrievalEnvelope with a first-class
    // error block at EXIT 0 (NOT the {ok:false}/exit-1 operational-failure shape — get returns a structured
    // envelope the agent reads error.code from). Asserts the real contract (code + retryable + null result).
    @Test
    void getUnknownArtifactIdEmitsEnvelopeErrorBlockAtExitZero() throws Exception {
        CliTestFixture.StubFacade facade = CliTestFixture.facade();

        CliTestFixture.Invocation inv = CliTestFixture.run(facade,
                "get", CliTestFixture.UNKNOWN_ARTIFACT_ID, "--format", "json");

        // exit 0: get returns a valid envelope (with an error block), not a thrown operational failure.
        assertThat(inv.exitCode()).isEqualTo(0);
        assertThat(inv.stdout()).doesNotContain("Artifact: ");
        assertThat(inv.stdout()).doesNotContain("Confidence: highest=");
        JsonNode tree = MAPPER.readTree(inv.stdout().strip());
        assertThat(tree.isObject()).isTrue();
        // The envelope carries a first-class error (the stub get() now flows through GetArtifactEnvelopes).
        assertThat(tree.path("error").path("code").asText()).isEqualTo("artifact.not_found");
        assertThat(tree.path("error").path("retryable").booleanValue()).isFalse();
        assertThat(tree.path("error").path("hint").asText()).isNotBlank();
        // 130 US2: a null result is omitted from the compact envelope (absent ≡ null).
        assertThat(tree.path("result").isMissingNode() || tree.path("result").isNull()).isTrue();
    }

    // (a) global RuntimeException → JSON failure object on stdout, exit 1
    @Test
    void runtimeExceptionInCommandEmitsJsonFailureObjectOnStdoutWithExitOne() throws Exception {
        // Arrange: a facade that throws a RuntimeException from search
        CliTestFixture.StubFacade throwingFacade = new CliTestFixture.StubFacade() {
            @Override
            public io.effective.retrieval.core.api.model.AgentNavigationResponse<
                    io.effective.retrieval.core.api.model.RankedResult> searchForAgent(
                    String query, String kindFilter, String moduleFilter,
                    io.effective.retrieval.core.api.model.RetrievalControls controls) {
                throw new RuntimeException("Simulated operational failure");
            }

            @Override
            public io.effective.retrieval.core.api.model.AgentNavigationResponse<
                    io.effective.retrieval.core.api.model.RankedResult> searchForAgent(
                    String query, String kindFilter, String moduleFilter,
                    io.effective.retrieval.core.api.model.RetrievalControls controls,
                    String cursor) {
                throw new RuntimeException("Simulated operational failure");
            }

            @Override
            public io.effective.retrieval.core.api.model.AgentNavigationResponse<
                    io.effective.retrieval.core.api.model.RankedResult> searchForAgent(
                    String query, String kindFilter, String moduleFilter,
                    io.effective.retrieval.core.api.model.RetrievalControls controls,
                    String cursor, boolean invalidTestScope) {
                throw new RuntimeException("Simulated operational failure");
            }
        };

        // Act
        CliTestFixture.Invocation inv = CliTestFixture.run(throwingFacade,
                "search", "OrderService", "--format", "json");

        // Assert: exit code 1
        assertThat(inv.exitCode()).isEqualTo(1);

        // Assert: stdout is one JSON object {ok:false, command:search, message:...}
        String stdout = inv.stdout().strip();
        assertThat(stdout).isNotEmpty();
        JsonNode tree = MAPPER.readTree(stdout);
        assertThat(tree.isObject()).isTrue();
        assertThat(tree.get("ok").asBoolean()).isFalse();
        assertThat(tree.get("command").asText()).isEqualTo("search");
        assertThat(tree.has("message")).isTrue();
        assertThat(tree.get("message").asText()).contains("Simulated operational failure");

        // Assert: no human prose on stdout
        assertThat(inv.stdout()).doesNotContain("Command failed: ");
        assertThat(inv.stdout()).doesNotContain("Error: ");

        // Assert: error message appears on stderr
        assertThat(inv.stderr()).contains("Simulated operational failure");
    }

    // (b) usage error — missing required arg for search → stdout empty, stderr non-empty, exit 2
    @Test
    void missingRequiredArgForSearchIsUsageErrorWithEmptyStdout() {
        CliTestFixture.StubFacade facade = CliTestFixture.facade();

        // "search" with no query arg
        CliTestFixture.Invocation inv = CliTestFixture.run(facade, "search", "--format", "json");

        assertThat(inv.exitCode()).isEqualTo(2);
        assertThat(inv.stdout()).isEmpty();
        assertThat(inv.stderr()).isNotEmpty();
        assertThat(inv.stderr()).contains("Missing required argument");
    }

    // (b) usage error — unknown --format value → stdout empty, stderr non-empty, exit 2
    @Test
    void unknownFormatValueIsUsageErrorWithEmptyStdout() {
        CliTestFixture.StubFacade facade = CliTestFixture.facade();

        CliTestFixture.Invocation inv = CliTestFixture.run(facade,
                "search", "query", "--format", "zzz");

        assertThat(inv.exitCode()).isEqualTo(2);
        assertThat(inv.stdout()).isEmpty();
        assertThat(inv.stderr()).isNotEmpty();
    }

    // (b) usage error — missing required positional for get → stdout empty, exit 2
    @Test
    void missingArtifactIdForGetIsUsageErrorWithEmptyStdout() {
        CliTestFixture.StubFacade facade = CliTestFixture.facade();

        // "get" with no args at all is a usage error
        CliTestFixture.Invocation inv = CliTestFixture.run(facade, "get");

        assertThat(inv.exitCode()).isEqualTo(2);
        assertThat(inv.stdout()).isEmpty();
        assertThat(inv.stderr()).contains("Missing required argument");
    }

    // (c) empty result set → exit 0 with empty collection (cross-check from T008)
    @Test
    void emptySearchResultSetIsSuccessWithEmptyCollection() throws Exception {
        CliTestFixture.StubFacade emptyFacade = new CliTestFixture.StubFacade() {
            @Override
            public io.effective.retrieval.core.api.model.AgentNavigationResponse<
                    io.effective.retrieval.core.api.model.RankedResult> searchForAgent(
                    String query, String kindFilter, String moduleFilter,
                    io.effective.retrieval.core.api.model.RetrievalControls controls) {
                return new io.effective.retrieval.core.api.model.AgentNavigationResponse<>(
                        "gen-empty", java.util.List.of(), "0 result(s)",
                        java.util.List.of(), false, 32, null, java.util.List.of(),
                        io.effective.retrieval.core.api.model.ResponseConfidenceCalculator.fromRankedResults(
                                java.util.List.of()));
            }

            @Override
            public io.effective.retrieval.core.api.model.AgentNavigationResponse<
                    io.effective.retrieval.core.api.model.RankedResult> searchForAgent(
                    String query, String kindFilter, String moduleFilter,
                    io.effective.retrieval.core.api.model.RetrievalControls controls,
                    String cursor) {
                return searchForAgent(query, kindFilter, moduleFilter, controls);
            }

            @Override
            public io.effective.retrieval.core.api.model.AgentNavigationResponse<
                    io.effective.retrieval.core.api.model.RankedResult> searchForAgent(
                    String query, String kindFilter, String moduleFilter,
                    io.effective.retrieval.core.api.model.RetrievalControls controls,
                    String cursor, boolean invalidTestScope) {
                return searchForAgent(query, kindFilter, moduleFilter, controls);
            }
        };

        CliTestFixture.Invocation inv = CliTestFixture.run(emptyFacade,
                "search", "no-results-query", "--format", "json");

        assertThat(inv.exitCode()).isEqualTo(0);
        JsonNode tree = MAPPER.readTree(inv.stdout().strip());
        // 130 (contract invariant 1): an empty data array is omitted — absent ≡ empty (FR-018).
        JsonNode data = tree.get("data");
        assertThat(data == null || (data.isArray() && data.size() == 0))
                .as("empty search result set yields data absent or empty (absent ≡ empty)")
                .isTrue();
    }
}
