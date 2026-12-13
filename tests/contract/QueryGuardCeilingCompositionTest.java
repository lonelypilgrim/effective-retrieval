package contract;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.AgentNavigationResponse;
import io.effective.retrieval.core.api.model.QueryGuardBounds;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.SearchDiagnosticCodes;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.cli.RetrievalCliFacade;
import io.effective.retrieval.mcp.McpRetrievalFacade;
import io.effective.retrieval.mcp.tools.SearchArtifactsTool;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 393 (T012, C4): this guard and feature 392's ceiling compose, and the composition is
 * asserted rather than described.
 *
 * <p>The ceiling is checked one statement earlier in the same overload, so above it the guard never
 * runs and no reduction can exist. Below it the guard is the bound. Neither feature restates the
 * other's constant: this test reads {@code CEILING} and derives its inputs from it.
 */
class QueryGuardCeilingCompositionTest {

    @TempDir
    Path projectRoot;

    /** A query with no letter or digit anywhere, at exactly the requested code-point length. */
    private static String unsearchable(int codePoints) {
        return "-".repeat(codePoints);
    }

    @Test
    void aboveTheCeilingTheRequestIsRefusedAndNoReductionExists() {
        RetrievalService service = QueryGuardBaselineFixture.fixtureService(projectRoot);
        AgentNavigationResponse<RankedResult> response = new RetrievalCliFacade(service)
                .searchForAgent(unsearchable(QueryGuardBounds.CEILING + 1), null, null,
                        QueryGuardBaselineFixture.controls());

        assertThat(response.diagnostics())
                .as("feature 392 refuses before this guard is reached")
                .containsExactly(SearchDiagnosticCodes.QUERY_CEILING_EXCEEDED);
        assertThat(response.queryReduction())
                .as("nothing was reduced because nothing was executed")
                .isNull();
    }

    @Test
    void justBelowTheCeilingThisGuardBoundsIt() {
        RetrievalService service = QueryGuardBaselineFixture.fixtureService(projectRoot);
        AgentNavigationResponse<RankedResult> response = new RetrievalCliFacade(service)
                .searchForAgent(unsearchable(QueryGuardBounds.CEILING - 1), null, null,
                        QueryGuardBaselineFixture.controls());

        assertThat(response.diagnostics())
                .as("the ceiling does not fire below itself")
                .doesNotContain(SearchDiagnosticCodes.QUERY_CEILING_EXCEEDED);
        assertThat(response.queryReduction())
                .as("24,999 code points of rule reached the index unreduced before feature 393")
                .isNotNull();
        assertThat(response.queryReduction().executedQuery().codePointCount(
                0, response.queryReduction().executedQuery().length()))
                .isLessThanOrEqualTo(QueryGuardBounds.BLANK_FALLBACK);
        assertThat(response.queryReduction().originalLength()).isEqualTo(QueryGuardBounds.CEILING - 1);
    }

    @Test
    void theCompositionHoldsOnTheMcpSurfaceToo() {
        // The CLI arms above would pass on a tree where the ceiling or the guard were sited in the
        // CLI facade, which is the divergence 384's siting decision exists to prevent. One MCP arm
        // makes the composition a two-surface claim rather than a one-surface one.
        RetrievalService service = QueryGuardBaselineFixture.fixtureService(projectRoot);
        SearchArtifactsTool tool = new SearchArtifactsTool(new McpRetrievalFacade(service));

        AgentNavigationResponse<RankedResult> above = tool.handle(Map.of(
                "query", unsearchable(QueryGuardBounds.CEILING + 1), "maxResults", 20,
                "maxResponseSize", 1_000_000, "minScore", 0.0, "queryMode", "auto"));
        assertThat(above.diagnostics()).containsExactly(SearchDiagnosticCodes.QUERY_CEILING_EXCEEDED);
        assertThat(above.queryReduction()).isNull();

        AgentNavigationResponse<RankedResult> below = tool.handle(Map.of(
                "query", unsearchable(QueryGuardBounds.CEILING - 1), "maxResults", 20,
                "maxResponseSize", 1_000_000, "minScore", 0.0, "queryMode", "auto"));
        assertThat(below.diagnostics()).doesNotContain(SearchDiagnosticCodes.QUERY_CEILING_EXCEEDED);
        assertThat(below.queryReduction()).isNotNull();
        assertThat(below.queryReduction().originalLength()).isEqualTo(QueryGuardBounds.CEILING - 1);
    }

    @Test
    void theTwoBoundsCannotInvert() {
        // Stated as a relation between the constants, so a future change to either is caught here
        // rather than by a puzzling behaviour change. The ceiling refuses; the guard reduces; a
        // ceiling at or below the threshold would leave the guard nothing to do.
        assertThat(QueryGuardBounds.CEILING).isGreaterThan(QueryGuardBounds.THRESHOLD);
        assertThat(QueryGuardBounds.BLANK_FALLBACK).isLessThanOrEqualTo(QueryGuardBounds.OUTPUT_CAP);
    }
}
