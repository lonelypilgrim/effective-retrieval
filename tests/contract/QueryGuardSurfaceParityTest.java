package contract;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.cli.RetrievalCliFacade;
import io.effective.retrieval.core.api.model.AgentNavigationResponse;
import io.effective.retrieval.core.api.model.DetailLevel;
import io.effective.retrieval.core.api.model.QueryGuardBounds;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.SearchDiagnosticCodes;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.mcp.McpRetrievalFacade;
import io.effective.retrieval.mcp.tools.SearchArtifactsTool;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 393 (T013, C5): the four arms, asserted ABSOLUTELY on each surface and identically between
 * them.
 *
 * <p>Relative parity alone would false-green this feature: two facades that both bypassed the shared
 * overload would agree with each other and prove nothing. So each arm states what the served
 * reduction must contain — and the four arms state four DIFFERENT things, because "identical to the
 * pre-feature build" means the reduction key is PRESENT on two of them and ABSENT on one.
 *
 * <p>Driven through the two facades, never the service twice (384's parity rule). Parity is asserted
 * on the ranked ids and on the reduction rather than on the whole serialized envelope, following
 * {@link QueryGuardMcpCliParityTest}: the two surfaces resolve some unrelated controls from
 * different defaults, so whole-payload equality would be a different contract than this one.
 */
class QueryGuardSurfaceParityTest {

    @TempDir
    Path projectRoot;

    private static final String BODY = QueryGuardPassThroughFixture.identifierBlindBody();

    private record Served(AgentNavigationResponse<RankedResult> mcp, AgentNavigationResponse<RankedResult> cli) {
    }

    private Served serve(String query) {
        RetrievalService service = QueryGuardBaselineFixture.fixtureService(projectRoot);
        AgentNavigationResponse<RankedResult> mcp =
                new SearchArtifactsTool(new McpRetrievalFacade(service)).handle(Map.of(
                        "query", query, "maxResults", 20, "maxResponseSize", 1_000_000,
                        "minScore", 0.0, "queryMode", "auto"));
        AgentNavigationResponse<RankedResult> cli = new RetrievalCliFacade(service)
                .searchForAgent(query, null, null, QueryGuardBaselineFixture.controls().withQueryMode("auto"));
        return new Served(mcp, cli);
    }

    private static List<String> ids(AgentNavigationResponse<RankedResult> response) {
        return response.data().stream().map(RankedResult::artifactId).toList();
    }

    /** Both surfaces agree, and the rendered payload carries the record the caller reads. */
    private void assertParity(Served served) {
        assertThat(ids(served.cli())).as("same rows").isEqualTo(ids(served.mcp()));
        assertThat(served.cli().queryReduction()).as("same reduction record")
                .isEqualTo(served.mcp().queryReduction());
        Map<String, Object> payload = SearchArtifactsTool.toPayload(served.mcp(), DetailLevel.STANDARD);
        if (served.mcp().queryReduction() == null) {
            assertThat(payload).as("absent, not null (RC-003)").doesNotContainKey("queryReduction");
            return;
        }
        assertThat(payload).containsKey("queryReduction");
        @SuppressWarnings("unchecked")
        Map<String, Object> rendered = (Map<String, Object>) payload.get("queryReduction");
        assertThat(rendered).containsExactly(
                Map.entry("mode", served.mcp().queryReduction().mode()),
                Map.entry("reason", served.mcp().queryReduction().reason()),
                Map.entry("executedQuery", served.mcp().queryReduction().executedQuery()),
                Map.entry("originalLength", served.mcp().queryReduction().originalLength()),
                Map.entry("extractedTermCount", served.mcp().queryReduction().extractedTermCount()));
    }

    // ------------------------------------------------------------------ arm 1: 499, identity

    @Test
    void arm499KeepsTheLeadingWindowOnBothSurfaces() {
        String query = QueryGuardPassThroughFixture.leadingRun("-", 498, BODY);
        Served served = serve(query);
        assertParity(served);
        for (AgentNavigationResponse<RankedResult> response : List.of(served.mcp(), served.cli())) {
            assertThat(response.queryReduction()).as("499 reduces today and must keep reducing").isNotNull();
            assertThat(response.queryReduction().reason()).isEqualTo(QueryGuardBounds.REASON_BLANK_FALLBACK);
            assertThat(response.queryReduction().executedQuery()).isEqualTo("-".repeat(498) + "\nh");
            assertThat(response.queryReduction().extractedTermCount()).isZero();
            assertThat(response.queryReduction().originalLength())
                    .isEqualTo(QueryGuardPassThroughFixture.codePoints(query));
        }
    }

    // ------------------------------------------------------------------ arm 2: 500, re-anchored

    @Test
    void arm500ReAnchorsOnBothSurfaces() {
        String query = QueryGuardPassThroughFixture.leadingRun("-", 499, BODY);
        Served served = serve(query);
        assertParity(served);
        for (AgentNavigationResponse<RankedResult> response : List.of(served.mcp(), served.cli())) {
            assertThat(response.queryReduction()).isNotNull();
            assertThat(response.queryReduction().reason()).isEqualTo(QueryGuardBounds.REASON_BLANK_FALLBACK);
            assertThat(response.queryReduction().executedQuery())
                    .isEqualTo(BODY.substring(0, QueryGuardBounds.BLANK_FALLBACK));
            assertThat(response.queryReduction().originalLength())
                    .isEqualTo(QueryGuardPassThroughFixture.codePoints(query));
        }
    }

    // ------------------------------------------------------------------ arm 3: punctuation only

    @Test
    void armPunctuationIsReportedAndIsNotTreatedAsAnEmptyQuery() {
        // Pure punctuation, no surrounding whitespace: the two surfaces see the SAME text, which is
        // what lets this arm assert parity at all (see the divergence test at the bottom).
        String query = "-".repeat(1_500);
        Served served = serve(query);
        assertParity(served);
        for (AgentNavigationResponse<RankedResult> response : List.of(served.mcp(), served.cli())) {
            assertThat(response.queryReduction()).as("not blank, so nothing else owns it").isNotNull();
            assertThat(response.queryReduction().reason()).isEqualTo(QueryGuardBounds.REASON_BLANK_FALLBACK);
            assertThat(response.queryReduction().executedQuery())
                    .isEqualTo("-".repeat(QueryGuardBounds.BLANK_FALLBACK));
            assertThat(response.diagnostics())
                    .as("the empty-query diagnostic belongs to isBlank() queries, and this is not one")
                    .doesNotContain(SearchDiagnosticCodes.EMPTY_QUERY_NO_ENUMERATION);
        }
    }

    // ------------------------------------------------------------------ arm 4: spaces only

    @Test
    void armSpacesKeepsTheEmptyQueryOwnerAndCarriesNoReductionKey() {
        Served served = serve(" ".repeat(QueryGuardBounds.OUTPUT_CAP + 500));
        assertParity(served);
        for (AgentNavigationResponse<RankedResult> response : List.of(served.mcp(), served.cli())) {
            assertThat(response.queryReduction()).as("a blank query goes to the path that claims it").isNull();
            assertThat(response.diagnostics()).contains(SearchDiagnosticCodes.EMPTY_QUERY_NO_ENUMERATION);
        }
    }

    @Test
    void theFourArmsDoNotAllTakeTheSameBranch() {
        // Without this, four arms that all reduced identically would look like four checks and be
        // one. Each arm is distinguished by the value that names its branch.
        Served run499 = serve(QueryGuardPassThroughFixture.leadingRun("-", 498, BODY));
        Served run500 = serve(QueryGuardPassThroughFixture.leadingRun("-", 499, BODY));
        Served punctuation = serve("-".repeat(1_500));
        Served spaces = serve(" ".repeat(QueryGuardBounds.OUTPUT_CAP + 500));

        assertThat(run499.mcp().queryReduction().executedQuery())
                .isNotEqualTo(run500.mcp().queryReduction().executedQuery());
        assertThat(punctuation.mcp().queryReduction().executedQuery())
                .isNotEqualTo(run500.mcp().queryReduction().executedQuery());
        assertThat(spaces.mcp().queryReduction()).isNull();
    }

    // ------------------------------------------------------------------ a divergence this feature did NOT introduce

    /**
     * <strong>A pre-existing MCP/CLI divergence, recorded rather than hidden.</strong>
     *
     * <p>{@code SearchArtifactsTool} reads every string argument through a helper that calls
     * {@code String.trim()}, so the MCP surface hands the guard a query with its leading and trailing
     * ASCII whitespace already removed while {@code er search} hands it the caller's text. For a
     * query that is over the threshold ONLY because of that whitespace, the two surfaces therefore
     * disagree about whether the guard runs at all.
     *
     * <p>It is older than this feature and this feature narrows it. Before feature 393 the two
     * surfaces executed DIFFERENT TEXT on such an input — the CLI passed the whole 1,500 code points
     * through (measured) while MCP searched the trimmed 300. Now they execute the SAME text and
     * differ only in whether the reduction is reported. Closing it means deciding whether the guard's
     * input is the caller's bytes or the tool's normalised ones, which changes {@code originalLength}
     * on a surface this feature is not otherwise touching. Filed as ROADMAP {@code #298}.
     *
     * <p>This test asserts the CURRENT behaviour exactly, so the successor row starts from a
     * measurement and so a silent change here fails rather than passes.
     */
    @Test
    void mcpTrimsTheQueryAndTheCliDoesNotWhichIsRoadmap298() {
        String query = " ".repeat(1_200) + "-".repeat(300);
        Served served = serve(query);

        assertThat(served.cli().queryReduction())
                .as("the CLI sees 1,500 code points and the guard runs")
                .isNotNull();
        assertThat(served.cli().queryReduction().originalLength()).isEqualTo(1_500);
        assertThat(served.cli().queryReduction().executedQuery()).isEqualTo("-".repeat(300));

        assertThat(served.mcp().queryReduction())
                .as("MCP trims first, so the guard sees 300 code points and does nothing")
                .isNull();

        assertThat(ids(served.cli()))
                .as("the executed TEXT now agrees on both surfaces even though the report does not — "
                        + "which is the half of this divergence feature 393 closed")
                .isEqualTo(ids(served.mcp()));
    }
}
