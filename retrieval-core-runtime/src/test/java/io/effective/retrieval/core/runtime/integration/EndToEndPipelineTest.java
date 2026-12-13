package io.effective.retrieval.core.runtime.integration;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.RetrievalStatus;
import io.effective.retrieval.core.api.plugin.ArtifactExtractor;
import io.effective.retrieval.core.api.plugin.LinkExtractor;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

class EndToEndPipelineTest {
    @TempDir
    Path projectRoot;

    @Test
    void indexSearchTraceAndStatusWorkAcrossLuceneGraphAndManifest() {
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        GraphSnapshotStore graphStore = new GraphSnapshotStore();
        IndexingManifestStore manifestStore = new IndexingManifestStore();
        List<Artifact> artifacts = fixtureArtifacts();
        List<Link> links = List.of(
                link("spring.bean:orderController", "java.class:com.example.orders.OrderController", "configured_as"),
                link("spring.bean:orderService", "java.class:com.example.orders.OrderServiceImpl", "configured_as"),
                link("java.class:com.example.orders.OrderController", "java.class:com.example.orders.OrderServiceImpl", "calls"),
                link("java.class:com.example.orders.OrderServiceImpl", "db.table:orders", "reads"));
        IndexingCoordinator coordinator = new IndexingCoordinator(lucene, graphStore, manifestStore,
                List.of(plugin(artifacts, links)));
        RetrievalService service = new RetrievalService(coordinator, lucene, new GraphTraversalService(), graphStore,
                manifestStore, projectRoot);

        RetrievalStatus before = service.status();
        IndexingManifest manifest = coordinator.index(projectRoot);
        List<RankedResult> search = service.searchArtifacts("OrderController", null, null,
                new io.effective.retrieval.core.api.model.RetrievalControls(0.0, 10, 32768, 8, 8,
                        50, true, Set.of(), Set.of()));
        RetrievalService.TracePathResult trace = service.tracePath("spring.bean:orderService", "db.table:orders");
        RetrievalStatus after = service.status();

        assertThat(before.freshness()).isEqualTo("NOT_INDEXED");
        assertThat(manifest.artifactCount()).isEqualTo(6);
        assertThat(manifest.kindCounts()).containsExactlyInAnyOrderEntriesOf(Map.of(
                "java.class", 3, "spring.bean", 2, "db.table", 1));
        assertThat(search).extracting(RankedResult::artifactId)
                .startsWith("java.class:com.example.orders.OrderController");
        assertThat(search.getFirst().rank()).isEqualTo(1);
        assertThat(search.getFirst().sourceLocation())
                .isEqualTo("src/main/java/com/example/orders/OrderController.java:L3-L13");
        assertThat(trace.paths()).containsExactly(List.of(
                "spring.bean:orderService",
                "java.class:com.example.orders.OrderServiceImpl",
                "db.table:orders"));
        assertThat(trace.hops()).extracting(RetrievalService.TraceHop::sourceLocation).containsExactly(
                "src/main/resources/spring/orders.xml:L3-L3",
                "src/main/java/com/example/orders/OrderServiceImpl.java:L3-L13",
                "db/schema.sql:L1-L4");
        assertThat(trace.hops()).extracting(RetrievalService.TraceHop::linkType)
                .containsExactly("", "configured_as", "reads");
        assertThat(after.artifactGenerationId()).isEqualTo(manifest.generationId());
        assertThat(after.graphGenerationId()).isEqualTo(manifest.generationId());
        assertThat(after.freshness()).isEqualTo("FRESH");
    }

    private RetrievalPlugin plugin(List<Artifact> artifacts, List<Link> links) {
        return new RetrievalPlugin() {
            @Override
            public PluginDescriptor descriptor() {
                return new PluginDescriptor("fixture-plugin", "0.1.0", List.of(), List.of(), List.of(),
                        List.of(), List.of(), List.of(), List.of(), List.of());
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

    private List<Artifact> fixtureArtifacts() {
        return List.of(
                artifact("java.class:com.example.orders.OrderController", "java.class", "OrderController",
                        "com.example.orders.OrderController", "src/main/java/com/example/orders/OrderController.java:L3-L13"),
                artifact("java.class:com.example.orders.OrderServiceImpl", "java.class", "OrderServiceImpl",
                        "com.example.orders.OrderServiceImpl", "src/main/java/com/example/orders/OrderServiceImpl.java:L3-L13"),
                artifact("java.class:com.example.orders.OrderDao", "java.class", "OrderDao",
                        "com.example.orders.OrderDao", "src/main/java/com/example/orders/OrderDao.java:L3-L7"),
                artifact("spring.bean:orderController", "spring.bean", "orderController",
                        "com.example.orders.OrderController", "src/main/resources/spring/orders.xml:L2-L2"),
                artifact("spring.bean:orderService", "spring.bean", "orderService",
                        "com.example.orders.OrderServiceImpl", "src/main/resources/spring/orders.xml:L3-L3"),
                artifact("db.table:orders", "db.table", "ORDERS", "ORDERS", "db/schema.sql:L1-L4"));
    }

    private Artifact artifact(String id, String kind, String name, String qualifiedName, String sourceLocation) {
        Evidence evidence = new Evidence("fixture", sourceLocation.substring(0, sourceLocation.indexOf(":L")),
                1, 1, name, "fixture", Confidence.EXACT);
        return new Artifact(id, kind, "orders", name, qualifiedName, "summary " + name,
                name + " " + qualifiedName + " order retrieval", sourceLocation, Map.of(), "fixture",
                "fixture-generation", List.of(evidence));
    }

    private Link link(String sourceId, String targetId, String type) {
        Evidence evidence = new Evidence("fixture", "src/link.xml", 1, 1, type, "fixture", Confidence.EXACT);
        return new Link(sourceId + ":" + type + ":" + targetId, sourceId, targetId, type, Confidence.EXACT,
                type, Map.of(), "fixture", "fixture-generation", List.of(evidence));
    }
}
