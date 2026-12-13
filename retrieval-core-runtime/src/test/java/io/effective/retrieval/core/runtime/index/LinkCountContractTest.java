package io.effective.retrieval.core.runtime.index;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GenerationFreshnessState;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.IndexingValidationSummary;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.runtime.architecture.ArchitectureOverview;
import io.effective.retrieval.core.runtime.architecture.ArchitectureReadModel;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Feature 112 — cross-component link-count contract cases not covered by the per-class unit tests:
 * the manifest-level cross-invariant guard, live-vs-manifest summary parity (FR-010), cross-surface
 * graph-count equality (status vs architecture), and a REAL drop produced by dangling-endpoint pruning
 * so the identity {@code generated = graph + dropped} is exercised end-to-end (not just constructed).
 */
class LinkCountContractTest {

    private final ManifestValidationSummaryMapper mapper = new ManifestValidationSummaryMapper();
    private final RuntimeIndexingSummaryBuilder builder = new RuntimeIndexingSummaryBuilder();
    private final ArchitectureReadModel architecture = new ArchitectureReadModel();

    // ---- manifest-level cross-invariant guard (review item 1) ----

    @Test
    void manifestRejectsGraphCountExceedingGeneratedCount() {
        assertThatThrownBy(() -> manifest(/*generated*/ 1, /*graph*/ 2, chainSnapshot(1).linkCount()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("graphLinkCount");
    }

    @Test
    void manifestAcceptsNullGraphCount() {
        IndexingManifest legacy = new IndexingManifest("g", 2, Map.of("java.class", 2),
                List.of(new PluginStatus("p", "0.1.0", PluginRunStatus.COMPLETED, 2, 3, List.of())),
                List.of(), "2026-06-02T00:00:00Z"); // 6-arg convenience ⇒ graphLinkCount == null
        assertThat(legacy.graphLinkCount()).isNull();
    }

    // ---- FR-010: the live (snapshot-backed) and manifest-only summary paths must agree ----

    @Test
    void liveAndManifestSummaryPathsReportIdenticalCounts() {
        GraphSnapshot snapshot = chainSnapshot(5);               // 5 surviving graph links
        IndexingManifest manifest = manifest(7, 5, snapshot.linkCount()); // generated 7, graph 5

        IndexingValidationSummary live = builder.build(manifest, snapshot, GenerationFreshnessState.CURRENT, 0, 32);
        IndexingValidationSummary fromManifest = mapper.toSummary(manifest);

        assertThat(live.generatedLinkCount()).isEqualTo(7).isEqualTo(fromManifest.generatedLinkCount());
        assertThat(live.graphLinkCount()).isEqualTo(5).isEqualTo(fromManifest.graphLinkCount());
        assertThat(live.droppedLinkCount()).isEqualTo(2).isEqualTo(fromManifest.droppedLinkCount());
    }

    // ---- cross-surface equality: architecture graph total == status graph total ----

    @Test
    void architectureGraphLinkCountEqualsStatusGraphLinkCount() {
        GraphSnapshot snapshot = chainSnapshot(5);
        IndexingManifest manifest = manifest(7, 5, snapshot.linkCount());

        ArchitectureOverview overview = architecture.overview(snapshot, manifest, null);
        IndexingValidationSummary status = builder.build(manifest, snapshot, GenerationFreshnessState.CURRENT, 0, 32);

        assertThat(overview.totals().graphLinkCount()).isEqualTo(5L);
        assertThat((long) status.graphLinkCount()).isEqualTo(overview.totals().graphLinkCount());
    }

    // ---- a REAL drop: a dangling link is pruned by the snapshot, so graph < generated ----

    @Test
    void danglingLinkPruneProducesPositiveDroppedCountAndPreservesIdentity() {
        // Two produced links; one targets an absent artifact and is pruned during snapshot build.
        Artifact a0 = artifact("java.class:A0");
        Artifact a1 = artifact("java.class:A1");
        Link valid = link(a0.id(), a1.id());
        Link dangling = link(a0.id(), "java.class:MISSING");
        GraphSnapshot snapshot = new GraphSnapshotStore().build("g", "g", List.of(a0, a1),
                new ArrayList<>(List.of(valid, dangling)));

        assertThat(snapshot.linkCount()).isEqualTo(1L); // dangling link pruned (2 produced -> 1 navigable)

        IndexingManifest manifest = manifest(/*generated*/ 2, /*graph*/ (int) snapshot.linkCount(),
                snapshot.linkCount());
        IndexingValidationSummary summary = mapper.toSummary(manifest);

        assertThat(summary.generatedLinkCount()).isEqualTo(2);
        assertThat(summary.graphLinkCount()).isEqualTo(1);
        assertThat(summary.droppedLinkCount()).isEqualTo(1); // identity: 2 = 1 + 1
        assertThat(summary.linkCountReason()).isEqualTo(IndexingValidationSummary.LINK_COUNT_REASON);
    }

    // ---- fixtures ----

    /** A snapshot whose navigable link count is exactly {@code links} (a chain a0->a1->...->a{links}). */
    private GraphSnapshot chainSnapshot(int links) {
        List<Artifact> artifacts = new ArrayList<>();
        for (int i = 0; i <= links; i++) {
            artifacts.add(artifact("java.class:A" + i));
        }
        List<Link> linkList = new ArrayList<>();
        for (int i = 0; i < links; i++) {
            linkList.add(link("java.class:A" + i, "java.class:A" + (i + 1)));
        }
        return new GraphSnapshotStore().build("g", "g", artifacts, linkList);
    }

    private IndexingManifest manifest(int generated, int graph, long ignoredSnapshotCount) {
        return new IndexingManifest("g", 2, Map.of("java.class", 2),
                List.of(new PluginStatus("p", "0.1.0", PluginRunStatus.COMPLETED, 2, generated, List.of())),
                List.of(), List.of(), "2026-06-02T00:00:00Z", Map.of("maven-inferred", 1), Map.of(),
                generated, Map.of("calls", generated), List.of("p"), 0L, graph);
    }

    private Artifact artifact(String id) {
        Evidence evidence = new Evidence("java-source", "src/main/java/A.java", 1, 1, "x", "fixture",
                Confidence.EXACT);
        return new Artifact(id, "java.class", "pkg", id, id, id, id, "src/main/java/A.java:L1-L1",
                Map.of(), "java-source", "g", List.of(evidence));
    }

    private Link link(String sourceId, String targetId) {
        Evidence evidence = new Evidence("java-source", "src/main/java/A.java", 1, 1, "x", "fixture",
                Confidence.INFERRED);
        return new Link(sourceId + ":calls:" + targetId, sourceId, targetId, "calls", Confidence.INFERRED,
                "fixture", Map.of(), "java-source", "g", List.of(evidence));
    }
}
