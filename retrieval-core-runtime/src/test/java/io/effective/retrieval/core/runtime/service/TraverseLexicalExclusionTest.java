package io.effective.retrieval.core.runtime.service;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.core.runtime.service.RetrievalService.TraverseDirection;
import io.effective.retrieval.core.runtime.service.RetrievalService.TraversePath;
import io.effective.retrieval.core.runtime.service.RetrievalService.TraverseQuery;
import io.effective.retrieval.core.runtime.service.RetrievalService.TraverseResult;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 287 (AC-009/FR-021/FR-012/FR-011) — tier separation at the traverse path-enumeration
 * chokepoint. Over a fixture graph carrying a {@code lexical.resolves_config_key} edge alongside a
 * normal {@code calls} edge: {@code includeLexical=false} MUST enumerate paths byte-identical to the
 * SAME graph with the lexical edge removed. {@code includeLexical=true} MUST enumerate a path crossing
 * the lexical edge.
 */
class TraverseLexicalExclusionTest {

    @TempDir
    Path projectRoot;

    private static Artifact artifact(String id, String kind) {
        return new Artifact(id, kind, "m", id, id, "s", "s", "src/x.java", Map.of(), "p", "generation-1",
                List.of(new Evidence("p", "src/x.java", 1, 1, "", "f", Confidence.EXACT)));
    }

    private static Link link(String source, String target, String type, Confidence confidence) {
        Evidence evidence = new Evidence("test", "src/Graph.java", 1, 1, source + " -> " + target,
                "fixture", confidence);
        return new Link(source + "|" + type + "|" + target, source, target, type, confidence, "fixture",
                Map.of(), "test", "generation-1", List.of(evidence));
    }

    private RetrievalService index(Path root, List<Artifact> artifacts, List<Link> links) {
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        GraphSnapshotStore graphStore = new GraphSnapshotStore();
        IndexingManifestStore manifestStore = new IndexingManifestStore();
        lucene.index(artifacts, "generation-1");
        graphStore.save(IndexingCoordinator.graphSnapshotPath(root),
                graphStore.build("generation-1", "generation-1", artifacts, links));
        manifestStore.save(IndexingCoordinator.manifestPath(root),
                new IndexingManifest("generation-1", artifacts.size(), Map.of(), List.of(), List.of(),
                        "2026-07-03T08:00:00Z"));
        return new RetrievalService(null, lucene, new GraphTraversalService(), graphStore, manifestStore,
                root);
    }

    @Test
    void includeLexicalFalseIsByteIdenticalToGraphWithoutLexicalEdge() throws java.io.IOException {
        List<Artifact> artifacts = List.of(
                artifact("java.class:Start", "java.class"),
                artifact("java.class:Callee", "java.class"),
                artifact("config.property:db.vfs.driver", "config.property"));
        List<Link> withLexical = List.of(
                link("java.class:Start", "java.class:Callee", "calls", Confidence.EXACT),
                link("java.class:Start", "config.property:db.vfs.driver",
                        "lexical.resolves_config_key", Confidence.HEURISTIC));
        List<Link> withoutLexical = List.of(
                link("java.class:Start", "java.class:Callee", "calls", Confidence.EXACT));

        // Two DISTINCT project roots — each index() call saves a graph snapshot to
        // IndexingCoordinator.graphSnapshotPath(root); sharing one root would let the second index()
        // silently overwrite the first's on-disk snapshot (both services load lazily from disk on every
        // traverse() call), making the byte-identity comparison vacuous.
        RetrievalService withLexicalService = index(java.nio.file.Files.createDirectories(
                projectRoot.resolve("with-lexical")), artifacts, withLexical);
        RetrievalService baselineService = index(java.nio.file.Files.createDirectories(
                projectRoot.resolve("baseline")), artifacts, withoutLexical);

        TraverseResult withFlagOff = withLexicalService.traverse(new TraverseQuery(
                "java.class:Start", null, 8, 10, Set.of(), TraverseDirection.FORWARD, false));
        TraverseResult baseline = baselineService.traverse(new TraverseQuery(
                "java.class:Start", null, 8, 10, Set.of(), TraverseDirection.FORWARD, false));

        assertThat(withFlagOff.paths()).extracting(TraversePath::artifactIds)
                .containsExactlyElementsOf(baseline.paths().stream().map(TraversePath::artifactIds).toList());
        assertThat(withFlagOff.paths()).extracting(TraversePath::artifactIds)
                .allMatch(ids -> !ids.contains("config.property:db.vfs.driver"));
    }

    @Test
    void includeLexicalTrueEnumeratesTheLexicalCrossingPath() {
        List<Artifact> artifacts = List.of(
                artifact("java.class:Start", "java.class"),
                artifact("java.class:Callee", "java.class"),
                artifact("config.property:db.vfs.driver", "config.property"));
        List<Link> links = List.of(
                link("java.class:Start", "java.class:Callee", "calls", Confidence.EXACT),
                link("java.class:Start", "config.property:db.vfs.driver",
                        "lexical.resolves_config_key", Confidence.HEURISTIC));
        RetrievalService service = index(projectRoot, artifacts, links);

        TraverseResult result = service.traverse(new TraverseQuery(
                "java.class:Start", null, 8, 10, Set.of(), TraverseDirection.FORWARD, true));

        assertThat(result.paths()).extracting(p -> p.artifactIds().get(p.artifactIds().size() - 1))
                .contains("config.property:db.vfs.driver");
    }
}
