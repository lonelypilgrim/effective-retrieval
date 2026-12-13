package io.effective.retrieval.core.runtime.service;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class RetrievalServiceTraverseTest {
    @TempDir
    Path projectRoot;

    @Test
    void traverseWithBlankFromIdReturnsInvalidIdDiagnostic() {
        RetrievalService service = service(new LuceneArtifactSearch(), new GraphSnapshotStore(),
                new IndexingManifestStore());

        RetrievalService.TraverseResult result = service.traverse(
                new RetrievalService.TraverseQuery("", null, 5, 3, Set.of(),
                        RetrievalService.TraverseDirection.FORWARD));

        assertThat(result.paths()).isEmpty();
        assertThat(result.diagnostics()).containsExactly("traverse.invalid_artifact_id");
    }

    @Test
    void traverseFindsForwardPathsToTarget() {
        Artifact a = artifact("a:1");
        Artifact b = artifact("a:2");
        Artifact c = artifact("a:3");
        Link ab = link(a.id(), b.id(), "calls");
        Link bc = link(b.id(), c.id(), "calls");
        RetrievalService service = wiredService(List.of(a, b, c), List.of(ab, bc));

        RetrievalService.TraverseResult result = service.traverse(
                new RetrievalService.TraverseQuery(a.id(), c.id(), 5, 3, Set.of(),
                        RetrievalService.TraverseDirection.FORWARD));

        assertThat(result.paths()).hasSize(1);
        RetrievalService.TraversePath p = result.paths().get(0);
        assertThat(p.artifactIds()).containsExactly(a.id(), b.id(), c.id());
        assertThat(p.linkTypes()).containsExactly("calls", "calls");
        assertThat(p.hopCount()).isEqualTo(2);
        assertThat(p.totalConfidence()).isEqualTo(1.0); // EXACT * EXACT
    }

    @Test
    void traverseRespectsLinkTypeFilter() {
        Artifact a = artifact("a:1");
        Artifact b = artifact("a:2");
        Link reads = link(a.id(), b.id(), "reads");
        Link writes = link(a.id(), b.id(), "writes");
        RetrievalService service = wiredService(List.of(a, b), List.of(reads, writes));

        RetrievalService.TraverseResult readsOnly = service.traverse(
                new RetrievalService.TraverseQuery(a.id(), b.id(), 3, 5, Set.of("reads"),
                        RetrievalService.TraverseDirection.FORWARD));

        assertThat(readsOnly.paths()).hasSize(1);
        assertThat(readsOnly.paths().get(0).linkTypes()).containsExactly("reads");
    }

    @Test
    void traverseRespectsMaxDepthCap() {
        Artifact a = artifact("a:1");
        Artifact b = artifact("a:2");
        Artifact c = artifact("a:3");
        Link ab = link(a.id(), b.id(), "calls");
        Link bc = link(b.id(), c.id(), "calls");
        RetrievalService service = wiredService(List.of(a, b, c), List.of(ab, bc));

        // maxDepth=1 means only paths up to 1 hop are explored.
        RetrievalService.TraverseResult result = service.traverse(
                new RetrievalService.TraverseQuery(a.id(), c.id(), 1, 3, Set.of(),
                        RetrievalService.TraverseDirection.FORWARD));

        assertThat(result.paths()).isEmpty(); // c requires 2 hops; truncated by depth
    }

    @Test
    void traverseReverseDirectionWorks() {
        Artifact a = artifact("a:1");
        Artifact b = artifact("a:2");
        Link ab = link(a.id(), b.id(), "calls");
        RetrievalService service = wiredService(List.of(a, b), List.of(ab));

        RetrievalService.TraverseResult result = service.traverse(
                new RetrievalService.TraverseQuery(b.id(), a.id(), 5, 3, Set.of(),
                        RetrievalService.TraverseDirection.REVERSE));

        assertThat(result.paths()).hasSize(1);
        assertThat(result.paths().get(0).artifactIds()).containsExactly(b.id(), a.id());
    }

    @Test
    void traverseDiscoveryModeOmitsTargetAndReturnsReachableNodes() {
        Artifact a = artifact("a:1");
        Artifact b = artifact("a:2");
        Artifact c = artifact("a:3");
        Link ab = link(a.id(), b.id(), "calls");
        Link ac = link(a.id(), c.id(), "calls");
        RetrievalService service = wiredService(List.of(a, b, c), List.of(ab, ac));

        // No target: discover reachable nodes from a.
        RetrievalService.TraverseResult result = service.traverse(
                new RetrievalService.TraverseQuery(a.id(), null, 2, 10, Set.of(),
                        RetrievalService.TraverseDirection.FORWARD));

        assertThat(result.paths()).hasSize(2); // a→b and a→c
        assertThat(result.paths()).extracting(p -> p.artifactIds().get(p.artifactIds().size() - 1))
                .containsExactlyInAnyOrder(b.id(), c.id());
    }

    @Test
    void traverseClampsMaxDepthAndMaxPathsToCapsAndDefaults() {
        Artifact a = artifact("a:1");
        RetrievalService service = wiredService(List.of(a), List.of());

        // Request 999 depth + 999 paths — should clamp to 10/20.
        RetrievalService.TraverseResult result = service.traverse(
                new RetrievalService.TraverseQuery(a.id(), null, 999, 999, Set.of(),
                        RetrievalService.TraverseDirection.FORWARD));

        // No links → no paths regardless, but query must not throw.
        assertThat(result.paths()).isEmpty();
        assertThat(result.diagnostics()).isEmpty();
    }

    @Test
    void traverseReportsTruncatedWhenMorePathsExist() {
        Artifact a = artifact("a:1");
        Artifact b1 = artifact("a:b1");
        Artifact b2 = artifact("a:b2");
        Artifact b3 = artifact("a:b3");
        Artifact b4 = artifact("a:b4");
        RetrievalService service = wiredService(List.of(a, b1, b2, b3, b4),
                List.of(link(a.id(), b1.id(), "calls"),
                        link(a.id(), b2.id(), "calls"),
                        link(a.id(), b3.id(), "calls"),
                        link(a.id(), b4.id(), "calls")));

        // Request maxPaths=2; there are 4 reachable, expect truncated.
        RetrievalService.TraverseResult result = service.traverse(
                new RetrievalService.TraverseQuery(a.id(), null, 1, 2, Set.of(),
                        RetrievalService.TraverseDirection.FORWARD));

        assertThat(result.paths()).hasSize(2);
        assertThat(result.truncated()).isTrue();
    }

    @Test
    void defaultDepthReachesADeepSixHopChainThatDepthFiveCannot() {
        // Feature 074: a typical action→bean→service→dao→class→statement→table chain is ~6 hops.
        // The DEFAULT traverse depth (8) must reach it; the prior default (5) could not — the gap
        // that made traverse "decorative" vs trace_path (which searches to depth 20).
        List<Artifact> artifacts = new java.util.ArrayList<>();
        List<Link> links = new java.util.ArrayList<>();
        for (int i = 1; i <= 7; i++) {
            artifacts.add(artifact("a:" + i));
            if (i > 1) {
                links.add(link("a:" + (i - 1), "a:" + i, "calls"));
            }
        }
        RetrievalService service = wiredService(artifacts, links);

        RetrievalService.TraverseResult atDefault = service.traverse(new RetrievalService.TraverseQuery(
                "a:1", "a:7", RetrievalService.TRAVERSE_DEFAULT_MAX_DEPTH,
                RetrievalService.TRAVERSE_DEFAULT_MAX_PATHS, Set.of(),
                RetrievalService.TraverseDirection.FORWARD));
        RetrievalService.TraverseResult atOldDefaultFive = service.traverse(new RetrievalService.TraverseQuery(
                "a:1", "a:7", 5, RetrievalService.TRAVERSE_DEFAULT_MAX_PATHS, Set.of(),
                RetrievalService.TraverseDirection.FORWARD));

        assertThat(atDefault.paths()).hasSize(1);
        assertThat(atDefault.paths().get(0).artifactIds())
                .containsExactly("a:1", "a:2", "a:3", "a:4", "a:5", "a:6", "a:7");
        assertThat(atOldDefaultFive.paths()).as("depth 5 cannot reach a 6-hop target").isEmpty();
    }

    @Test
    void traverseDepthCapMatchesTracePathReach() {
        // The cap (20) lets a caller traverse as deep as trace_path's findPath depth (20).
        assertThat(RetrievalService.TRAVERSE_MAX_DEPTH_CAP).isEqualTo(20);
        assertThat(RetrievalService.TRAVERSE_DEFAULT_MAX_DEPTH).isEqualTo(8);
    }

    // ============================================================
    // Feature 176 (FR-006 / T004–T006): trace_path → traverse zero-evidence-loss.
    // The former trace_path tool emitted per-hop sourceLocation + per-edge linkReason/linkType
    // plus a trace.search_budget_exhausted diagnostic. After absorption into target-mode
    // traverse, these must be reproduced exactly; discovery mode must stay empty (zero drift).
    // ============================================================

    @Test
    void targetModeTraversePopulatesPerHopEvidenceMatchingFormerTracePath() {
        // (a) Target-mode evidence parity. The fixture's artifact sourceLocation is "src/<id>.java"
        // and every link's reason is "test link" (see the artifact()/link() helpers). A target
        // traverse must reproduce that exact per-hop evidence — the data the old trace_path emitted.
        Artifact a = artifact("a:1");
        Artifact b = artifact("a:2");
        Artifact c = artifact("a:3");
        Link ab = link(a.id(), b.id(), "calls");
        Link bc = link(b.id(), c.id(), "reads");
        RetrievalService service = wiredService(List.of(a, b, c), List.of(ab, bc));

        RetrievalService.TraverseResult result = service.traverse(
                new RetrievalService.TraverseQuery(a.id(), c.id(), 5, 3, Set.of(),
                        RetrievalService.TraverseDirection.FORWARD));

        assertThat(result.paths()).hasSize(1);
        RetrievalService.TraversePath p = result.paths().get(0);
        // Per-node source locations parallel artifactIds (concrete fixture values, not a tautology).
        assertThat(p.sourceLocations())
                .containsExactly("src/a:1.java", "src/a:2.java", "src/a:3.java");
        // Per-edge link reasons parallel linkTypes; the link() helper sets every reason to "test link".
        assertThat(p.linkReasons()).containsExactly("test link", "test link");
        assertThat(p.linkTypes()).containsExactly("calls", "reads");
    }

    @Test
    void targetModeTraverseEmitsBudgetExhaustedDiagnosticWhenNodeBudgetAborts() {
        // (b) Budget-abort parity. With a tiny global node-visit budget the target search aborts
        // before reaching the (reachable) target, surfacing the same trace.search_budget_exhausted
        // diagnostic the former trace_path emitted. Chain a→b→c→d; target d at depth 3; budget 1.
        Artifact a = artifact("a:1");
        Artifact b = artifact("a:2");
        Artifact c = artifact("a:3");
        Artifact d = artifact("a:4");
        RetrievalService service = wiredService(List.of(a, b, c, d),
                List.of(link(a.id(), b.id(), "calls"),
                        link(b.id(), c.id(), "calls"),
                        link(c.id(), d.id(), "calls")))
                .withTraceNodeBudget(1);

        RetrievalService.TraverseResult result = service.traverse(
                new RetrievalService.TraverseQuery(a.id(), d.id(), 20, 3, Set.of(),
                        RetrievalService.TraverseDirection.FORWARD));

        assertThat(result.paths()).isEmpty();
        assertThat(result.diagnostics()).contains("trace.search_budget_exhausted");
    }

    @Test
    void discoveryModeTraverseLeavesEvidenceListsEmptyForZeroDrift() {
        // (c) Discovery-mode zero-drift guard. A no-target traverse must NOT populate the new
        // sourceLocations/linkReasons lists — they stay empty so the renderer compacts the `hops`
        // key away and discovery payloads remain byte-identical to pre-176.
        Artifact a = artifact("a:1");
        Artifact b = artifact("a:2");
        Artifact c = artifact("a:3");
        RetrievalService service = wiredService(List.of(a, b, c),
                List.of(link(a.id(), b.id(), "calls"), link(a.id(), c.id(), "calls")));

        RetrievalService.TraverseResult result = service.traverse(
                new RetrievalService.TraverseQuery(a.id(), null, 2, 10, Set.of(),
                        RetrievalService.TraverseDirection.FORWARD));

        assertThat(result.paths()).isNotEmpty();
        assertThat(result.paths())
                .allSatisfy(p -> {
                    assertThat(p.sourceLocations()).isEmpty();
                    assertThat(p.linkReasons()).isEmpty();
                });
    }

    @Test
    void targetModeDefaultDepthReachesADeepTwentyHopTargetTracePathFound() {
        // (e) Depth parity. The former trace_path searched to depth 20. A DEFAULT target-mode
        // traverse (caller leaves maxDepth unset → 0) must apply the depth-20 envelope and still
        // reach a target a chain-length the old default-8 traverse could not. Build a 20-hop chain
        // (a:1 → … → a:21, 20 edges) and assert a default target traverse returns it.
        List<Artifact> artifacts = new java.util.ArrayList<>();
        List<Link> links = new java.util.ArrayList<>();
        for (int i = 1; i <= 21; i++) {
            artifacts.add(artifact("a:" + i));
            if (i > 1) {
                links.add(link("a:" + (i - 1), "a:" + i, "calls"));
            }
        }
        RetrievalService service = wiredService(artifacts, links);

        // maxDepth=0 → caller did not override → target mode applies the depth-20 envelope (C3).
        RetrievalService.TraverseResult atDefault = service.traverse(new RetrievalService.TraverseQuery(
                "a:1", "a:21", 0, RetrievalService.TRAVERSE_DEFAULT_MAX_PATHS, Set.of(),
                RetrievalService.TraverseDirection.FORWARD));
        // The old default reach (8) cannot find a 20-hop target — proves the envelope mattered.
        RetrievalService.TraverseResult atOldDefaultEight = service.traverse(new RetrievalService.TraverseQuery(
                "a:1", "a:21", RetrievalService.TRAVERSE_DEFAULT_MAX_DEPTH,
                RetrievalService.TRAVERSE_DEFAULT_MAX_PATHS, Set.of(),
                RetrievalService.TraverseDirection.FORWARD));

        assertThat(atDefault.paths()).hasSize(1);
        assertThat(atDefault.paths().get(0).hopCount()).isEqualTo(20);
        assertThat(atDefault.paths().get(0).artifactIds()).hasSize(21).startsWith("a:1").endsWith("a:21");
        assertThat(atOldDefaultEight.paths()).as("depth 8 cannot reach a 20-hop target").isEmpty();
    }

    @Test
    void traverseDefaultMaxPathsIsFifteenCappedAtTwenty() {
        assertThat(RetrievalService.TRAVERSE_DEFAULT_MAX_PATHS).isEqualTo(15);
        assertThat(RetrievalService.TRAVERSE_MAX_PATHS_CAP).isEqualTo(20);
    }

    @Test
    void traverseDiscoveryAtDefaultReturnsUpToFifteenNeighbors() {
        Artifact hub = artifact("a:hub");
        List<Artifact> all = new ArrayList<>();
        all.add(hub);
        List<Link> links = new ArrayList<>();
        for (int i = 0; i < 18; i++) { // more than the default so the bound is observable
            Artifact n = artifact("a:n" + i);
            all.add(n);
            links.add(link(hub.id(), n.id(), "calls"));
        }
        RetrievalService service = wiredService(all, links);

        // maxPaths = 0 → clampTraverse substitutes TRAVERSE_DEFAULT_MAX_PATHS.
        RetrievalService.TraverseResult result = service.traverse(
                new RetrievalService.TraverseQuery(hub.id(), null, 2, 0, Set.of(),
                        RetrievalService.TraverseDirection.FORWARD));

        assertThat(result.paths()).hasSize(15);
    }

    @Test
    void traverseExplicitMaxPathsIsHonoredOverDefault() {
        Artifact hub = artifact("a:hub");
        List<Artifact> all = new ArrayList<>();
        all.add(hub);
        List<Link> links = new ArrayList<>();
        for (int i = 0; i < 18; i++) {
            Artifact n = artifact("a:n" + i);
            all.add(n);
            links.add(link(hub.id(), n.id(), "calls"));
        }
        RetrievalService service = wiredService(all, links);

        // Explicit positive maxPaths=2 is honored (clampTraverse returns Math.min(2, cap)),
        // NOT replaced by the new default of 15.
        RetrievalService.TraverseResult result = service.traverse(
                new RetrievalService.TraverseQuery(hub.id(), null, 2, 2, Set.of(),
                        RetrievalService.TraverseDirection.FORWARD));

        assertThat(result.paths()).hasSize(2);
    }

    private RetrievalService wiredService(List<Artifact> artifacts, List<Link> links) {
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        GraphSnapshotStore graphStore = new GraphSnapshotStore();
        IndexingManifestStore manifestStore = new IndexingManifestStore();
        lucene.index(artifacts, "gen-1");
        graphStore.save(IndexingCoordinator.graphSnapshotPath(projectRoot),
                graphStore.build("gen-1", "gen-1", artifacts, links));
        manifestStore.save(IndexingCoordinator.manifestPath(projectRoot), new IndexingManifest("gen-1",
                artifacts.size(), Map.of(), List.of(), List.of(), "2026-05-25T00:00:00Z"));
        return service(lucene, graphStore, manifestStore);
    }

    private RetrievalService service(LuceneArtifactSearch lucene, GraphSnapshotStore graphStore,
                                     IndexingManifestStore manifestStore) {
        return new RetrievalService(null, lucene, new GraphTraversalService(), graphStore, manifestStore,
                projectRoot);
    }

    private static Artifact artifact(String id) {
        return new Artifact(id, id.substring(0, id.indexOf(':')), "module", id, id, "summary " + id,
                "search " + id, "src/" + id + ".java",
                Map.of(), "test", "gen-1",
                List.of(new Evidence("test", "src/" + id + ".java", 1, 1, "", "fixture", Confidence.EXACT)));
    }

    private static Link link(String sourceId, String targetId, String type) {
        return new Link(sourceId + ":" + type + ":" + targetId, sourceId, targetId, type,
                Confidence.EXACT, "test link", Map.of(), "test", "gen-1",
                List.of(new Evidence("test", "src/link.xml", 4, 4, "", "fixture", Confidence.EXACT)));
    }
}
