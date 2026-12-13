package io.effective.retrieval.core.runtime.integration;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GenerationFreshnessState;
import io.effective.retrieval.core.api.model.ImpactHop;
import io.effective.retrieval.core.api.model.ImpactResult;
import io.effective.retrieval.core.api.model.Link;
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
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

class SampleMonolithImpactTest {
    @TempDir
    Path projectRoot;

    @Test
    void givenSampleMonolithImpactOrdersTableReturnsExactExpectedDependents() {
        List<Artifact> artifacts = fixtureArtifacts();
        List<Link> links = List.of(
                link("spring.bean:orderController", "java.class:com.example.orders.OrderController", "configured_as"),
                link("spring.bean:orderService", "java.class:com.example.orders.OrderServiceImpl", "configured_as"),
                link("java.class:com.example.orders.OrderController",
                        "java.class:com.example.orders.OrderServiceImpl", "calls"),
                link("java.class:com.example.orders.OrderServiceImpl", "db.table:orders", "reads"));
        RetrievalService service = indexedService(artifacts, links);

        ImpactResult result = service.impact("db.table:orders");

        assertThat(result.freshnessState()).isEqualTo(GenerationFreshnessState.CURRENT);
        assertThat(result.diagnostics()).isEmpty();
        assertThat(result.impacted()).extracting(ImpactHop::artifactId).containsExactly(
                "java.class:com.example.orders.OrderServiceImpl",
                "java.class:com.example.orders.OrderController",
                "spring.bean:orderService",
                "spring.bean:orderController");
        assertThat(result.impacted()).extracting(ImpactHop::hopDistance).containsExactly(1, 2, 2, 3);
        assertThat(result.impacted()).extracting(ImpactHop::linkType)
                .containsExactly("reads", "calls", "configured_as", "configured_as");
        assertThat(result.impacted()).extracting(ImpactHop::sourceLocation).containsExactly(
                "src/main/java/com/example/orders/OrderServiceImpl.java:L3-L13",
                "src/main/java/com/example/orders/OrderController.java:L3-L13",
                "src/main/resources/spring/orders.xml:L3-L3",
                "src/main/resources/spring/orders.xml:L2-L2");
    }

    private RetrievalService indexedService(List<Artifact> artifacts, List<Link> links) {
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        GraphSnapshotStore graphStore = new GraphSnapshotStore();
        IndexingManifestStore manifestStore = new IndexingManifestStore();
        lucene.index(artifacts, "generation-1");
        graphStore.save(IndexingCoordinator.graphSnapshotPath(projectRoot),
                graphStore.build("generation-1", "generation-1", artifacts, links));
        manifestStore.save(IndexingCoordinator.manifestPath(projectRoot), new IndexingManifest("generation-1",
                artifacts.size(), Map.of(), List.of(), List.of(), "2026-05-17T08:00:00Z"));
        return new RetrievalService(null, lucene, new GraphTraversalService(), graphStore, manifestStore,
                projectRoot);
    }

    private List<Artifact> fixtureArtifacts() {
        return List.of(
                artifact("java.class:com.example.orders.OrderController", "java.class", "OrderController",
                        "com.example.orders.OrderController",
                        "src/main/java/com/example/orders/OrderController.java:L3-L13"),
                artifact("java.class:com.example.orders.OrderServiceImpl", "java.class", "OrderServiceImpl",
                        "com.example.orders.OrderServiceImpl",
                        "src/main/java/com/example/orders/OrderServiceImpl.java:L3-L13"),
                artifact("spring.bean:orderController", "spring.bean", "orderController",
                        "com.example.orders.OrderController", "src/main/resources/spring/orders.xml:L2-L2"),
                artifact("spring.bean:orderService", "spring.bean", "orderService",
                        "com.example.orders.OrderServiceImpl", "src/main/resources/spring/orders.xml:L3-L3"),
                artifact("db.table:orders", "db.table", "ORDERS", "ORDERS", "db/schema.sql:L1-L4"));
    }

    private Artifact artifact(String id, String kind, String name, String qualifiedName, String sourceLocation) {
        Evidence evidence = new Evidence("sample-impact-test", sourceLocation.substring(0, sourceLocation.indexOf(":L")),
                1, 1, name, "fixture", Confidence.EXACT);
        return new Artifact(id, kind, "orders", name, qualifiedName, "summary " + name,
                "search " + name + " " + qualifiedName, sourceLocation, Map.of(), "sample-impact-test",
                "fixture-generation", List.of(evidence));
    }

    private Link link(String sourceId, String targetId, String type) {
        Evidence evidence = new Evidence("sample-impact-test", "src/link.xml", 1, 1, type, "fixture",
                Confidence.EXACT);
        return new Link(sourceId + "|" + type + "|" + targetId, sourceId, targetId, type, Confidence.EXACT,
                "fixture", Map.of(), "sample-impact-test", "fixture-generation", List.of(evidence));
    }
}
