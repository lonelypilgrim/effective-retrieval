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
 * Feature 254 (T020a) — the END-TO-END "missing half" of T004a: the WIRED {@code whyNot} field
 * (Phase-3 T012/T013) on a bare id with exactly one prefix candidate. The engine's verbatim walk +
 * the classifier-resolution agree on the envelope the agent actually receives (FR-001, FR-003 r3/4,
 * single-source resolution).
 */
class TraverseWhyNotEndToEndParityTest {

    @TempDir
    Path projectRoot;

    private static Artifact artifact(String id, String kind) {
        return new Artifact(id, kind, "m", id, id, "s", "s", "src/x.java", Map.of(), "p", "generation-1",
                List.of(new Evidence("p", "src/x.java", 1, 1, "", "f", Confidence.EXACT)));
    }

    private static Link link(String from, String to, String type) {
        return new Link(from + "|" + type + "|" + to, from, to, type, Confidence.EXACT, "r", Map.of(),
                "p", "generation-1", List.of(new Evidence("p", "src/x.java", 1, 1, "", "f", Confidence.EXACT)));
    }

    private RetrievalService index(List<Artifact> artifacts, List<Link> links) {
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        GraphSnapshotStore graphStore = new GraphSnapshotStore();
        IndexingManifestStore manifestStore = new IndexingManifestStore();
        lucene.index(artifacts, "generation-1");
        graphStore.save(IndexingCoordinator.graphSnapshotPath(projectRoot),
                graphStore.build("generation-1", "generation-1", artifacts, links));
        manifestStore.save(IndexingCoordinator.manifestPath(projectRoot),
                new IndexingManifest("generation-1", artifacts.size(), Map.of(), List.of(), List.of(),
                        "2026-06-19T08:00:00Z"));
        return new RetrievalService(null, lucene, new GraphTraversalService(), graphStore, manifestStore,
                projectRoot);
    }

    @Test
    void oneCandidateBareId_resolvedNodeEmpty_endToEndWhyNotMatchesResolvedCandidate() {
        // Single method candidate, no outgoing edges → empty forward traverse → rule 4 over the resolved
        // candidate; NOT overloaded_method_id, NOT a null whyNot.
        String resolved = "java.method:a.b.C#create(Map)";
        RetrievalService service = index(List.of(artifact(resolved, "java.method")), List.of());

        TraverseResult bareResult = service.traverse(
                new TraverseQuery("java.method:a.b.C#create", null, 8, 3, Set.of(), TraverseDirection.FORWARD));
        assertThat(bareResult.paths()).isEmpty();
        assertThat(bareResult.whyNot()).isNotNull();
        assertThat(bareResult.whyNot().code())
                .isNotEqualTo("overloaded_method_id")
                .isEqualTo("no_path_within_bounds");

        // Cross-check: feeding the RESOLVED candidate id directly yields an IDENTICAL whyNot (engine
        // resolution == classifier resolution on the user-visible envelope).
        TraverseResult resolvedResult = service.traverse(
                new TraverseQuery(resolved, null, 8, 3, Set.of(), TraverseDirection.FORWARD));
        assertThat(resolvedResult.whyNot()).isEqualTo(bareResult.whyNot());
    }

    @Test
    void oneCandidateBareId_resolvedClassReverse_isClassNodeNoIncoming() {
        // The single candidate is a java.class node + reverse → rule 3 over the resolved node.
        // A class id "C" with two methods so the bare "C" has exactly one prefix candidate (the class).
        String klass = "java.class:a.b.C";
        RetrievalService service = index(List.of(
                artifact(klass, "java.class"),
                artifact("java.method:a.b.C#m()", "java.method")), List.of());

        TraverseResult result = service.traverse(
                new TraverseQuery(klass, null, 8, 3, Set.of(), TraverseDirection.REVERSE));

        assertThat(result.paths()).isEmpty();
        assertThat(result.whyNot()).isNotNull();
        assertThat(result.whyNot().code()).isEqualTo("class_node_no_incoming");
    }
}
