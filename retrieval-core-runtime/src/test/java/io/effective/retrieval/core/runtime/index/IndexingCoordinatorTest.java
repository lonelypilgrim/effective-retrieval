package io.effective.retrieval.core.runtime.index;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.ArchitecturalRole;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.LinkExtractionScope;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.ArtifactExtractor;
import io.effective.retrieval.core.api.plugin.ArtifactLookup;
import io.effective.retrieval.core.api.plugin.ExtractionContext;
import io.effective.retrieval.core.api.plugin.LinkContext;
import io.effective.retrieval.core.api.plugin.LinkExtractor;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

class IndexingCoordinatorTest {
    @TempDir
    Path projectRoot;

    @Test
    void indexWritesManifestLuceneAndGraphWithOneGeneration() {
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        GraphSnapshotStore graphStore = new GraphSnapshotStore();
        IndexingManifestStore manifestStore = new IndexingManifestStore();
        Artifact service = artifact("java.class:OrderService", "java.class", "OrderService");
        Artifact bean = artifact("spring.bean:orderService", "spring.bean", "orderService");
        Link link = link(bean.id(), service.id(), "configured_as");
        IndexingCoordinator coordinator = new IndexingCoordinator(lucene, graphStore, manifestStore,
                List.of(plugin("spring-beans", List.of((root, context) -> List.of(bean, service)),
                        List.of(context -> {
                            assertThat(context.artifacts()).extracting(Artifact::id)
                                    .containsExactly(bean.id(), service.id());
                            assertThat(context.scope()).isEqualTo(LinkExtractionScope.PROJECT_WIDE);
                            return List.of(link);
                        }))));

        IndexingManifest manifest = coordinator.index(projectRoot);

        assertThat(manifest.artifactCount()).isEqualTo(2);
        assertThat(manifest.kindCounts()).containsExactlyInAnyOrderEntriesOf(Map.of("java.class", 1, "spring.bean", 1));
        assertThat(manifest.rootOriginCounts()).isEmpty();
        assertThat(manifest.profileRoots()).isEmpty();
        assertThat(manifest.pluginStatuses()).extracting(PluginStatus::runStatus)
                .containsExactly(PluginRunStatus.COMPLETED);
        assertThat(lucene.currentGenerationId()).contains(manifest.generationId());
        assertThat(lucene.getById(service.id()).orElseThrow().generationId()).isEqualTo(manifest.generationId());
        assertThat(manifestStore.load(IndexingCoordinator.manifestPath(projectRoot))).contains(manifest);
        GraphSnapshot snapshot = graphStore.load(IndexingCoordinator.graphSnapshotPath(projectRoot));
        assertThat(snapshot.graphGenerationId()).isEqualTo(manifest.generationId());
        // 055 migration: links() → linkCount() + linksFrom(id)
        assertThat(snapshot.linkCount()).isEqualTo(1);
        Link storedLink = snapshot.linksFrom(link.sourceId()).iterator().next();
        assertThat(storedLink.sourceId()).isEqualTo(link.sourceId());
        assertThat(storedLink.targetId()).isEqualTo(link.targetId());
        assertThat(storedLink.type()).isEqualTo(link.type());
        assertThat(storedLink.fields()).containsEntry(ArchitecturalRole.FIELD, ArchitecturalRole.UNKNOWN);
    }

    @Test
    void pluginFailuresAreIsolatedAndStillWriteManifest() {
        Artifact artifact = artifact("java.class:Survivor", "java.class", "Survivor");
        IndexingCoordinator coordinator = new IndexingCoordinator(new LuceneArtifactSearch(), new GraphSnapshotStore(),
                new IndexingManifestStore(), List.of(
                plugin("partial", List.of(failingArtifactExtractor(), (root, context) -> List.of(artifact)), List.of()),
                plugin("failed", List.of(failingArtifactExtractor()), List.of())));

        IndexingManifest manifest = coordinator.index(projectRoot);

        assertThat(manifest.artifactCount()).isEqualTo(1);
        assertThat(manifest.pluginStatuses()).extracting(PluginStatus::pluginId)
                .containsExactly("partial", "failed");
        assertThat(manifest.pluginStatuses()).extracting(PluginStatus::runStatus)
                .containsExactly(PluginRunStatus.PARTIAL, PluginRunStatus.FAILED);
        assertThat(manifest.pluginStatuses().getFirst().diagnostics())
                .extracting(diagnostic -> diagnostic.code() + ":" + diagnostic.severity())
                .containsExactly("index.extractor_failed:WARN");
        assertThat(manifestStore(projectRoot).load(IndexingCoordinator.manifestPath(projectRoot)).orElseThrow()
                .artifactCount()).isEqualTo(1);
    }

    @Test
    void zeroPluginsProducesInfoDiagnosticAndEmptyIndex() {
        IndexingCoordinator coordinator = new IndexingCoordinator(new LuceneArtifactSearch(), new GraphSnapshotStore(),
                new IndexingManifestStore(), List.of());

        IndexingManifest manifest = coordinator.index(projectRoot);

        assertThat(manifest.artifactCount()).isEqualTo(0);
        assertThat(manifest.kindCounts()).isEmpty();
        // Feature 157 (FR-010): a first index has no fact cache, so the run is a full rebuild reported
        // via the named index.incremental_fallback INFO (reason=no_cache).
        assertThat(manifest.diagnostics()).extracting(diagnostic -> diagnostic.code() + ":" + diagnostic.severity())
                .containsExactly("profile.source_root_fallback:WARN", "index.no_plugins:INFO",
                        "index.incremental_fallback:INFO");
        assertThat(manifest.rootOriginCounts()).isEmpty();
        assertThat(manifest.profileRoots()).isEmpty();
    }

    @Test
    void repeatedIndexingReplacesManifestWithNewGeneration() {
        IndexingManifestStore store = new IndexingManifestStore();
        IndexingCoordinator coordinator = new IndexingCoordinator(new LuceneArtifactSearch(), new GraphSnapshotStore(),
                store, List.of(plugin("java-source",
                List.of((root, context) -> List.of(artifact("java.class:OrderService", "java.class", "OrderService"))),
                List.of())));

        IndexingManifest first = coordinator.index(projectRoot);
        IndexingManifest second = coordinator.index(projectRoot);

        assertThat(second.generationId()).isNotEqualTo(first.generationId());
        assertThat(store.load(IndexingCoordinator.manifestPath(projectRoot))).contains(second);
    }

    @Test
    void concurrentIndexCallReturnsDiagnosticWithoutWaitingForFirstRun() throws Exception {
        CountDownLatch extractorStarted = new CountDownLatch(1);
        CountDownLatch releaseExtractor = new CountDownLatch(1);
        ArtifactExtractor blockingExtractor = (root, context) -> {
            extractorStarted.countDown();
            try {
                releaseExtractor.await();
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(ex);
            }
            return List.of(artifact("java.class:Slow", "java.class", "Slow"));
        };
        IndexingCoordinator coordinator = new IndexingCoordinator(new LuceneArtifactSearch(), new GraphSnapshotStore(),
                new IndexingManifestStore(), List.of(plugin("slow", List.of(blockingExtractor), List.of())));
        FutureTask<IndexingManifest> first = new FutureTask<>(() -> coordinator.index(projectRoot));
        Thread firstThread = new Thread(first);
        firstThread.start();
        assertThat(extractorStarted.await(Duration.ofSeconds(2).toMillis(), java.util.concurrent.TimeUnit.MILLISECONDS))
                .isTrue();

        IndexingManifest second = coordinator.index(projectRoot);
        releaseExtractor.countDown();

        assertThat(second.diagnostics()).extracting(diagnostic -> diagnostic.code() + ":" + diagnostic.severity())
                .containsExactly("index.concurrent_call:ERROR");
        assertThat(second.artifactCount()).isEqualTo(0);
        assertThat(first.get().artifactCount()).isEqualTo(1);
    }

    /**
     * Feature 107 (T006/FR-006): the manifest write site populates the persisted validation-summary fields
     * — {@code linkCount}, {@code linkTypeCounts}, {@code activePlugins}, {@code elapsedMillis} — from the
     * real index run, so {@code index_status} can rebuild the summary from the on-disk manifest alone.
     */
    @Test
    void indexPopulatesPersistedValidationSummaryFieldsOnManifest() {
        Artifact service = artifact("java.class:OrderService", "java.class", "OrderService");
        Artifact bean = artifact("spring.bean:orderService", "spring.bean", "orderService");
        Artifact table = artifact("db.table:orders", "db.table", "ORDERS");
        Link configured = link(bean.id(), service.id(), "configured_as");
        Link reads = link(service.id(), table.id(), "reads");
        IndexingManifestStore store = new IndexingManifestStore();
        IndexingCoordinator coordinator = new IndexingCoordinator(new LuceneArtifactSearch(),
                new GraphSnapshotStore(), store,
                List.of(plugin("spring-beans", List.of((root, context) -> List.of(bean, service, table)),
                        List.of(context -> List.of(configured, reads)))));

        IndexingManifest manifest = coordinator.index(projectRoot);

        assertThat(manifest.linkCount()).isEqualTo(2);
        // Feature 112: both links survive into the navigable graph (no drop) ⇒ graph == generated == 2.
        assertThat(manifest.graphLinkCount()).isEqualTo(2);
        assertThat(manifest.linkTypeCounts())
                .containsExactlyInAnyOrderEntriesOf(Map.of("configured_as", 1, "reads", 1));
        assertThat(manifest.activePlugins()).containsExactly("spring-beans");
        assertThat(manifest.elapsedMillis()).isGreaterThanOrEqualTo(0L);
        // The persisted manifest round-trips the new fields identically.
        IndexingManifest loaded = store.load(IndexingCoordinator.manifestPath(projectRoot)).orElseThrow();
        assertThat(loaded.linkCount()).isEqualTo(2);
        assertThat(loaded.graphLinkCount()).isEqualTo(2); // FR-005/FR-009: persisted graph count round-trips
        assertThat(loaded.linkTypeCounts()).isEqualTo(manifest.linkTypeCounts());
        assertThat(loaded.activePlugins()).isEqualTo(manifest.activePlugins());
        assertThat(loaded.elapsedMillis()).isEqualTo(manifest.elapsedMillis());
    }

    private RetrievalPlugin plugin(String id, List<ArtifactExtractor> artifactExtractors, List<LinkExtractor> linkExtractors) {
        return new RetrievalPlugin() {
            @Override
            public PluginDescriptor descriptor() {
                return new PluginDescriptor(id, "0.1.0", List.of(), List.of(), List.of(), List.of(),
                        List.of(), List.of(), List.of(), List.of());
            }

            @Override
            public List<ArtifactExtractor> artifactExtractors() {
                return artifactExtractors;
            }

            @Override
            public List<LinkExtractor> linkExtractors() {
                return linkExtractors;
            }
        };
    }

    private ArtifactExtractor failingArtifactExtractor() {
        return (root, context) -> {
            throw new IllegalStateException("boom");
        };
    }

    private Artifact artifact(String id, String kind, String name) {
        Evidence evidence = new Evidence("test", "src/" + name + ".java", 1, 3, name, "fixture", Confidence.EXACT);
        return new Artifact(id, kind, "orders", name, "com.example." + name, "summary " + name,
                "search " + name, evidence.sourcePath() + ":L1-L3", Map.of(), "test", "fixture-generation",
                List.of(evidence));
    }

    private Link link(String sourceId, String targetId, String type) {
        Evidence evidence = new Evidence("test", "src/link.xml", 4, 4, type, "fixture", Confidence.EXACT);
        return new Link(sourceId + ":" + type + ":" + targetId, sourceId, targetId, type, Confidence.EXACT,
                "test link", Map.of(), "test", "fixture-generation", List.of(evidence));
    }

    private IndexingManifestStore manifestStore(Path ignored) {
        return new IndexingManifestStore();
    }
}
