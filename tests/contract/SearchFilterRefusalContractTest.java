package contract;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.cli.JavaRetrievalCli;
import io.effective.retrieval.cli.RetrievalCliFacade;
import io.effective.retrieval.core.api.model.AgentNavigationResponse;
import io.effective.retrieval.core.api.model.DetailLevel;
import io.effective.retrieval.core.api.model.PageInfo;
import io.effective.retrieval.core.api.model.QueryFilters;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.TestScope;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.core.runtime.service.resolve.ResolveSymbolOutcome;
import io.effective.retrieval.core.runtime.service.resolve.ResolveSymbolRequest;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import io.effective.retrieval.mcp.McpRetrievalFacade;
import io.effective.retrieval.mcp.tools.SearchArtifactsTool;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class SearchFilterRefusalContractTest {
    private static final String QUERY = "OrderService";
    private static final String HIT = "java.class:com.example.orders.OrderService";
    private static final String CODE = "search.filter_too_complex";
    private static final String COMPLEX_TOKEN = "a".repeat(315);
    private static final String COMPLEX_GLOB = "*a?".repeat(128) + "Z";
    private static final String DERIVED_REGEX_FRAGMENT = "[^/]*a[^/]".repeat(3);
    private static final String MALFORMED_CURSOR = "cursor-for-a-request-that-must-not-execute";

    @TempDir
    Path root;
    private CountingService service;

    @BeforeEach
    void index() {
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.index(QueryGuardBaselineFixture.artifacts(), QueryGuardBaselineFixture.GENERATION);
        service = new CountingService(search, root);
    }

    @AfterEach
    void release() {
        service.release();
    }

    @ParameterizedTest
    @CsvSource({"requiredTokens, --required", "prohibitedTokens, --prohibited", "pathFilter, --path"})
    void cliCommandReturnsARefusalPageInsteadOfAnEngineError(String control, String flag) {
        String cursor = cursorFromSuccessfulSearch();

        CliPage page = runCli(flag, rejected(control), cursor);

        assertThat(page.exit()).as(page.err()).isZero();
        assertThat(page.err()).isEmpty();
        assertThat(page.json()).contains("\"diagnostics\":[\"" + CODE + "\"]")
                .contains("\"suggestedPatch\":{\"filter\":\"" + control + "\"}")
                .doesNotContain(rejected(control), DERIVED_REGEX_FRAGMENT, cursor,
                        "TooComplexToDeterminizeException", "\"data\"", "\"cursor\"");
    }

    @ParameterizedTest
    @CsvSource({"requiredTokens, --required", "prohibitedTokens, --prohibited", "pathFilter, --path"})
    void mcpToolAndCliExposeTheSameBoundedRefusal(String control, String flag) {
        String cursor = cursorFromSuccessfulSearch();
        SearchArtifactsTool tool = new SearchArtifactsTool(new McpRetrievalFacade(service));

        AgentNavigationResponse<RankedResult> response = tool.handle(Map.of(
                "query", QUERY, "maxResults", 1, "minScore", 0.0, "maxResponseSize", 1_000_000,
                "cursor", cursor, control, List.of(rejected(control))));

        assertRefusal(response, control);
        assertThat(response.generationId()).isEqualTo(QueryGuardBaselineFixture.GENERATION);
        String json = ResponseJson.toJson(SearchArtifactsTool.toPayload(response, DetailLevel.STANDARD));
        assertThat(json).doesNotContain(rejected(control), DERIVED_REGEX_FRAGMENT, cursor,
                "TooComplexToDeterminizeException");
        assertThat(runCli(flag, rejected(control), cursor).json()).isEqualTo(json);
    }

    @Test
    void failurePrecedesSubjectExpansionAndDoesNotPoisonTheNextSearch() {
        var valid = QueryGuardBaselineFixture.controls().withSubjectSeed(true).withGraphExpand(true);
        var invalid = new QueryFilters(Set.of(), Set.of(), Set.of(COMPLEX_TOKEN), Set.of(), TestScope.ANY, Set.of());

        var refusal = service.searchArtifactsForAgent(QUERY, null, null, valid.withQueryFilters(invalid), MALFORMED_CURSOR);

        assertRefusal(refusal, "requiredTokens");
        assertThat(service.subjectResolutions).isZero();
        var recovered = service.searchArtifactsForAgent(QUERY, null, null, valid);
        assertThat(recovered.data()).extracting(RankedResult::artifactId).startsWith(HIT);
        assertThat(recovered.diagnostics()).doesNotContain(CODE);
        assertThat(service.subjectResolutions).isEqualTo(1);
    }

    @Test
    void multipleFailingControlsReportTheExistingFirstControl() {
        var all = new QueryFilters(Set.of(), Set.of(), Set.of(COMPLEX_TOKEN), Set.of(COMPLEX_TOKEN),
                TestScope.ANY, Set.of(COMPLEX_GLOB));
        var lastTwo = new QueryFilters(Set.of(), Set.of(), Set.of(), Set.of(COMPLEX_TOKEN),
                TestScope.ANY, Set.of(COMPLEX_GLOB));
        var controls = QueryGuardBaselineFixture.controls();

        assertRefusal(service.searchArtifactsForAgent(QUERY, null, null, controls.withQueryFilters(all)),
                "requiredTokens");
        assertRefusal(service.searchArtifactsForAgent(QUERY, null, null, controls.withQueryFilters(lastTwo)),
                "prohibitedTokens");
    }

    @Test
    void refusalOmitsExecutionDisclosureForAnAutoReducedQuery() {
        String query = QueryGuardBaselineFixture.overThresholdQuery();
        var controls = QueryGuardBaselineFixture.controls();
        var filters = new QueryFilters(Set.of(), Set.of(), Set.of(COMPLEX_TOKEN), Set.of(), TestScope.ANY, Set.of());

        var accepted = service.searchArtifactsForAgent(query, null, null, controls);
        assertThat(accepted.data()).isNotEmpty();
        assertThat(accepted.queryReduction()).isNotNull();

        var refusal = service.searchArtifactsForAgent(query, null, null, controls.withQueryFilters(filters));
        assertRefusal(refusal, "requiredTokens");
        assertThat(refusal.queryReduction()).isNull();
        String json = ResponseJson.toJson(SearchArtifactsTool.toPayload(refusal, DetailLevel.STANDARD));
        assertThat(json).doesNotContain("\"queryReduction\"", "\"executedQuery\"");
    }

    private String cursorFromSuccessfulSearch() {
        var controls = QueryGuardBaselineFixture.controls().withMaxResults(1);
        var first = service.searchArtifactsForAgent(QUERY, null, null, controls);
        assertThat(first.data()).extracting(RankedResult::artifactId).containsExactly(HIT);
        assertThat(first.continuation()).isNotNull();
        String cursor = first.continuation().cursor();
        var next = service.searchArtifactsForAgent(QUERY, null, null, controls, cursor);
        assertThat(next.data()).extracting(RankedResult::artifactId).isNotEmpty().doesNotContain(HIT);
        return cursor;
    }

    private static void assertRefusal(AgentNavigationResponse<RankedResult> response, String control) {
        assertThat(response.diagnostics()).containsExactly(CODE);
        assertThat(response.data()).isEmpty();
        assertThat(response.followupHandles()).isEmpty();
        assertThat(response.pageInfo()).isEqualTo(new PageInfo(0, 0, false, 0, null, 0, 0));
        assertThat(response.truncated()).isFalse();
        assertThat(response.continuation()).isNull();
        assertThat(response.queryBounds()).isNullOrEmpty();
        assertThat(response.queryGrounding()).isNull();
        assertThat(response.refinementHints()).singleElement().satisfies(hint -> {
            assertThat(hint.reason()).isEqualTo(CODE);
            assertThat(hint.suggestedPatch()).containsExactlyEntriesOf(Map.of("filter", control));
            assertThat(hint.expectedEffect()).isEqualTo("Use a simpler equivalent " + control + " filter and retry.");
        });
    }

    private static String rejected(String control) {
        return control.equals("pathFilter") ? COMPLEX_GLOB : COMPLEX_TOKEN;
    }

    private CliPage runCli(String flag, String value, String cursor) {
        ByteArrayOutputStream stdout = new ByteArrayOutputStream();
        ByteArrayOutputStream stderr = new ByteArrayOutputStream();
        int exit;
        try (PrintStream out = new PrintStream(stdout, true, StandardCharsets.UTF_8);
                PrintStream err = new PrintStream(stderr, true, StandardCharsets.UTF_8)) {
            exit = JavaRetrievalCli.execute(new String[]{"search", QUERY, flag, value, "--cursor", cursor,
                    "--max-results", "1", "--max-response-size", "1000000", "--min-score", "0", "--format", "json"},
                    new RetrievalCliFacade(service), out, err);
        }
        return new CliPage(exit, stdout.toString(StandardCharsets.UTF_8).strip(),
                stderr.toString(StandardCharsets.UTF_8));
    }

    private record CliPage(int exit, String json, String err) {}

    private static final class CountingService extends RetrievalService {
        private int subjectResolutions;

        CountingService(LuceneArtifactSearch search, Path root) {
            super(null, search, new GraphTraversalService(), new GraphSnapshotStore(), new IndexingManifestStore(), root);
        }

        @Override
        protected ResolveSymbolOutcome resolveSymbolForSearch(ResolveSymbolRequest request) {
            subjectResolutions++;
            return super.resolveSymbolForSearch(request);
        }
    }
}
