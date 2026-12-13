package contract;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.cli.RetrievalCliFacade;
import io.effective.retrieval.core.api.model.AgentNavigationResponse;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.RefinementHint;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.api.model.SearchDiagnosticCodes;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import io.effective.retrieval.mcp.McpRetrievalFacade;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

class SearchPaginationParityTest {
    private static final ObjectMapper JSON = new ObjectMapper();

    @TempDir
    Path projectRoot;

    @Test
    void mcpAndCliExposeEquivalentCursorContinuationAndRefinementHintShapes() {
        RetrievalService service = service();
        RetrievalCliFacade cli = new RetrievalCliFacade(service);
        McpRetrievalFacade mcp = new McpRetrievalFacade(service);
        RetrievalControls controls = new RetrievalControls(0.0, 4, 32768, 8, 8, 200,
                true, Set.of(), Set.of());

        AgentNavigationResponse<RankedResult> cliFirst = cli.searchForAgent("OrderService",
                null, "orders", controls);
        AgentNavigationResponse<RankedResult> mcpFirst = mcp.searchArtifactsForAgent("OrderService",
                null, "orders", controls);
        AgentNavigationResponse<RankedResult> cliSecond = cli.searchForAgent("OrderService",
                null, "orders", controls, cliFirst.continuation().cursor());
        AgentNavigationResponse<RankedResult> mcpSecond = mcp.searchArtifactsForAgent("OrderService",
                null, "orders", controls, mcpFirst.continuation().cursor());

        assertThat(cliFirst.continuation().offset()).isEqualTo(mcpFirst.continuation().offset());
        assertThat(cliSecond.data()).extracting(RankedResult::artifactId)
                .containsExactlyElementsOf(mcpSecond.data().stream().map(RankedResult::artifactId).toList());
        assertThat(json(cliFirst.refinementHints())).isEqualTo(json(mcpFirst.refinementHints()));
        assertThat(cliFirst.refinementHints()).extracting(RefinementHint::reason).containsExactly(
                SearchDiagnosticCodes.QUERY_EXPANDED,
                SearchDiagnosticCodes.TOO_MANY_RESULTS,
                SearchDiagnosticCodes.KIND_FILTER_SUGGESTED,
                SearchDiagnosticCodes.MIN_SCORE_SUGGESTED,
                SearchDiagnosticCodes.NO_EXACT_MATCH); // Feature 507: no artifact is named by the query
        assertThat(json(cliFirst.continuation())).isEqualTo(json(mcpFirst.continuation()));
    }

    private RetrievalService service() {
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        lucene.index(List.of(
                artifact("java.class:com.example.OrderService001", "java.class", "OrderService001", 1),
                artifact("java.class:com.example.OrderService002", "java.class", "OrderService002", 2),
                artifact("spring.bean:orderService003", "spring.bean", "orderService003", 3),
                artifact("java.class:com.example.OrderService004", "java.class", "OrderService004", 4),
                artifact("spring.bean:orderService005", "spring.bean", "orderService005", 5)),
                "generation-020");
        return new RetrievalService(null, lucene, new GraphTraversalService(), new GraphSnapshotStore(),
                new IndexingManifestStore(), projectRoot);
    }

    private Artifact artifact(String id, String kind, String name, int line) {
        Evidence evidence = new Evidence("search-pagination-parity", "src/" + name, line, line,
                name, "fixture", Confidence.EXACT);
        return new Artifact(id, kind, "orders", name, "com.example." + name,
                "summary " + name, "OrderService " + name, evidence.sourcePath() + ":L" + line,
                Map.of(), "search-pagination-parity", "generation-020", List.of(evidence));
    }

    private JsonNode json(Object value) {
        return JSON.valueToTree(value);
    }
}
