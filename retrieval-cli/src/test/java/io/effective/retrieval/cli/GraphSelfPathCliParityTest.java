package io.effective.retrieval.cli;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import io.effective.retrieval.mcp.McpRetrievalFacade;
import io.effective.retrieval.mcp.render.TraverseRenderer;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class GraphSelfPathCliParityTest {
    @Test
    void cliAndMcpReturnIdenticalZeroHopEvidenceAtZeroWorkBudget(@TempDir Path root) throws Exception {
        String id = "java.method:p.A#a()";
        String location = "src/A.java:L3-L6";
        Artifact artifact = new Artifact(id, "java.method", "p", "a", "p.A#a()", "fixture", "fixture",
                location, Map.of(), "test", "g", List.of(new Evidence("test", "src/A.java", 3, 6,
                        "a", "fixture", Confidence.EXACT)));
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        GraphSnapshotStore graph = new GraphSnapshotStore();
        IndexingManifestStore manifests = new IndexingManifestStore();
        lucene.index(List.of(artifact), "g");
        graph.save(IndexingCoordinator.graphSnapshotPath(root), graph.build("g", "g", List.of(artifact), List.of()));
        manifests.save(IndexingCoordinator.manifestPath(root), new IndexingManifest("g", 1,
                Map.of(), List.of(), List.of(), "2026-11-09T00:00:00Z"));
        RetrievalService service = new RetrievalService(null, lucene, new GraphTraversalService(), graph,
                manifests, root).withTraceNodeBudget(0);
        RetrievalCliFacade cli = new RetrievalCliFacade(service);

        CliTestFixture.Invocation result = CliTestFixture.run(cli, "traverse", id, id, "--max-paths", "1",
                "--direction", "both", "--format", "json");
        String mcp = ResponseJson.toJson(TraverseRenderer.toPayload(new McpRetrievalFacade(service).traverse(
                new RetrievalService.TraverseQuery(id, id, 8, 1, Set.of(), RetrievalService.TraverseDirection.BOTH)),
                cli.edgeTypeRegistry()));

        assertThat(result.exitCode()).isZero();
        assertThat(result.stdout().stripTrailing()).isEqualTo(mcp);
        var page = new ObjectMapper().readTree(mcp);
        assertThat(page.path("data").size()).isEqualTo(1);
        assertThat(page.path("data").get(0).path("hopCount").asInt(-1)).isZero();
        assertThat(page.path("data").get(0).path("hops").get(0).path("sourceLocation").asText()).isEqualTo(location);
        assertThat(page.has("whyNot")).isFalse();
        assertThat(page.path("truncated").asBoolean()).isFalse();
    }
}
