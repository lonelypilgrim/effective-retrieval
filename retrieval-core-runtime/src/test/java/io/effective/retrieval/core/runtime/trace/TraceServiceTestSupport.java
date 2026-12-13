package io.effective.retrieval.core.runtime.trace;

import io.effective.retrieval.core.api.model.EntrypointKindDeclaration;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.core.runtime.trace.fixtures.TraceFixtures;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

/** Feature 169 — index a synthetic {@link TraceFixtures.Fixture} into a real wired RetrievalService. */
final class TraceServiceTestSupport {
    static final String GENERATION = "fixture-generation";

    private TraceServiceTestSupport() {
    }

    static RetrievalService indexed(Path projectRoot, TraceFixtures.Fixture fixture) {
        return wire(projectRoot, fixture, GENERATION, GENERATION);
    }

    /**
     * Wire a service whose manifest/graph generation differs from the Lucene generation, so {@code status()}
     * reports STALE and the trace envelope carries {@code GenerationFreshnessState.STALE} (T-e).
     */
    static RetrievalService indexedStale(Path projectRoot, TraceFixtures.Fixture fixture) {
        return wire(projectRoot, fixture, GENERATION, "stale-other-generation");
    }

    private static RetrievalService wire(Path projectRoot, TraceFixtures.Fixture fixture,
                                         String luceneGeneration, String manifestAndGraphGeneration) {
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        GraphSnapshotStore graphStore = new GraphSnapshotStore();
        IndexingManifestStore manifestStore = new IndexingManifestStore();
        lucene.index(fixture.artifacts(), luceneGeneration);
        graphStore.save(IndexingCoordinator.graphSnapshotPath(projectRoot),
                graphStore.build(manifestAndGraphGeneration, manifestAndGraphGeneration, fixture.artifacts(),
                        fixture.links()));
        manifestStore.save(IndexingCoordinator.manifestPath(projectRoot),
                new IndexingManifest(manifestAndGraphGeneration, fixture.artifacts().size(), Map.of(),
                        List.of(), List.of(), "2026-06-09T08:00:00Z"));
        return new RetrievalService(null, lucene, new GraphTraversalService(), graphStore, manifestStore,
                projectRoot)
                // Feature 249: inject the four existing kinds' registry so the registry-driven read model
                // recognizes them in these direct-construction trace tests (the production owner plugins
                // are not on this unit module's path; this test helper supplies the same declarations the
                // owner plugins contribute, mirroring byte-identical behavior).
                .withEntrypointKindRegistry(EntrypointKindRegistry.build(List.of(fourKindPlugin())));
    }

    /** A synthetic plugin declaring the four existing entrypoint kinds (spring/web/scheduling). */
    private static RetrievalPlugin fourKindPlugin() {
        return new RetrievalPlugin() {
            @Override
            public PluginDescriptor descriptor() {
                return new PluginDescriptor("trace-fixture-entrypoints", "0.1.0", List.of(), List.of(),
                        List.of(), List.of(), List.of(), List.of(), List.of(), List.of());
            }

            @Override
            public List<EntrypointKindDeclaration> entrypointKinds() {
                return List.of(
                        new EntrypointKindDeclaration("spring.endpoint",
                                List.of("spring.endpoint.handled_by")),
                        new EntrypointKindDeclaration("web.mapping",
                                List.of("web.routes_to", "web.handled_by")),
                        new EntrypointKindDeclaration("scheduling.scheduled_method",
                                List.of("scheduling.runs")),
                        new EntrypointKindDeclaration("scheduling.quartz_job", List.of("scheduling.runs")));
            }
        };
    }
}
