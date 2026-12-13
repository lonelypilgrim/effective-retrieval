package io.effective.retrieval.core.runtime.service;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.io.TempDir;

abstract class GraphIntegrityFixture {
    static final String GENERATION = "graph-integrity";
    static final String ORIGIN = "java.method:origin";
    static final String TARGET = "java.method:target";
    static final String TRACE_CUTOFF = "trace.search_budget_exhausted";
    static final String IMPACT_CUTOFF = "impact.search_budget_exhausted";

    @TempDir
    Path root;
    RetrievalService service;
    CountingSnapshot graph;

    @AfterEach
    void releaseService() {
        if (service != null) {
            service.release();
        }
    }

    void wire(List<Link> links) {
        Set<String> ids = new LinkedHashSet<>();
        for (Link link : links) {
            ids.add(link.sourceId());
            ids.add(link.targetId());
        }
        List<Artifact> artifacts = ids.stream().map(GraphIntegrityFixture::artifact).toList();
        GraphSnapshotStore store = new GraphSnapshotStore();
        GraphSnapshot snapshot = store.build(GENERATION, GENERATION, artifacts, links);
        store.save(IndexingCoordinator.graphSnapshotPath(root), snapshot);
        graph = new CountingSnapshot(snapshot);
        GraphSnapshotStore countingStore = new GraphSnapshotStore() {
            @Override
            public GraphSnapshot load(Path file) {
                return graph;
            }
        };
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        lucene.index(artifacts, GENERATION);
        IndexingManifestStore manifest = new IndexingManifestStore();
        manifest.save(IndexingCoordinator.manifestPath(root), new IndexingManifest(GENERATION, artifacts.size(),
                Map.of(), List.of(), List.of(), "2026-11-09T00:00:00Z"));
        service = new RetrievalService(null, lucene, new GraphTraversalService(), countingStore, manifest, root);
    }

    private static Artifact artifact(String id) {
        String name = id.substring(id.indexOf(':') + 1);
        String source = "src/" + name + ".java";
        return new Artifact(id, "java.method", "fixture", name, id, "Fixture " + name, "", source,
                Map.of(), "fixture", GENERATION, List.of(new Evidence("fixture", source, 1, 1,
                        "", "artifact fixture", Confidence.EXACT)));
    }

    static Link link(String from, String to, String type) {
        return link(from, to, type, Confidence.EXACT);
    }

    static Link link(String from, String to, String type, Confidence confidence) {
        return new Link(from + ":" + type + ":" + to, from, to, type, confidence,
                from.substring(from.indexOf(':') + 1) + " " + type + " " + to.substring(to.indexOf(':') + 1),
                Map.of(), "fixture", GENERATION, List.of(new Evidence("fixture", "src/links.java", 1, 1,
                        "", "link fixture", confidence)));
    }

    static RetrievalService.TraverseQuery query(String target, int depth, int paths, Set<String> scope,
            RetrievalService.TraverseDirection direction) {
        return new RetrievalService.TraverseQuery(ORIGIN, target, depth, paths, scope, direction);
    }

    static RetrievalControls impactControls(int results, Set<String> types) {
        RetrievalControls defaults = RetrievalControls.defaults();
        return new RetrievalControls(defaults.minScore(), results, defaults.maxResponseSize(), defaults.maxHops(),
                3, defaults.bm25MaxCandidates(), defaults.includeLowConfidence(), types, Set.of());
    }

    static final class CountingSnapshot implements GraphSnapshot {
        private final GraphSnapshot snapshot;
        final Map<String, Integer> opens = new HashMap<>();
        int edgeReads;
        int forwardReads;

        private CountingSnapshot(GraphSnapshot snapshot) {
            this.snapshot = snapshot;
        }

        @Override
        public String schemaVersion() {
            return snapshot.schemaVersion();
        }

        @Override
        public String artifactGenerationId() {
            return snapshot.artifactGenerationId();
        }

        @Override
        public String graphGenerationId() {
            return snapshot.graphGenerationId();
        }

        @Override
        public long artifactCount() {
            return snapshot.artifactCount();
        }

        @Override
        public long linkCount() {
            return snapshot.linkCount();
        }

        @Override
        public Optional<Artifact> artifact(String id) {
            return snapshot.artifact(id);
        }

        @Override
        public boolean exists(String id) {
            return snapshot.exists(id);
        }

        @Override
        public Iterable<Artifact> artifacts() {
            return snapshot.artifacts();
        }

        @Override
        public Iterable<String> neighborsOut(String id) {
            return snapshot.neighborsOut(id);
        }

        @Override
        public Iterable<String> neighborsIn(String id) {
            return snapshot.neighborsIn(id);
        }


        @Override
        public Iterable<Link> linksFrom(String id) {
            return count(id, snapshot.linksFrom(id), true);
        }

        @Override
        public Iterable<Link> linksTo(String id) {
            return count(id, snapshot.linksTo(id), false);
        }

        @Override
        public Iterable<Link> linksUnboundedScan() {
            throw new AssertionError("Unexpected unbounded adjacency scan");
        }

        private Iterable<Link> count(String id, Iterable<Link> links, boolean forward) {
            return () -> {
                opens.merge(id, 1, Integer::sum);
                Iterator<Link> iterator = links.iterator();
                return new Iterator<>() {
                    @Override
                    public boolean hasNext() {
                        return iterator.hasNext();
                    }

                    @Override
                    public Link next() {
                        Link link = iterator.next();
                        edgeReads++;
                        if (forward) {
                            forwardReads++;
                        }
                        return link;
                    }
                };
            };
        }
    }
}
