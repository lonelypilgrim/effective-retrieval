package contract;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.cli.RetrievalCliFacade;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.FlowExplanationQuery;
import io.effective.retrieval.core.api.model.ImpactQuery;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.api.plugin.ArtifactExtractor;
import io.effective.retrieval.core.api.plugin.LinkExtractor;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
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

class ResponseConfidenceParityTest {
    private static final ObjectMapper JSON = new ObjectMapper();

    @TempDir
    Path projectRoot;

    @Test
    void mcpAndCliExposeEquivalentResponseConfidenceForCoreRetrievalSurfaces() {
        RetrievalService service = service();
        RetrievalCliFacade cli = new RetrievalCliFacade(service);
        McpRetrievalFacade mcp = new McpRetrievalFacade(service);
        cli.index(projectRoot);

        assertThat(confidenceJson(cli.searchForAgent("Order", null, null, controls()).responseConfidence()))
                .isEqualTo(confidenceJson(mcp.searchArtifactsForAgent("Order", null, null, controls())
                        .responseConfidence()));
        assertThat(confidenceJson(cli.get("java.class:com.example.orders.OrderService").responseConfidence()))
                .isEqualTo(confidenceJson(mcp.getArtifact("java.class:com.example.orders.OrderService")
                        .responseConfidence()));
        assertThat(confidenceJson(cli.impact(new ImpactQuery("db.table:orders", controls(), null))
                .responseConfidence()))
                .isEqualTo(confidenceJson(mcp.impact(new ImpactQuery("db.table:orders", controls(), null))
                        .responseConfidence()));
        assertThat(confidenceJson(cli.explainFlow(new FlowExplanationQuery("spring.bean:orderService",
                controls(), Set.of(), null)).responseConfidence()))
                .isEqualTo(confidenceJson(mcp.explainFlow(new FlowExplanationQuery("spring.bean:orderService",
                        controls(), Set.of(), null)).responseConfidence()));
    }

    private RetrievalService service() {
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        GraphSnapshotStore graphStore = new GraphSnapshotStore();
        IndexingManifestStore manifestStore = new IndexingManifestStore();
        IndexingCoordinator coordinator = new IndexingCoordinator(lucene, graphStore, manifestStore,
                List.of(plugin()));
        return new RetrievalService(coordinator, lucene, new GraphTraversalService(), graphStore,
                manifestStore, projectRoot);
    }

    private RetrievalPlugin plugin() {
        List<Artifact> artifacts = List.of(
                artifact("java.class:com.example.orders.OrderController", "java.class", "OrderController",
                        "com.example.orders.OrderController"),
                artifact("java.class:com.example.orders.OrderService", "java.class", "OrderService",
                        "com.example.orders.OrderService"),
                artifact("spring.bean:orderService", "spring.bean", "orderService",
                        "com.example.orders.OrderService"),
                artifact("db.table:orders", "db.table", "ORDERS", "ORDERS"));
        List<Link> links = List.of(
                link("spring.bean:orderService", "java.class:com.example.orders.OrderService",
                        "configured_as", Confidence.EXACT),
                link("java.class:com.example.orders.OrderService", "db.table:orders", "reads",
                        Confidence.INFERRED));
        return new RetrievalPlugin() {
            @Override
            public PluginDescriptor descriptor() {
                return new PluginDescriptor("confidence-parity-fixture", "0.1.0", List.of(), List.of(),
                        List.of(), List.of(), List.of(), List.of(), List.of(), List.of());
            }

            @Override
            public List<ArtifactExtractor> artifactExtractors() {
                return List.of((root, context) -> artifacts);
            }

            @Override
            public List<LinkExtractor> linkExtractors() {
                return List.of(context -> links);
            }
        };
    }

    private Artifact artifact(String id, String kind, String name, String qualifiedName) {
        Evidence evidence = new Evidence("confidence-parity", "src/" + name, 1, 2, name,
                "fixture", Confidence.EXACT);
        return new Artifact(id, kind, "orders", name, qualifiedName, "summary " + name,
                name + " order controller service table", evidence.sourcePath() + ":L1-L2",
                Map.of(), "confidence-parity", "fixture-generation", List.of(evidence));
    }

    private Link link(String source, String target, String type, Confidence confidence) {
        Evidence evidence = new Evidence("confidence-parity", "src/link", 1, 1, type,
                "fixture", confidence);
        return new Link(source + ":" + type + ":" + target, source, target, type, confidence,
                type, Map.of(), "confidence-parity", "fixture-generation", List.of(evidence));
    }

    private RetrievalControls controls() {
        return new RetrievalControls(0.0, 10, 32768, 8, 8, 50, true, Set.of(), Set.of());
    }

    private JsonNode confidenceJson(Object responseConfidence) {
        return JSON.valueToTree(responseConfidence);
    }
}
