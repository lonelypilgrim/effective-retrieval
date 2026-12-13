package io.effective.retrieval.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.DetailLevel;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import io.effective.retrieval.mcp.tools.SearchArtifactsTool;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 387, RC-005 merge-blocking leg (a): a REAL {@code search_artifacts} page — built by the real
 * tool over a real Lucene index of 200 artifacts — driven through the REAL callTool seam under a
 * lowered per-tool bound, asserted on the served stdout. This is the test that runs on every
 * {@code clean verify}; the live reproducer under {@code measurement/} is leg (b).
 *
 * <p>The request pins {@code maxResponseSize} high so the read model's own budget does NOT trim the
 * page — the gateway ceiling is the only bound engaged, which is the production situation this
 * feature exists for (the in-path estimator under-counts and the gateway fires inside its margin).
 */
class BoundedPageEndToEndTest {

    private static final String GENERATION = "gen-e2e-387";
    private static final int ROWS = 200;

    @TempDir
    Path projectRoot;

    private SearchArtifactsTool realTool() {
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        List<Artifact> artifacts = new ArrayList<>(ROWS);
        for (int i = 0; i < ROWS; i++) {
            String name = "OrderHandler" + i;
            String fqn = "com.example.orders.handler" + (i % 7) + "." + name;
            artifacts.add(new Artifact("java.class:" + fqn, "java.class", "orders", name, fqn,
                    "order handler " + i, "order handler processing order lines " + i,
                    "src/main/java/com/example/orders/" + name + ".java", Map.of(), "java-source", GENERATION,
                    List.of(new Evidence("java-source", "src/main/java/com/example/orders/" + name + ".java",
                            1, 40, "", "fixture", Confidence.EXACT))));
        }
        lucene.index(artifacts, GENERATION);
        RetrievalService service = new RetrievalService(null, lucene, new GraphTraversalService(),
                new GraphSnapshotStore(), new IndexingManifestStore(), projectRoot);
        return new SearchArtifactsTool(new McpRetrievalFacade(service));
    }

    private static Map<String, Object> request() {
        return Map.of("query", "order handler", "maxResults", 150, "maxResponseSize", 262_144,
                "deliveryPolicy", "direct");
    }

    private static List<String> ids(JsonNode data) {
        List<String> ids = new ArrayList<>();
        data.forEach(row -> ids.add(row.path("id").asText()));
        return ids;
    }

    @Test
    @DisplayName("a real over-bound search page is served as its leading prefix, reconciled, within the bound")
    void realSearchPageOverBoundIsServedAsItsPrefix() throws Exception {
        SearchArtifactsTool tool = realTool();
        java.util.function.Function<Map<String, Object>, Object> handler =
                in -> SearchArtifactsTool.toPayload(tool.handle(in), DetailLevel.STANDARD, false);

        MaddSeamTestSupport reference = new MaddSeamTestSupport();
        reference.register("search_artifacts", 262_144, handler);
        JsonNode full = reference.call("search_artifacts", request());
        List<String> fullIds = ids(full.path("data"));
        assertThat(fullIds).as("the untruncated page is large enough to exceed 8,192 bytes").hasSizeGreaterThanOrEqualTo(100);
        // The read model's own `truncated` flag means "more matches exist than the page holds" (200
        // artifacts, maxResults 150), NOT that its byte budget trimmed the page: the page carries
        // exactly the rows it says it does, and the reference bound (262,144) never engages.
        assertThat(full.path("pageInfo").path("returned").asInt()).isEqualTo(fullIds.size());
        assertThat(full.has("truncation")).as("the reference call was not gateway-bounded").isFalse();

        MaddSeamTestSupport bounded = new MaddSeamTestSupport();
        bounded.register("search_artifacts", 8_192, handler);
        String text = bounded.callText("search_artifacts", request());
        JsonNode served = McpEntrypointFixture.JSON.readTree(text);

        assertThat(text.getBytes(StandardCharsets.UTF_8).length).isLessThanOrEqualTo(8_192);
        assertThat(served.has("result")).isFalse();
        assertThat(served.path("truncated").asBoolean()).isTrue();
        List<String> servedIds = ids(served.path("data"));
        int k = servedIds.size();
        assertThat(k).isBetween(1, fullIds.size() - 1);
        assertThat(servedIds).isEqualTo(fullIds.subList(0, k));
        assertThat(served.path("truncation").path("reason").asText()).isEqualTo("response_too_large");
        assertThat(served.path("truncation").path("droppedResults").asInt()).isEqualTo(fullIds.size() - k);
        assertThat(served.path("generationId").asText()).isEqualTo(GENERATION);
        // FR-002 / FR-007 on the real seam: the paging envelope describes what was served.
        assertThat(served.path("pageInfo").path("returned").asInt()).isEqualTo(k);
        assertThat(served.path("pageInfo").path("hasMore").asBoolean()).isTrue();
        assertThat(served.path("pageInfo").has("cursor")).isFalse();
        assertThat(text).doesNotContain("\"continuation\":");
        assertThat(full.path("pageInfo").path("returned").asInt()).isEqualTo(fullIds.size());
    }
}
