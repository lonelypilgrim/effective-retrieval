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
 * Feature 254 (T010) — classification happens ONCE inside {@link RetrievalService#traverseWithSnapshot}
 * over the pinned snapshot on an empty success return (FR-001/R2); the freshness/invalid short-circuits
 * leave {@code whyNot == null} with their existing diagnostics unchanged (no double-signalling).
 */
class TraverseWhyNotServiceTest {

    @TempDir
    Path projectRoot;

    private static Artifact artifact(String id, String kind) {
        return new Artifact(id, kind, "m", id, id, "s", "s", "src/x.java", Map.of(), "p", "generation-1",
                List.of(new Evidence("p", "src/x.java", 1, 1, "", "f", Confidence.EXACT)));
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
    void emptyTraverseOverPinnedSnapshotPopulatesWhyNotExactlyOnce() {
        RetrievalService service = index(List.of(artifact("java.class:a.b.C", "java.class")), List.of());

        RetrievalService.TraverseWithSnapshot withSnapshot = service.traverseWithSnapshot(
                new TraverseQuery("java.class:a.b.C", null, 8, 3, Set.of(), TraverseDirection.REVERSE));

        assertThat(withSnapshot.snapshot()).isNotNull();
        TraverseResult result = withSnapshot.result();
        assertThat(result.paths()).isEmpty();
        assertThat(result.whyNot()).isNotNull();
        assertThat(result.whyNot().code()).isEqualTo("class_node_no_incoming");
        // The public traverse() returns the same populated result (single computation).
        assertThat(service.traverse(
                new TraverseQuery("java.class:a.b.C", null, 8, 3, Set.of(), TraverseDirection.REVERSE))
                .whyNot().code()).isEqualTo("class_node_no_incoming");
    }

    @Test
    void nonEmptyTraverseLeavesWhyNotNull() {
        Link calls = new Link("e", "java.method:a.b.C#m()", "java.method:a.b.D#n()", "calls",
                Confidence.EXACT, "r", Map.of(), "p", "generation-1",
                List.of(new Evidence("p", "src/x.java", 1, 1, "", "f", Confidence.EXACT)));
        RetrievalService service = index(List.of(
                artifact("java.method:a.b.C#m()", "java.method"),
                artifact("java.method:a.b.D#n()", "java.method")), List.of(calls));

        TraverseResult result = service.traverse(
                new TraverseQuery("java.method:a.b.C#m()", null, 8, 3, Set.of(), TraverseDirection.FORWARD));

        assertThat(result.paths()).isNotEmpty();
        assertThat(result.whyNot()).isNull();
    }

    @Test
    void notWiredShortCircuitLeavesWhyNotNullWithDiagnostics() {
        // A bare, never-indexed service is not wired → not-indexed short-circuit (returns before load).
        RetrievalService bare = new RetrievalService();

        TraverseResult result = bare.traverse(
                new TraverseQuery("java.class:a.b.C", null, 8, 3, Set.of(), TraverseDirection.REVERSE));

        assertThat(result.paths()).isEmpty();
        // The not-wired short-circuit returns BEFORE the snapshot load → no classification possible.
        assertThat(result.whyNot()).isNull();
    }

    @Test
    void invalidArtifactIdShortCircuitLeavesWhyNotNull() {
        RetrievalService service = index(List.of(artifact("java.class:a.b.C", "java.class")), List.of());

        TraverseResult result = service.traverse(
                new TraverseQuery("   ", null, 8, 3, Set.of(), TraverseDirection.REVERSE));

        assertThat(result.whyNot()).isNull();
        assertThat(result.diagnostics()).contains("traverse.invalid_artifact_id");
    }

    // ---- Feature 254 US3 (SC-001 dogfood evidence): iface→impl via `implements` only, end-to-end ----

    private static Link link(String from, String to, String type) {
        return new Link(from + "|" + type + "|" + to, from, to, type, Confidence.EXACT, "r", Map.of(),
                "p", "generation-1",
                List.of(new Evidence("p", "src/x.java", 1, 1, "", "f", Confidence.EXACT)));
    }

    @Test
    void bothDirectionTraversesReverseEdgeToReachTheSourceNode() {
        // Engine invariant US3 AC2 depends on: a BOTH traverse from a node that is the TARGET of an edge
        // must reach the edge's SOURCE (walk the edge backwards). Before the fix the BOTH next-node was
        // always link.targetId(), so a reverse edge resolved back to the current node and was dropped.
        String iface = "java.class:a.b.Repo";
        String impl = "java.class:a.b.RepoImpl";
        RetrievalService service = index(
                List.of(artifact(iface, "java.class"), artifact(impl, "java.class")),
                List.of(link(impl, iface, "implements")));

        TraverseResult both = service.traverse(
                new TraverseQuery(iface, impl, 20, 3, Set.of(), TraverseDirection.BOTH));

        assertThat(both.paths()).hasSize(1);
        assertThat(both.paths().get(0).artifactIds()).containsExactly(iface, impl);
        assertThat(both.paths().get(0).linkTypes()).containsExactly("implements");
    }

    /**
     * US3 AC1/AC2 (SC-001) — the REAL dogfood shape: an interface node and an implementing class node
     * connected ONLY by an {@code implements} edge (impl→iface). A default FORWARD {@code explain_related}
     * from the interface never reaches the impl (the edge points the other way) and must emit
     * {@code NO_PATH_WITHIN_BOUNDS} WITH the exact {@code direction:both} hint; the same pair with
     * {@code direction:both} finds the path and appends NO extra hint. Driven through the REAL wired
     * service + its directional BFS (not a stub) so the iface→impl topology is genuinely exercised.
     */
    @Test
    void ifaceToImplViaImplementsOnly_forwardHintsBoth_bothFindsPathNoHint() {
        String iface = "java.class:a.b.Repo";
        String impl = "java.class:a.b.RepoImpl";
        RetrievalService service = index(
                List.of(artifact(iface, "java.class"), artifact(impl, "java.class")),
                List.of(link(impl, iface, "implements")));
        io.effective.retrieval.core.runtime.explain.ExplainRelatedFormatter formatter =
                new io.effective.retrieval.core.runtime.explain.ExplainRelatedFormatter(service, null);

        // AC1: default FORWARD from the interface → no path (edge is impl→iface) + the exact both-hint.
        io.effective.retrieval.core.runtime.explain.ProofTrace forward = formatter.formatTargetMode(
                new io.effective.retrieval.core.runtime.explain.ExplainRelatedRequest(iface, impl,
                        io.effective.retrieval.core.runtime.explain.ExplainRelatedRequest.STYLE_PROOF,
                        3, 20, "forward"));

        assertThat(forward.paths()).isEmpty();
        assertThat(forward.whyNot().reason()).isEqualTo("no_path_within_bounds");
        assertThat(forward.whyNot().message()).isEqualTo(
                "No path connects from and to within the searched depth bound; widen maxDepth or check "
                        + "the ids. Searched FORWARD only — an alternate-direction edge MAY exist; "
                        + "retry with direction:both.");

        // AC2: direction:both → the path IS found (confirming the hint was correct) + NO extra hint.
        io.effective.retrieval.core.runtime.explain.ProofTrace both = formatter.formatTargetMode(
                new io.effective.retrieval.core.runtime.explain.ExplainRelatedRequest(iface, impl,
                        io.effective.retrieval.core.runtime.explain.ExplainRelatedRequest.STYLE_PROOF,
                        3, 20, "both"));

        assertThat(both.paths()).isNotEmpty();
        assertThat(both.whyNot()).isNull();
    }
}
