package io.effective.retrieval.core.runtime.integration;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Feature 229 — shared fixture for impact kind-histogram + kind-aware ranking service tests.
 *
 * <p>Builds an indexed {@link RetrievalService} over a controllable star graph: each "caller" is an
 * artifact of a chosen kind that depends on the origin (or on another caller) so its reverse-impact
 * hop distance is exactly known. The declared-kind vocabulary (Feature 204) is injected so the tier
 * classifier can distinguish known non-code (tier 2) from unknown (tier 1).
 */
final class ImpactKindFixture {

    static final String ORIGIN_ID = "java.class:fixture.Origin";

    private final List<Artifact> artifacts = new ArrayList<>();
    private final List<Link> links = new ArrayList<>();

    private ImpactKindFixture() {
        artifacts.add(artifact(ORIGIN_ID, "java.class", "Origin"));
    }

    static ImpactKindFixture origin() {
        return new ImpactKindFixture();
    }

    /** A direct (hop-1) caller of the origin with the given id + kind. */
    ImpactKindFixture caller(String id, String kind) {
        return dependsOn(id, kind, ORIGIN_ID);
    }

    /** An artifact of the given kind that depends on {@code targetId} (one hop farther than target). */
    ImpactKindFixture dependsOn(String id, String kind, String targetId) {
        artifacts.add(artifact(id, kind, simpleName(id)));
        links.add(link(id, targetId, "calls"));
        return this;
    }

    RetrievalService index(Path projectRoot) {
        return index(projectRoot, declaredKinds());
    }

    RetrievalService index(Path projectRoot, Set<String> declaredKinds) {
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        GraphSnapshotStore graphStore = new GraphSnapshotStore();
        IndexingManifestStore manifestStore = new IndexingManifestStore();
        lucene.index(artifacts, "generation-1");
        graphStore.save(IndexingCoordinator.graphSnapshotPath(projectRoot),
                graphStore.build("generation-1", "generation-1", artifacts, links));
        manifestStore.save(IndexingCoordinator.manifestPath(projectRoot), new IndexingManifest("generation-1",
                artifacts.size(), Map.of(), List.of(), List.of(), "2026-05-17T08:00:00Z"));
        RetrievalService service = new RetrievalService(null, lucene, new GraphTraversalService(), graphStore,
                manifestStore, projectRoot);
        return declaredKinds == null ? service : service.withDeclaredArtifactKinds(declaredKinds);
    }

    /** Every artifact kind present in the fixture — the realistic declared vocabulary. */
    Set<String> declaredKinds() {
        return artifacts.stream().map(Artifact::kind).collect(java.util.stream.Collectors.toUnmodifiableSet());
    }

    private static String simpleName(String id) {
        int idx = id.lastIndexOf('.');
        return idx < 0 ? id : id.substring(idx + 1);
    }

    private static Artifact artifact(String id, String kind, String name) {
        Evidence evidence = new Evidence("kind-fixture", "src/fixture/" + name + ".java", 1, 1, name, "fixture",
                Confidence.EXACT);
        return new Artifact(id, kind, "fixture", name, "fixture." + name, "summary " + name,
                "search " + name, "src/fixture/" + name + ".java:L1-L9", Map.of(), "kind-fixture",
                "fixture-generation", List.of(evidence));
    }

    private static Link link(String sourceId, String targetId, String type) {
        Evidence evidence = new Evidence("kind-fixture", "src/link.java", 1, 1, type, "fixture", Confidence.EXACT);
        return new Link(sourceId + "|" + type + "|" + targetId, sourceId, targetId, type, Confidence.EXACT,
                "fixture", Map.of(), "kind-fixture", "fixture-generation", List.of(evidence));
    }
}
