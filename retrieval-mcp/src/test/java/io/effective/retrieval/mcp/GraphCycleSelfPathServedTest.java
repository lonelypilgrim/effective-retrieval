package io.effective.retrieval.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import io.effective.retrieval.mcp.tools.ImpactTool;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class GraphCycleSelfPathServedTest {
    @TempDir Path root;

    @Test
    void anActuallyExtractedArtifactServesOneZeroHopWithEvidenceAndConforms() throws Exception {
        SchemaConformanceFixture fixture = SchemaConformanceFixture.shared();
        String id = SchemaConformanceFixture.sharedArtifactId();
        Map<String, Object> request = Map.of("fromArtifactId", id, "toArtifactId", id,
                "direction", "reverse", "linkTypeFilter", List.of("calls"), "maxPaths", 1,
                "deliveryPolicy", "direct");
        JsonNode page = McpEntrypointFixture.JSON.readTree(ResponseJson.toJson(fixture.invoke("traverse", request)));

        assertThat(page.path("data").size()).isEqualTo(1);
        JsonNode path = page.path("data").get(0);
        assertThat(path.path("artifactIds").toString()).isEqualTo("[\"" + id + "\"]");
        assertThat(path.path("hopCount").asInt(-1)).isZero();
        assertThat(path.path("totalConfidence").asDouble()).isEqualTo(1.0);
        assertThat(path.path("hops").get(0).path("artifactId").asText()).isEqualTo(id);
        assertThat(path.path("hops").get(0).path("sourceLocation").asText()).contains("Greeter");
        assertThat(page.has("whyNot")).isFalse();
        assertThat(page.path("truncated").asBoolean()).isFalse();
        assertThat(OutputRequiredConformanceTest.missingOnTheWire(
                new OutputRequiredConformanceTest.PageCase("traverse", "self", request))).isEmpty();
    }

    @Test
    void servedImpactDistinguishesADiamondFromACycleAndPreservesRows() throws Exception {
        JsonNode diamond = impact(List.of(link("java.method:B", "java.method:O"), link("java.method:C", "java.method:O"), link("java.method:A", "java.method:B"), link("java.method:A", "java.method:C")));
        List<String> ids = new ArrayList<>();
        diamond.path("impacted").forEach(row -> ids.add(row.path("id").asText()));
        assertThat(ids).containsExactly("java.method:B", "java.method:C", "java.method:A");
        assertThat(codes(diamond)).isEmpty();

        JsonNode cycle = impact(List.of(link("java.method:B", "java.method:O"), link("java.method:C", "java.method:O"), link("java.method:B", "java.method:C"), link("java.method:C", "java.method:B")));
        assertThat(codes(cycle)).containsExactly("impact.cycle_detected");
        assertThat(cycle.path("impacted").size()).isEqualTo(2);
    }

    @Test
    void anOriginSelfLoopDoesNotBecomeAnHonestZero() throws Exception {
        JsonNode page = impact(List.of(link("java.method:O", "java.method:O")));
        assertThat(page.path("impacted").size()).isZero();
        assertThat(codes(page)).containsExactly("impact.cycle_detected");
    }

    private JsonNode impact(List<Link> links) throws Exception {
        List<Artifact> artifacts = List.of("java.method:O", "java.method:A", "java.method:B", "java.method:C").stream().map(id -> new Artifact(id,
                "java.method", "p", id, id, "fixture", "fixture", "src/Graph.java:L1", Map.of(), "test", "g",
                List.of(evidence()))).toList();
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        GraphSnapshotStore graph = new GraphSnapshotStore();
        IndexingManifestStore manifests = new IndexingManifestStore();
        lucene.index(artifacts, "g");
        graph.save(IndexingCoordinator.graphSnapshotPath(root), graph.build("g", "g", artifacts, links));
        manifests.save(IndexingCoordinator.manifestPath(root), new IndexingManifest("g", artifacts.size(),
                Map.of(), List.of(), List.of(), "2026-11-09T00:00:00Z"));
        RetrievalService service = new RetrievalService(null, lucene, new GraphTraversalService(), graph, manifests, root);
        ImpactTool tool = new ImpactTool(new McpRetrievalFacade(service));
        MaddSeamTestSupport served = new MaddSeamTestSupport();
        served.register("impact", 65_536, input -> ImpactTool.toPayload(tool.handle(input), null));
        return served.call("impact", Map.of("artifactId", "java.method:O", "maxDepth", 4, "deliveryPolicy", "direct"));
    }

    private static List<String> codes(JsonNode page) {
        List<String> codes = new ArrayList<>();
        page.path("diagnostics").forEach(d -> codes.add(d.path("code").asText()));
        return codes;
    }

    private static Link link(String from, String to) {
        return new Link(from + "-" + to, from, to, "reads", Confidence.EXACT, "fixture", Map.of(),
                "test", "g", List.of(evidence()));
    }

    private static Evidence evidence() {
        return new Evidence("test", "src/Graph.java", 1, 1, "fixture", "fixture", Confidence.EXACT);
    }
}
