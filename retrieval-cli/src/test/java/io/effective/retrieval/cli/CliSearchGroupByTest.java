package io.effective.retrieval.cli;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import io.effective.retrieval.core.api.model.AgentNavigationResponse;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.CoordinateSource;
import io.effective.retrieval.core.api.model.GroupBy;
import io.effective.retrieval.core.api.model.MatchPhase;
import io.effective.retrieval.core.api.model.ModuleSource;
import io.effective.retrieval.core.api.model.RangePrecision;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.ResponseConfidenceCalculator;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.api.model.SourceLocation;
import io.effective.retrieval.mcp.tools.RenderControls;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Feature 407 (FR-001, T017): the CLI half of the {@code groupBy} control. */
class CliSearchGroupByTest {

    private RetrievalControls received;

    @Test
    void anExplicitNoneAndAnAbsentFlagEmitTheSameBytes() {
        AgentNavigationResponse<RankedResult> response = response();
        CliTestFixture.Invocation absent = CliTestFixture.run(facadeReturning(response),
                "search", "OrderService", "--format", "json");
        CliTestFixture.Invocation none = CliTestFixture.run(facadeReturning(response),
                "search", "OrderService", "--group-by", "none", "--format", "json");
        assertThat(absent.exitCode()).isZero();
        assertThat(none.exitCode()).isZero();
        assertThat(none.stdout()).isEqualTo(absent.stdout()).contains("\"data\"");
    }

    @Test
    void fileServesTheGroupedPageInPlaceOfData() {
        CliTestFixture.Invocation file = CliTestFixture.run(facadeReturning(response()),
                "search", "OrderService", "--group-by", "file", "--format", "json");
        assertThat(file.exitCode()).isZero();
        assertThat(file.stdout())
                .contains("\"files\":[{\"path\":\"src/main/java/com/example/OrderService.java\"")
                .contains("\"lines\":[1,50]")
                .doesNotContain("\"data\"");
    }

    @Test
    void theFlagReachesTheControlsTheServiceReceives() {
        CliTestFixture.run(facadeReturning(response()), "search", "OrderService", "--group-by", "FILE",
                "--format", "json");
        assertThat(received.groupBy()).isEqualTo(GroupBy.FILE);
        CliTestFixture.run(facadeReturning(response()), "search", "OrderService", "--format", "json");
        assertThat(received.groupBy()).isEqualTo(GroupBy.NONE);
    }

    @Test
    void anUnknownValueIsAUsageErrorWithTheMessageMcpReturns() {
        CliTestFixture.Invocation bogus = CliTestFixture.run(facadeReturning(response()),
                "search", "OrderService", "--group-by", "bogus", "--format", "json");
        // MCP's registered handler throws this from RenderControls.of and the server answers it as
        // -32602 with the exception's message, so the two surfaces must print the same text.
        String mcpMessage = catchThrowable(() -> RenderControls.of(Map.of("groupBy", "bogus"))).getMessage();
        assertThat(bogus.exitCode()).isEqualTo(2);
        assertThat(bogus.stderr().strip()).isEqualTo(mcpMessage)
                .isEqualTo("groupBy must be 'none' or 'file' (was: 'bogus')");
        assertThat(bogus.stdout()).isEmpty();
        assertThat(received).as("rejected before the search runs").isNull();
    }

    private static AgentNavigationResponse<RankedResult> response() {
        SourceLocation loc = new SourceLocation("src/main/java/com/example/OrderService.java", 1, 50,
                RangePrecision.ARTIFACT_RANGE, CoordinateSource.PRIMARY_EVIDENCE);
        RankedResult r = new RankedResult(CliTestFixture.KNOWN_ARTIFACT_ID, CliTestFixture.KNOWN_ARTIFACT_ID,
                "OrderService", "com.example.OrderService", MatchPhase.EXACT, 1, 0.95,
                List.of("qualifiedName", "name"), "src/main/java/com/example/OrderService.java:L1-L50",
                true, "Exact qualified-name match", Confidence.EXACT, List.of("orderservice"),
                "java.class", "api", ModuleSource.DECLARED, loc);
        return new AgentNavigationResponse<>("gen-407-cli", List.of(r), "1 result(s)",
                List.of(CliTestFixture.KNOWN_ARTIFACT_ID), false, 512, null, List.of(),
                ResponseConfidenceCalculator.fromRankedResults(List.of(r)));
    }

    private CliTestFixture.StubFacade facadeReturning(AgentNavigationResponse<RankedResult> response) {
        return new CliTestFixture.StubFacade() {
            @Override
            public AgentNavigationResponse<RankedResult> searchForAgent(
                    String query, String kindFilter, String moduleFilter, RetrievalControls controls) {
                received = controls;
                return response;
            }

            @Override
            public AgentNavigationResponse<RankedResult> searchForAgent(
                    String query, String kindFilter, String moduleFilter,
                    RetrievalControls controls, String cursor) {
                received = controls;
                return response;
            }

            @Override
            public AgentNavigationResponse<RankedResult> searchForAgent(
                    String query, String kindFilter, String moduleFilter,
                    RetrievalControls controls, String cursor, boolean invalidTestScope) {
                received = controls;
                return response;
            }
        };
    }
}
