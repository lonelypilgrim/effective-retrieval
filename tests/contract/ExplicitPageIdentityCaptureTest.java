import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import io.effective.retrieval.core.api.model.AgentNavigationResponse;
import io.effective.retrieval.core.api.model.PageInfo;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.RefinementHint;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.mcp.McpRetrievalFacade;
import io.effective.retrieval.mcp.tools.SearchArtifactsTool;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Feature 389 (FR-007, SC-003): explicit-{@code maxResults} callers see nothing. The oracle is a
 * capture taken on a scratch worktree of the branch BASE ({@value #BASE}) — never regenerated on the
 * branch, because a capture regenerated after the change would pin the change to itself (387's and
 * 388's lesson). Cells are every candidate page size plus 1 and 100, so whichever value the decision
 * run picks is already in the oracle before it is picked (plan-gate fold).
 *
 * <p>Per cell the recorded fields are exactly the FR-007 cells — row ids in order, scores, the
 * {@code pageInfo} fields, hint reasons — and, since {@code SearchCursorCodec} is deterministic (no
 * clock, no randomness; verified by two consecutive captures being byte-identical), the cursor string
 * itself. Generation ids and timings are not recorded: they are not part of the contract.
 *
 * <p>Capture mode needs BOTH {@code -Dpage.capture=true} and {@code -Dpage.capture.confirm=<base>}
 * (385's two-property discipline), and writes to {@code -Dpage.capture.out}.
 */
class ExplicitPageIdentityCaptureTest {

    static final String BASE = "942cf1976";
    static final List<Integer> CELLS = List.of(1, 20, 25, 30, 40, 100);
    static final String RESOURCE = "/389-captures/explicit-head.json";

    private static final ObjectMapper JSON = new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT);

    @TempDir
    Path projectRoot;

    private static Map<String, Object> cell(RetrievalService service, int maxResults) {
        AgentNavigationResponse<RankedResult> response = new SearchArtifactsTool(new McpRetrievalFacade(service))
                .handle(Map.of("query", PageDefaultFixture.QUERY, "maxResults", maxResults,
                        "maxResponseSize", 1_000_000,
                        // Feature 483 flipped the served subjectAnchor default on. The oracle is a capture
                        // from the 389 base and is never regenerated, so the request states the posture it
                        // was taken under. 482 FR-008: explicit false serves the pre-flip default byte for byte.
                        "subjectAnchor", false));
        Map<String, Object> out = new LinkedHashMap<>();
        List<String> ids = new ArrayList<>();
        List<Double> scores = new ArrayList<>();
        List<String> phases = new ArrayList<>();
        for (RankedResult r : response.data()) {
            ids.add(r.id());
            scores.add(r.score());
            phases.add(r.matchPhase().name());
        }
        out.put("ids", ids);
        out.put("scores", scores);
        out.put("phases", phases);
        PageInfo info = response.pageInfo();
        Map<String, Object> page = new LinkedHashMap<>();
        page.put("total", info.total());
        page.put("returned", info.returned());
        page.put("hasMore", info.hasMore());
        page.put("omittedCount", info.omittedCount());
        page.put("cursor", info.cursor());
        out.put("pageInfo", page);
        List<String> hints = new ArrayList<>();
        for (RefinementHint hint : response.refinementHints() == null ? List.<RefinementHint>of()
                : response.refinementHints()) {
            hints.add(hint.reason());
        }
        out.put("hints", hints);
        out.put("truncated", response.truncated());
        return out;
    }

    static Map<String, Object> captureAll(RetrievalService service) {
        Map<String, Object> doc = new LinkedHashMap<>();
        doc.put("base", BASE);
        doc.put("query", PageDefaultFixture.QUERY);
        Map<String, Object> cells = new LinkedHashMap<>();
        for (int k : CELLS) {
            cells.put(Integer.toString(k), cell(service, k));
        }
        doc.put("cells", cells);
        return doc;
    }

    @Test
    void captureOnTheBaseTree() throws IOException {
        assumeTrue(Boolean.getBoolean("page.capture"), "capture mode only");
        String confirm = System.getProperty("page.capture.confirm");
        assertThat(confirm).as("the capture must name the base tree it runs on").isEqualTo(BASE);
        Path out = Path.of(System.getProperty("page.capture.out"));
        RetrievalService service = PageDefaultFixture.fixtureService(projectRoot);
        Map<String, Object> doc = captureAll(service);
        // Determinism: a second pass over the same service must reproduce the first byte for byte,
        // or the cursor (or the ordering) is not a stable oracle and must be dropped from the cells.
        assertThat(JSON.writeValueAsString(captureAll(service))).isEqualTo(JSON.writeValueAsString(doc));
        Files.createDirectories(out.getParent());
        Files.writeString(out, JSON.writeValueAsString(doc));
    }

    @Test
    void everyExplicitSizeIsIdenticalToTheBaseTreeCapture() throws IOException {
        JsonNode expected;
        try (InputStream in = ExplicitPageIdentityCaptureTest.class.getResourceAsStream(RESOURCE)) {
            assertThat(in).as("the base-tree capture %s must be committed (T003)", RESOURCE).isNotNull();
            expected = JSON.readTree(in);
        }
        assertThat(expected.path("base").asText()).isEqualTo(BASE);
        assertThat(expected.path("cells").size()).as("six cells: every candidate plus 1 and 100").isEqualTo(6);
        RetrievalService service = PageDefaultFixture.fixtureService(projectRoot);
        JsonNode actual = JSON.valueToTree(captureAll(service));
        for (int k : CELLS) {
            String key = Integer.toString(k);
            // Feature 507 (FR-006): no artifact is named by the query, so every cell's last hint is the resolve
            // pointer; it is removed, after checking it is there and last, before the base-tree comparison.
            com.fasterxml.jackson.databind.node.ArrayNode hints =
                    (com.fasterxml.jackson.databind.node.ArrayNode) actual.path("cells").path(key).path("hints");
            assertThat(hints.get(hints.size() - 1).asText()).as("maxResults=%d: the 507 pointer is last", k)
                    .isEqualTo(io.effective.retrieval.core.api.model.SearchDiagnosticCodes.NO_EXACT_MATCH);
            hints.remove(hints.size() - 1);
            assertThat(actual.path("cells").path(key))
                    .as("maxResults=%d: ids, scores, phases, pageInfo, hints identical to the base tree", k)
                    .isEqualTo(expected.path("cells").path(key));
        }
    }
}
