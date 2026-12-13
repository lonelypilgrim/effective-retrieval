package io.effective.retrieval.core.runtime.service;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.api.model.RetrievalStatus;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.core.runtime.index.PluginRunStatus;
import io.effective.retrieval.core.runtime.index.PluginStatus;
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

class RetrievalServiceWiringTest {
    @TempDir
    Path projectRoot;

    @Test
    void searchArtifactsDelegatesToLuceneAndPreservesRanking() {
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        lucene.index(List.of(artifact("java.class:com.example.OrderController", "java.class",
                "OrderController", "com.example.OrderController")), "generation-007");
        RetrievalService service = service(lucene, new GraphSnapshotStore(), new IndexingManifestStore(), null);

        List<RankedResult> results = service.searchArtifacts("OrderController", null, null,
                new RetrievalControls(0.0, 10, 32768, 8, 8, 50, true, Set.of(), Set.of()));

        assertThat(results).extracting(RankedResult::artifactId)
                .containsExactly("java.class:com.example.OrderController");
        assertThat(results.getFirst().rank()).isEqualTo(1);
        assertThat(results.getFirst().name()).isEqualTo("OrderController");
        assertThat(results.getFirst().qualifiedName()).isEqualTo("com.example.OrderController");
    }

    @Test
    void indexProjectDelegatesToCoordinatorAndReturnsFreshStatus() {
        Artifact artifact = artifact("java.class:OrderService", "java.class", "OrderService",
                "com.example.OrderService");
        IndexingCoordinator coordinator = new IndexingCoordinator(new LuceneArtifactSearch(), new GraphSnapshotStore(),
                new IndexingManifestStore(), List.of(testPlugin(artifact)));
        RetrievalService service = service(new LuceneArtifactSearch(), new GraphSnapshotStore(),
                new IndexingManifestStore(), coordinator);

        RetrievalStatus status = service.indexProject(projectRoot);

        assertThat(status.artifactGenerationId()).startsWith("generation-");
        assertThat(status.graphGenerationId()).isEqualTo(status.artifactGenerationId());
        assertThat(status.freshness()).isEqualTo("FRESH");
        // Feature 157 (FR-010): a first index has no fact cache → full rebuild via the named
        // index.incremental_fallback INFO.
        assertThat(status.diagnostics()).extracting(diagnostic -> diagnostic.code() + ":" + diagnostic.severity())
                .containsExactly("profile.source_root_fallback:WARN", "index.incremental_fallback:INFO",
                        "role.classification_unknown:INFO");
    }

    @Test
    void statusReportsNotIndexedWhenManifestIsAbsent() {
        RetrievalStatus status = service(new LuceneArtifactSearch(), new GraphSnapshotStore(),
                new IndexingManifestStore(), null).status();

        assertThat(status.artifactGenerationId()).isNull();
        assertThat(status.graphGenerationId()).isNull();
        assertThat(status.freshness()).isEqualTo("NOT_INDEXED");
        assertThat(status.diagnostics()).isEmpty();
    }

    @Test
    void statusReportsStaleWhenLuceneGenerationDoesNotMatchManifest() {
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        GraphSnapshotStore graphStore = new GraphSnapshotStore();
        IndexingManifestStore manifestStore = new IndexingManifestStore();
        Artifact artifact = artifact("java.class:OrderService", "java.class", "OrderService",
                "com.example.OrderService");
        // Lucene is indexed at "old-generation", but the manifest records a newer "new-generation".
        // This divergence triggers the STALE state (e.g., after a new indexing run that updated the
        // manifest and graph snapshot but has not yet been reloaded into Lucene).
        lucene.index(List.of(artifact), "old-generation");
        GraphSnapshot snapshot = graphStore.build("new-generation", "new-generation", List.of(artifact), List.of());
        graphStore.save(IndexingCoordinator.graphSnapshotPath(projectRoot), snapshot);
        manifestStore.save(IndexingCoordinator.manifestPath(projectRoot), new IndexingManifest("new-generation", 1,
                Map.of("java.class", 1), List.of(new PluginStatus("java-source", "0.1.0",
                PluginRunStatus.COMPLETED, 1, 0, List.of())), List.of(), "2026-05-17T02:00:00Z"));
        RetrievalService service = service(lucene, graphStore, manifestStore, null);

        RetrievalStatus status = service.status();

        assertThat(status.freshness()).isEqualTo("STALE");
        assertThat(status.diagnostics()).extracting(diagnostic -> diagnostic.code() + ":" + diagnostic.severity())
                .containsExactly("retrieval.stale_generation:WARN");
    }

    @Test
    void tracePathLoadsSnapshotAndReturnsExactPathIds() {
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        GraphSnapshotStore graphStore = new GraphSnapshotStore();
        IndexingManifestStore manifestStore = new IndexingManifestStore();
        Artifact bean = artifact("spring.bean:orderService", "spring.bean", "orderService",
                "com.example.OrderService");
        Artifact serviceArtifact = artifact("java.class:com.example.OrderService", "java.class", "OrderService",
                "com.example.OrderService");
        Artifact table = artifact("db.table:orders", "db.table", "ORDERS", "ORDERS");
        Link first = link(bean.id(), serviceArtifact.id(), "configured_as");
        Link second = link(serviceArtifact.id(), table.id(), "reads");
        lucene.index(List.of(bean, serviceArtifact, table), "generation-007");
        graphStore.save(IndexingCoordinator.graphSnapshotPath(projectRoot),
                graphStore.build("generation-007", "generation-007", List.of(bean, serviceArtifact, table), List.of(first, second)));
        manifestStore.save(IndexingCoordinator.manifestPath(projectRoot), new IndexingManifest("generation-007", 3,
                Map.of("db.table", 1, "java.class", 1, "spring.bean", 1), List.of(), List.of(),
                "2026-05-17T02:00:00Z"));
        RetrievalService service = service(lucene, graphStore, manifestStore, null);

        RetrievalService.TracePathResult result = service.tracePath(bean.id(), table.id());

        assertThat(result.freshness()).isEqualTo("FRESH");
        assertThat(result.paths()).containsExactly(List.of(bean.id(), serviceArtifact.id(), table.id()));
        assertThat(result.hops()).extracting(RetrievalService.TraceHop::artifactId)
                .containsExactly(bean.id(), serviceArtifact.id(), table.id());
        assertThat(result.hops()).extracting(RetrievalService.TraceHop::sourceLocation)
                .containsExactly(bean.sourceLocation(), serviceArtifact.sourceLocation(), table.sourceLocation());
        assertThat(result.hops()).extracting(RetrievalService.TraceHop::linkType)
                .containsExactly("", "configured_as", "reads");
        assertThat(result.diagnostics()).isEmpty();
    }

    @Test
    void tracePathReturnsNoPathDiagnosticForDisconnectedArtifacts() {
        RetrievalService service = service(new LuceneArtifactSearch(), new GraphSnapshotStore(),
                new IndexingManifestStore(), null);

        RetrievalService.TracePathResult result = service.tracePath("a:one", "a:two");

        assertThat(result.freshness()).isEqualTo("NOT_INDEXED");
        assertThat(result.paths()).isEmpty();
        assertThat(result.diagnostics()).containsExactly("retrieval.not_indexed");
    }

    @Test
    void tracePathWithBlankFromIdReturnsInvalidArtifactIdDiagnostic() {
        // Bug F regression: blank IDs MUST return empty hops + diagnostic,
        // never a single-fields empty hop. See plan §Task 2 for context.
        RetrievalService service = service(new LuceneArtifactSearch(), new GraphSnapshotStore(),
                new IndexingManifestStore(), null);

        RetrievalService.TracePathResult result = service.tracePath("", "spring.bean:foo");

        assertThat(result.paths()).isEmpty();
        assertThat(result.hops()).isEmpty();
        assertThat(result.diagnostics()).containsExactly("trace.invalid_artifact_id");
    }

    @Test
    void tracePathWithBlankToIdReturnsInvalidArtifactIdDiagnostic() {
        RetrievalService service = service(new LuceneArtifactSearch(), new GraphSnapshotStore(),
                new IndexingManifestStore(), null);

        RetrievalService.TracePathResult result = service.tracePath("spring.bean:foo", "  ");

        assertThat(result.paths()).isEmpty();
        assertThat(result.hops()).isEmpty();
        assertThat(result.diagnostics()).containsExactly("trace.invalid_artifact_id");
    }

    @Test
    void tracePathWithBothBlankReturnsInvalidArtifactIdNotSingleEmptyHop() {
        // Critical regression test for bug F: pre-fix this returned
        // hops=[TraceHop("","","","")] (one empty-fields hop) because
        // GraphTraversal's self-loop check (startId.equals(targetId)) fired
        // on two empty strings. Post-fix: hops MUST be empty list.
        RetrievalService service = service(new LuceneArtifactSearch(), new GraphSnapshotStore(),
                new IndexingManifestStore(), null);

        RetrievalService.TracePathResult result = service.tracePath("", "");

        assertThat(result.paths()).isEmpty();
        assertThat(result.hops()).isEmpty();
        assertThat(result.diagnostics()).containsExactly("trace.invalid_artifact_id");
    }

    @Test
    void tracePathWithNullIdsReturnsInvalidArtifactIdDiagnostic() {
        RetrievalService service = service(new LuceneArtifactSearch(), new GraphSnapshotStore(),
                new IndexingManifestStore(), null);

        RetrievalService.TracePathResult result = service.tracePath(null, null);

        assertThat(result.paths()).isEmpty();
        assertThat(result.hops()).isEmpty();
        assertThat(result.diagnostics()).containsExactly("trace.invalid_artifact_id");
    }

    @Test
    void explainFlowAndImpactReturnNotIndexedDiagnostics() {
        RetrievalService service = service(new LuceneArtifactSearch(), new GraphSnapshotStore(),
                new IndexingManifestStore(), null);

        assertThat(service.explainFlow("java.class:OrderService").diagnostics())
                .extracting(diagnostic -> diagnostic.code() + ":" + diagnostic.severity())
                .containsExactly("flow.not_indexed:WARN");
        assertThat(service.impact("java.class:OrderService").diagnostics())
                .extracting(diagnostic -> diagnostic.code() + ":" + diagnostic.severity())
                .containsExactly("impact.not_indexed:WARN");
    }

    private RetrievalService service(
            LuceneArtifactSearch lucene,
            GraphSnapshotStore graphStore,
            IndexingManifestStore manifestStore,
            IndexingCoordinator coordinator
    ) {
        return new RetrievalService(coordinator, lucene, new GraphTraversalService(), graphStore, manifestStore,
                projectRoot);
    }

    private io.effective.retrieval.core.api.plugin.RetrievalPlugin testPlugin(Artifact artifact) {
        return new io.effective.retrieval.core.api.plugin.RetrievalPlugin() {
            @Override
            public io.effective.retrieval.core.api.model.PluginDescriptor descriptor() {
                return new io.effective.retrieval.core.api.model.PluginDescriptor("test-plugin", "0.1.0",
                        List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), List.of());
            }

            @Override
            public List<io.effective.retrieval.core.api.plugin.ArtifactExtractor> artifactExtractors() {
                return List.of((root, context) -> List.of(artifact));
            }
        };
    }

    private Artifact artifact(String id, String kind, String name, String qualifiedName) {
        Evidence evidence = new Evidence("test", "src/" + name + ".java", 1, 3, name, "fixture", Confidence.EXACT);
        return new Artifact(id, kind, "orders", name, qualifiedName, "summary " + name,
                "search " + name, evidence.sourcePath() + ":L1-L3", Map.of(), "test", "fixture-generation",
                List.of(evidence));
    }

    private Link link(String sourceId, String targetId, String type) {
        Evidence evidence = new Evidence("test", "src/link.xml", 4, 4, type, "fixture", Confidence.EXACT);
        return new Link(sourceId + ":" + type + ":" + targetId, sourceId, targetId, type, Confidence.EXACT,
                "test link", Map.of(), "test", "fixture-generation", List.of(evidence));
    }
}
