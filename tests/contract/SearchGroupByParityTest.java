package contract;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.cli.JavaRetrievalCli;
import io.effective.retrieval.cli.RetrievalCliFacade;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.mcp.McpResponseTruncator;
import io.effective.retrieval.mcp.McpRetrievalFacade;
import io.effective.retrieval.mcp.tools.RenderControls;
import io.effective.retrieval.mcp.tools.SearchArtifactsTool;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 407 (FR-001, FR-007, T022, US1-AS6) — the grouped page is one contract on both surfaces.
 *
 * <p>Driven through the two FACADES over one service (the {@code EnvelopeMcpCliParityTest} lesson: a
 * test that called the service twice would compare a path with itself). The CLI side is the real
 * {@code search --group-by file --format json} command, its stdout; the MCP side is the parse
 * {@code SearchArtifactsRegistration} performs (handle, {@link RenderControls#of}, {@code toPayload})
 * served through the gateway's {@link McpResponseTruncator}.
 */
class SearchGroupByParityTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String QUERY = "OrderService";

    @TempDir
    Path projectRoot;

    @Test
    void theGroupedPageIsByteIdenticalOnCliAndMcp() {
        RetrievalService service = EnvelopeEchoBaselineFixture.fixtureService(projectRoot);
        // Control first: if the flat pages already differed, grouped parity would be asserted over a
        // premise that does not hold.
        assertThat(cli(service, "search", QUERY, "--format", "json"))
                .isEqualTo(mcp(service, Map.of("query", QUERY)));

        String cli = cli(service, "search", QUERY, "--group-by", "file", "--format", "json");
        String mcp = mcp(service, Map.of("query", QUERY, "groupBy", "file"));

        assertThat(cli).contains("\"files\":[").doesNotContain("\"data\":[");
        assertThat(cli).isEqualTo(mcp);
    }

    @Test
    void aCursorResumesAcrossProjectionsAndServesTheSameRows() throws Exception {
        RetrievalService service = EnvelopeEchoBaselineFixture.fixtureService(projectRoot);
        Map<String, Object> first = new LinkedHashMap<>(Map.of("query", QUERY, "maxResults", 3));
        String cursorFromFlat = cursor(mcp(service, first));
        first.put("groupBy", "file");
        String cursorFromGrouped = cursor(mcp(service, first));
        assertThat(cursorFromGrouped).as("FR-007: the projection is outside the cursor fingerprint")
                .isEqualTo(cursorFromFlat);

        String flatPage2 = mcp(service, Map.of("query", QUERY, "maxResults", 3, "cursor", cursorFromGrouped));
        String groupedPage2 = mcp(service, Map.of("query", QUERY, "maxResults", 3, "cursor", cursorFromFlat,
                "groupBy", "file"));

        List<String> flatIds = rowIds(flatPage2);
        assertThat(flatIds).as("page 2 is not empty, or the comparison is vacuous").isNotEmpty();
        assertThat(rowIds(groupedPage2)).isEqualTo(flatIds);
    }

    private static String cursor(String page) throws Exception {
        JsonNode cursor = JSON.readTree(page).path("pageInfo").path("cursor");
        assertThat(cursor.isTextual()).as("page 1 must offer a cursor: %s", page).isTrue();
        return cursor.asText();
    }

    /** Row ids in rank order, from {@code data[]} or from {@code files[].artifacts[]}. */
    private static List<String> rowIds(String page) throws Exception {
        JsonNode root = JSON.readTree(page);
        List<JsonNode> rows = new ArrayList<>();
        root.path("data").forEach(rows::add);
        for (JsonNode file : root.path("files")) {
            file.path("artifacts").forEach(rows::add);
        }
        rows.sort(Comparator.comparingDouble(r -> r.path("rank").asDouble()));
        return rows.stream().map(r -> r.path("id").asText()).toList();
    }

    private static String mcp(RetrievalService service, Map<String, Object> args) {
        SearchArtifactsTool tool = new SearchArtifactsTool(new McpRetrievalFacade(service));
        Object payload = SearchArtifactsTool.toPayload(tool.handle(args), RenderControls.of(args));
        return ResponseJson.toJson(new McpResponseTruncator().enforce(tool.descriptor(), payload));
    }

    private static String cli(RetrievalService service, String... args) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        int exit = JavaRetrievalCli.execute(args, new RetrievalCliFacade(service),
                new PrintStream(out, true, StandardCharsets.UTF_8), new PrintStream(err, true, StandardCharsets.UTF_8));
        assertThat(exit).as("cli exit; stderr: %s", err.toString(StandardCharsets.UTF_8)).isZero();
        return out.toString(StandardCharsets.UTF_8).strip();
    }
}
