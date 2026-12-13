package io.effective.retrieval.core.runtime.service;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.runtime.explain.CandidateEnumerator;
import io.effective.retrieval.core.runtime.explain.TraverseWhyNot;
import io.effective.retrieval.core.runtime.explain.TraverseWhyNotClassifier;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.core.runtime.service.RetrievalService.TraverseDirection;
import io.effective.retrieval.core.runtime.service.RetrievalService.TraverseQuery;
import io.effective.retrieval.core.runtime.service.RetrievalService.TraverseResult;
import io.effective.retrieval.core.runtime.service.RetrievalService.TraverseWithSnapshot;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 254 (T004a) — resolution-parity guard: the LIVE traverse engine
 * ({@link RetrievalService#traverseWithSnapshot}) and {@link TraverseWhyNotClassifier} reason over the
 * SAME resolved node for a bare id with exactly one {@link CandidateEnumerator} candidate. Engine walk
 * and classification cannot disagree (data-model.md "Single-source resolution").
 */
class WhyNotResolutionParityTest {

    @TempDir
    Path projectRoot;

    private static Artifact artifact(String id, String kind) {
        return new Artifact(id, kind, "m", id, id, "s", "s", "src/x.java", Map.of(), "p", "generation-1",
                List.of(new Evidence("p", "src/x.java", 1, 1, "", "f", Confidence.EXACT)));
    }

    private static Link link(String from, String to, String type) {
        return new Link(from + "|" + type + "|" + to, from, to, type, Confidence.EXACT, "r", Map.of(), "p",
                "generation-1", List.of(new Evidence("p", "src/x.java", 1, 1, "", "f", Confidence.EXACT)));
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
    void emptyPathVariant_bareIdWithOneCandidate_engineEmptyAndClassifierClassifiesOverResolvedNode() {
        // One method node, no outgoing edges → forward traverse from the resolved candidate is empty.
        String resolved = "java.method:a.b.C#create(Map)";
        RetrievalService service = index(List.of(artifact(resolved, "java.method")), List.of());

        // Exactly one candidate for the bare id.
        TraverseWithSnapshot bare = service.traverseWithSnapshot(
                new TraverseQuery("java.method:a.b.C#create", null, 8, 3, Set.of(), TraverseDirection.FORWARD));
        GraphSnapshot snapshot = bare.snapshot();
        assertThat(snapshot).isNotNull();
        assertThat(CandidateEnumerator.candidates(snapshot, "java.method:a.b.C#create"))
                .containsExactly(resolved);

        // Engine walk from the SINGLE candidate id is empty.
        TraverseWithSnapshot fromCandidate = service.traverseWithSnapshot(
                new TraverseQuery(resolved, null, 8, 3, Set.of(), TraverseDirection.FORWARD));
        assertThat(fromCandidate.result().paths()).isEmpty();

        // Classifier over the BARE-id empty result classifies as rule 4 over the resolved node — NOT
        // overloaded_method_id, NOT silent-none.
        Optional<TraverseWhyNot> whyNot = TraverseWhyNotClassifier.classify(
                new TraverseQuery("java.method:a.b.C#create", null, 8, 3, Set.of(), TraverseDirection.FORWARD),
                bare.result(), snapshot);
        assertThat(whyNot).isPresent();
        assertThat(whyNot.get().code())
                .isNotEqualTo("overloaded_method_id")
                .isEqualTo("no_path_within_bounds");
    }

    @Test
    void nonEmptyPathVariant_oneCandidateResolvedNodeHasPaths_classifierReturnsEmpty() {
        // Resolved candidate HAS an outgoing edge → forward traverse from it is non-empty.
        String resolved = "java.method:a.b.C#create(Map)";
        String callee = "java.method:a.b.D#save(Map)";
        RetrievalService service = index(
                List.of(artifact(resolved, "java.method"), artifact(callee, "java.method")),
                List.of(link(resolved, callee, "calls")));

        TraverseWithSnapshot fromCandidate = service.traverseWithSnapshot(
                new TraverseQuery(resolved, null, 8, 3, Set.of(), TraverseDirection.FORWARD));
        assertThat(fromCandidate.result().paths()).isNotEmpty();

        // The classifier over a (constructed) non-empty result returns empty regardless of the resolved
        // node — proving non-empty ⇒ no whyNot over the same resolved node.
        TraverseResult nonEmpty = fromCandidate.result();
        Optional<TraverseWhyNot> whyNot = TraverseWhyNotClassifier.classify(
                new TraverseQuery(resolved, null, 8, 3, Set.of(), TraverseDirection.FORWARD),
                nonEmpty, fromCandidate.snapshot());
        assertThat(whyNot).isEmpty();
    }
}
