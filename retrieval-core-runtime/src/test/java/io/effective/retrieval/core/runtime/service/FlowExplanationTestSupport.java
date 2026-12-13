package io.effective.retrieval.core.runtime.service;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

final class FlowExplanationTestSupport {
    private FlowExplanationTestSupport() {
    }

    static RetrievalService indexedService(Path projectRoot, String generationId, List<Artifact> artifacts,
                                           List<Link> links) {
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        GraphSnapshotStore graphStore = new GraphSnapshotStore();
        IndexingManifestStore manifestStore = new IndexingManifestStore();
        lucene.index(artifacts, generationId);
        graphStore.save(IndexingCoordinator.graphSnapshotPath(projectRoot),
                graphStore.build(generationId, generationId, artifacts, links));
        saveManifest(projectRoot, manifestStore, generationId, artifacts.size());
        return service(projectRoot, lucene, graphStore, manifestStore);
    }

    static RetrievalService service(Path projectRoot, LuceneArtifactSearch lucene, GraphSnapshotStore graphStore,
                                    IndexingManifestStore manifestStore) {
        return new RetrievalService(null, lucene, new GraphTraversalService(), graphStore, manifestStore,
                projectRoot);
    }

    static void saveSnapshotOnly(Path projectRoot, GraphSnapshotStore graphStore, GraphSnapshot snapshot) {
        graphStore.save(IndexingCoordinator.graphSnapshotPath(projectRoot), snapshot);
    }

    static void saveManifest(Path projectRoot, IndexingManifestStore manifestStore, String generationId,
                             int artifactCount) {
        manifestStore.save(IndexingCoordinator.manifestPath(projectRoot), new IndexingManifest(generationId,
                artifactCount, Map.of(), List.of(), List.of(), "2026-05-17T08:00:00Z"));
    }

    static Artifact artifact(String id, String kind, String name, String qualifiedName, String role) {
        return artifact(id, kind, name, qualifiedName, role, "src/" + name + ".txt:L1-L3");
    }

    static Artifact artifact(String id, String kind, String name, String qualifiedName, String role,
                             String sourceLocation) {
        Evidence evidence = new Evidence("flow-test", sourceLocation.substring(0, sourceLocation.indexOf(":L")),
                1, 3, name, "fixture", Confidence.EXACT);
        Map<String, Object> fields = role == null ? Map.of() : Map.of("architecturalRole", role);
        return new Artifact(id, kind, "orders", name, qualifiedName, "summary " + name,
                "search " + name + " " + qualifiedName, sourceLocation, fields, "flow-test",
                "fixture-generation", List.of(evidence));
    }

    static Link link(String sourceId, String targetId, String type) {
        return link(sourceId, targetId, type, Confidence.EXACT);
    }

    static Link link(String sourceId, String targetId, String type, Confidence confidence) {
        Evidence evidence = new Evidence("flow-test", "src/link.txt", 1, 1, type, "fixture", confidence);
        return new Link(sourceId + "|" + type + "|" + targetId, sourceId, targetId, type, confidence,
                "fixture " + type, Map.of(), "flow-test", "fixture-generation", List.of(evidence));
    }
}
