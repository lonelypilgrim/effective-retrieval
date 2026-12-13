import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.cli.JavaRetrievalCli;
import io.effective.retrieval.cli.RetrievalCliFacade;
import io.effective.retrieval.core.api.model.AgentNavigationResponse;
import io.effective.retrieval.core.api.model.MatchPhase;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.mcp.McpRetrievalFacade;
import io.effective.retrieval.mcp.tools.SearchArtifactsTool;
import io.effective.retrieval.mcp.tools.ToolDocsService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 389 (FR-001/FR-002, contract C1/C2, US1 AS2, US3 AS2): the declared default of
 * {@code maxResults} is the number a request WITHOUT {@code maxResults} actually gets — on MCP through
 * the tool handle and on the CLI through the option parser (the CLI's fallback lives in
 * {@code JavaRetrievalCli.search}, above the facade; observing the facade would only show the record
 * default and could not tell the two apart).
 *
 * <p>The served number is observed, never compared to a constant: the expected value is read from the
 * served schema, and the page is counted. The fixture carries graph-appendix rows on every page
 * (default {@code graphExpand}), so the count is over NON-appendix rows and proves the cap is the
 * non-appendix cap (365: the page may carry up to 25 appendix rows beyond it, plus up to 10 rows promoted
 * out of the lexical block under reserved-budget placement, feature 473). Rows are small enough
 * that the largest candidate page stays under the 32,768-byte default bound, so 387's truncation
 * cannot fire and the pin never confuses the cap with the bound.
 */
class SearchPageDefaultServedTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final int DEFAULT_MAX_RESPONSE_SIZE = 32_768;

    @TempDir
    Path projectRoot;

    /** The declared default, read from the served {@code params} docs — the value an agent sees. */
    static int declaredDefault() {
        JsonNode maxResults = JSON.valueToTree(ToolDocsService.docs("search_artifacts", "params"))
                .path("properties").path("maxResults");
        assertThat(maxResults.path("default").isInt())
                .as("search_artifacts must declare an integer default for maxResults (FR-001)")
                .isTrue();
        return maxResults.path("default").asInt();
    }

    private static long nonAppendix(AgentNavigationResponse<RankedResult> response) {
        return response.data().stream().filter(r -> r.matchPhase() != MatchPhase.GRAPH).count();
    }

    private static long appendix(AgentNavigationResponse<RankedResult> response) {
        return response.data().stream().filter(r -> r.matchPhase() == MatchPhase.GRAPH).count();
    }

    private static List<String> nonAppendixIds(AgentNavigationResponse<RankedResult> response) {
        return response.data().stream().filter(r -> r.matchPhase() != MatchPhase.GRAPH)
                .map(RankedResult::id).toList();
    }

    @Test
    void theMcpToolServesTheDeclaredNumberOfNonAppendixRowsWhenMaxResultsIsOmitted() {
        int declared = declaredDefault();
        assertThat(PageDefaultFixture.LEXICAL_MATCHES)
                .as("the fixture must hold more matches than the default, or hasMore proves nothing")
                .isGreaterThan(declared);
        RetrievalService service = PageDefaultFixture.fixtureService(projectRoot);

        AgentNavigationResponse<RankedResult> response = new SearchArtifactsTool(new McpRetrievalFacade(service))
                .handle(Map.of("query", PageDefaultFixture.QUERY));

        assertThat(nonAppendix(response)).as("non-appendix rows == the declared default").isEqualTo(declared);
        assertThat(appendix(response))
                .as("the page carries the fixture's appendix rows, so the count above is the NON-appendix cap (C2)")
                .isEqualTo(PageDefaultFixture.CALLERS);
        assertThat(response.pageInfo().hasMore()).isTrue();
        assertThat(response.pageInfo().cursor()).isNotNull();
        assertThat(response.truncated()).as("387's bound must not be what sized this page").isFalse();
        assertThat(response.responseSizeBytes()).isLessThan(DEFAULT_MAX_RESPONSE_SIZE);
    }

    @Test
    void theCliServesTheSameDeclaredNumberThroughItsOwnOptionParser() throws Exception {
        int declared = declaredDefault();
        RetrievalService service = PageDefaultFixture.fixtureService(projectRoot);
        ByteArrayOutputStream stdout = new ByteArrayOutputStream();
        ByteArrayOutputStream stderr = new ByteArrayOutputStream();

        int exit = JavaRetrievalCli.execute(new String[] {"search", PageDefaultFixture.QUERY, "--format", "json"},
                new RetrievalCliFacade(service), new PrintStream(stdout, true, StandardCharsets.UTF_8),
                new PrintStream(stderr, true, StandardCharsets.UTF_8));

        assertThat(exit).as("stderr: %s", stderr.toString(StandardCharsets.UTF_8)).isZero();
        JsonNode payload = JSON.readTree(stdout.toString(StandardCharsets.UTF_8));
        JsonNode defaults = payload.path("dataDefaults");
        long nonAppendix = 0;
        long appendix = 0;
        for (JsonNode row : payload.path("data")) {
            String phase = row.has("matchPhase") ? row.path("matchPhase").asText()
                    : defaults.path("matchPhase").asText();
            if (MatchPhase.GRAPH.name().equals(phase)) {
                appendix++;
            } else {
                nonAppendix++;
            }
        }
        assertThat(nonAppendix).as("CLI non-appendix rows == the declared default").isEqualTo(declared);
        assertThat(appendix).isPositive();
        assertThat(payload.path("pageInfo").path("hasMore").asBoolean()).isTrue();
        assertThat(payload.path("pageInfo").path("cursor").isTextual()).isTrue();
        assertThat(payload.path("truncated").asBoolean(false)).isFalse();
    }

    @Test
    void aCursorIssuedUnderAnExplicitTwentyIsHonouredAndTheNextPageIsSizedByTheDeclaredDefault() {
        // US3 AS2: a caller that paged with the old default (20) and then continues without
        // maxResults — the cursor advances (no parameter-mismatch reset) and the page follows the
        // declared default, whatever the decision made it.
        int declared = declaredDefault();
        RetrievalService service = PageDefaultFixture.fixtureService(projectRoot);
        SearchArtifactsTool tool = new SearchArtifactsTool(new McpRetrievalFacade(service));

        AgentNavigationResponse<RankedResult> first = tool.handle(
                Map.of("query", PageDefaultFixture.QUERY, "maxResults", 20));
        assertThat(nonAppendix(first)).isEqualTo(20);
        String cursor = first.pageInfo().cursor();
        assertThat(cursor).isNotNull();

        AgentNavigationResponse<RankedResult> second = tool.handle(
                Map.of("query", PageDefaultFixture.QUERY, "cursor", cursor));

        assertThat(second.diagnostics())
                .as("a different (omitted) maxResults must not reset the cursor")
                .noneMatch(d -> d.contains("cursor_parameter_mismatch"))
                .noneMatch(d -> d.contains("stale_cursor"));
        assertThat(nonAppendix(second)).as("page 2 is sized by the declared default").isEqualTo(declared);
        // The continuation is exact, not merely "moved on": page 2's non-appendix rows are the successors
        // of page 1's on the full ranked sequence, read from an explicit 100-row page of the same fixture
        // (diff-gate fold — a skip or a jump also changes the first id and shrinks omittedCount).
        List<String> sequence = nonAppendixIds(tool.handle(
                Map.of("query", PageDefaultFixture.QUERY, "maxResults", 100, "maxResponseSize", 1_000_000)));
        assertThat(nonAppendixIds(first)).isEqualTo(sequence.subList(0, 20));
        assertThat(nonAppendixIds(second)).isEqualTo(sequence.subList(20, 20 + declared));
        assertThat(second.pageInfo().omittedCount()).isLessThan(first.pageInfo().omittedCount());
    }

    @Test
    void aCursorMintedBelowTwentyDoesNotSurviveTheOmittedMaxResults() {
        // The served descriptions say "a cursor survives a different maxResults". Final-review finding:
        // the cursor fingerprint folds in the appendix placement token, whose parameters saturate at
        // maxResults >= 20 and differ for every smaller size — so a cursor minted at the 5–10 rows the
        // operator guide recommends, then continued with maxResults omitted (now 30), MISMATCHES and
        // paging restarts. Pinned here as the real contract; the descriptions are qualified to match.
        int declared = declaredDefault();
        RetrievalService service = PageDefaultFixture.fixtureService(projectRoot);
        SearchArtifactsTool tool = new SearchArtifactsTool(new McpRetrievalFacade(service));
        AgentNavigationResponse<RankedResult> small = tool.handle(
                Map.of("query", PageDefaultFixture.QUERY, "maxResults", 5));
        assertThat(nonAppendix(small)).isEqualTo(5);

        AgentNavigationResponse<RankedResult> continued = tool.handle(
                Map.of("query", PageDefaultFixture.QUERY, "cursor", small.pageInfo().cursor()));

        assertThat(continued.diagnostics()).anyMatch(d -> d.contains("cursor_parameter_mismatch"));
        List<String> sequence = nonAppendixIds(tool.handle(
                Map.of("query", PageDefaultFixture.QUERY, "maxResults", 100, "maxResponseSize", 1_000_000)));
        assertThat(nonAppendixIds(continued))
                .as("the mismatch resets paging to the first page, sized by the declared default")
                .isEqualTo(sequence.subList(0, declared));
    }
}
