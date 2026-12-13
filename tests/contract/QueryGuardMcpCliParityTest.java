package contract;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.cli.RetrievalCliFacade;
import io.effective.retrieval.core.api.model.AgentNavigationResponse;
import io.effective.retrieval.core.api.model.DetailLevel;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.mcp.McpRetrievalFacade;
import io.effective.retrieval.mcp.tools.SearchArtifactsTool;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 384 (T022, US2, SC-004, Constitution Principle V): MCP and CLI must return the same
 * ranking and the same reduction report for the same OVER-THRESHOLD query.
 *
 * <p><strong>This is the test the whole siting decision exists to satisfy, and no pre-384 test
 * covers it.</strong> {@code McpCliParityTest}, {@code SearchPaginationParityTest},
 * {@code EnvelopeShapeCliParityTest} and {@code SearchQueryGroundingParityTest} all use short
 * queries — {@code "OrderController"}, {@code "OrderService"}, {@code "Trial"} — every one of them
 * far below any defensible threshold. A guard sited in {@code SearchArtifactsTool} would therefore
 * have left {@code er search} unguarded and shipped an MCP/CLI divergence with a green build. T026
 * applies that sabotage and records that this test goes red while all four of those stay green.
 */
class QueryGuardMcpCliParityTest {

    @TempDir
    Path projectRoot;

    private static final String LONG_QUERY = QueryGuardBaselineFixture.overThresholdQuery();

    private RetrievalService service() {
        return QueryGuardBaselineFixture.fixtureService(projectRoot);
    }

    private static RetrievalControls mode(String queryMode) {
        // Feature 483: both surfaces serve subjectAnchor ON by default, and the anchor reads the
        // guard-REDUCED executed query (483 FR-007), so it is stated on both sides and parity is
        // asserted under it. The record default (this fixture's constructor) stays off; the served
        // layers diverge from it on purpose (ControlDefaultDivergences "483"). The anchor runs only
        // when subjectSeed is also on (else `subject_seed_off`), and this fixture's record default
        // leaves the seed off while search_artifacts serves it on, so the seed is stated too: with
        // the anchor alone, the MCP side anchored and the CLI side did not.
        return QueryGuardBaselineFixture.controls().withQueryMode(queryMode)
                .withSubjectSeed(true).withSubjectAnchor(true);
    }

    /**
     * Driven through the TWO FACADES, not through the service twice.
     *
     * <p>That distinction is the whole test. A tool-sited guard reduces on the MCP path and not on
     * the CLI path, and a test that called {@code service.searchArtifactsForAgent} twice would
     * compare the guarded path with itself and pass under exactly the defect it exists to catch. The
     * first draft of this test did precisely that.
     */
    @Test
    void bothSurfacesExecuteTheSameQueryAndReportTheSameReductionUnderAuto() {
        RetrievalService service = service();
        McpRetrievalFacade mcpFacade = new McpRetrievalFacade(service);
        RetrievalCliFacade cliFacade = new RetrievalCliFacade(service);

        AgentNavigationResponse<RankedResult> mcp = tool(mcpFacade).handle(toolArgs("auto"));
        AgentNavigationResponse<RankedResult> cli =
                cliFacade.searchForAgent(LONG_QUERY, null, null, mode("auto"));

        assertThat(ids(cli)).isEqualTo(ids(mcp));
        assertThat(cli.queryReduction()).isEqualTo(mcp.queryReduction());
        assertThat(mcp.queryReduction()).isNotNull();

        Map<String, Object> payload = SearchArtifactsTool.toPayload(mcp, DetailLevel.STANDARD);
        assertThat(payload).containsKey("queryReduction");
        @SuppressWarnings("unchecked")
        Map<String, Object> rendered = (Map<String, Object>) payload.get("queryReduction");
        assertThat(rendered).containsExactly(
                Map.entry("mode", mcp.queryReduction().mode()),
                Map.entry("reason", mcp.queryReduction().reason()),
                Map.entry("executedQuery", mcp.queryReduction().executedQuery()),
                Map.entry("originalLength", mcp.queryReduction().originalLength()),
                Map.entry("extractedTermCount", mcp.queryReduction().extractedTermCount()));
    }

    @Test
    void bothSurfacesAgreeUnderVerbatimToo() {
        RetrievalService service = service();
        McpRetrievalFacade mcpFacade = new McpRetrievalFacade(service);
        RetrievalCliFacade cliFacade = new RetrievalCliFacade(service);
        // `verbatim` on this query used to throw on BOTH surfaces, identically, and that identical
        // failure was the parity being asserted. Feature 385 bounded the query shape in the index
        // layer, so both surfaces now SUCCEED — identically, which is the same parity claim with a
        // better outcome. The assertion is rewritten rather than deleted: "neither throws" alone
        // would pass on two surfaces that returned different rows.
        Class<?> mcpFailure = failureOf(() -> tool(mcpFacade).handle(toolArgs("verbatim")));
        Class<?> cliFailure = failureOf(() ->
                cliFacade.searchForAgent(LONG_QUERY, null, null, mode("verbatim")));
        assertThat(cliFailure).isEqualTo(mcpFailure);
        assertThat(mcpFailure).as("385 bounded the shape; neither surface refuses this query now")
                .isNull();
        assertThat(ids(cliFacade.searchForAgent(LONG_QUERY, null, null, mode("verbatim"))))
                .as("and they agree on the rows, not merely on not failing")
                .isEqualTo(tool(mcpFacade).handle(toolArgs("verbatim")).data().stream()
                        .map(RankedResult::artifactId).toList());
    }

    @Test
    void anUnrecognisedModeResolvesIdenticallyOnBothSurfaces() {
        RetrievalService service = service();
        // The SAME unrecognised string on both surfaces. An earlier version compared MCP
        // "NOT-A-MODE" against CLI null — two different inputs, so it could not have detected the
        // divergence it was named for. FR-007 requires the value to RESOLVE, not to be refused,
        // which is also why the input schema deliberately declares no enum.
        AgentNavigationResponse<RankedResult> a =
                tool(new McpRetrievalFacade(service)).handle(toolArgs("NOT-A-MODE"));
        AgentNavigationResponse<RankedResult> b = new RetrievalCliFacade(service)
                .searchForAgent(LONG_QUERY, null, null, mode("NOT-A-MODE"));
        assertThat(ids(a)).isEqualTo(ids(b));
        assertThat(a.queryReduction()).isEqualTo(b.queryReduction());
    }

    @Test
    void aBelowThresholdQueryCarriesNoReductionOnEitherSurface() {
        RetrievalService service = service();
        AgentNavigationResponse<RankedResult> response = tool(new McpRetrievalFacade(service))
                .handle(Map.of("query", "OrderService", "maxResults", 20,
                        "maxResponseSize", 1_000_000, "minScore", 0.0, "queryMode", "auto"));
        assertThat(response.queryReduction()).isNull();
        assertThat(new RetrievalCliFacade(service)
                .searchForAgent("OrderService", null, null, mode("auto")).queryReduction()).isNull();
        assertThat(SearchArtifactsTool.toPayload(response, DetailLevel.STANDARD))
                .doesNotContainKey("queryReduction");
    }

    @Test
    void theLiveNonJsonRenderTellsTheOperatorTheirQueryWasRewritten() {
        // The path an operator actually sees on `er search --format plain|markdown`, and the one a
        // first pass missed: SearchCommand.render also carries the notice but is reached only from
        // tests — JavaRetrievalCli:485 renders through SearchResultsRenderer. Without this, the CLI
        // returns rows for a query the operator did not type, with no notice at all.
        RetrievalService service = service();
        AgentNavigationResponse<RankedResult> guarded =
                service.searchArtifactsForAgent(LONG_QUERY, null, null, mode("auto"));
        String rendered = new io.effective.retrieval.mcp.render.SearchResultsRenderer(
                io.effective.retrieval.mcp.render.ResponseFormat.MARKDOWN).render(guarded);

        assertThat(rendered).contains("Query reduced");
        assertThat(rendered).contains("--query-mode verbatim");
        assertThat(rendered).contains(guarded.queryReduction().executedQuery());

        // ...and says NOTHING when the guard did nothing, so an unguarded search reads exactly as
        // it did before the feature.
        AgentNavigationResponse<RankedResult> plain =
                service.searchArtifactsForAgent("OrderService", null, null, mode("auto"));
        assertThat(new io.effective.retrieval.mcp.render.SearchResultsRenderer(
                io.effective.retrieval.mcp.render.ResponseFormat.MARKDOWN).render(plain))
                .doesNotContain("Query reduced");
    }

    private static SearchArtifactsTool tool(McpRetrievalFacade facade) {
        return new SearchArtifactsTool(facade);
    }

    /** The MCP argument map, matching the fixture's controls so the two arms are comparable. */
    private static Map<String, Object> toolArgs(String queryMode) {
        return Map.of("query", LONG_QUERY, "maxResults", 20, "maxResponseSize", 1_000_000,
                "minScore", 0.0, "queryMode", queryMode, "subjectAnchor", true);
    }

    private static Class<?> failureOf(Runnable call) {
        try {
            call.run();
            return null;
        } catch (RuntimeException ex) {
            return ex.getClass();
        }
    }

    private static List<String> ids(AgentNavigationResponse<RankedResult> r) {
        return r.data().stream().map(RankedResult::artifactId).toList();
    }
}
