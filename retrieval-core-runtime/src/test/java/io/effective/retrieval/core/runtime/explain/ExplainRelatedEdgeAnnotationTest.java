package io.effective.retrieval.core.runtime.explain;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.EdgeTypeDeclaration;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.core.runtime.schema.EdgeTypeRegistry;
import io.effective.retrieval.core.runtime.schema.SchemaRegistry;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 182 (T010/T011) — the 178 {@code EdgeTypeRegistry} annotation on each hop: a registry-known
 * type carries its {@code description}/{@code confidenceClass}; an unregistered non-{@code manual.} type
 * is a {@code registryMiss} with the RAW type kept; a {@code manual.}-prefixed type is registry-known by
 * contract (not a miss). Built over a real {@code EdgeTypeRegistry}.
 */
class ExplainRelatedEdgeAnnotationTest {
    @TempDir
    Path projectRoot;

    private static EdgeTypeRegistry registry() {
        PluginDescriptor descriptor = new PluginDescriptor("test-plugin", "1", List.of(), List.of(), List.of(),
                List.of("calls"), List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), List.of(),
                List.of(), List.of(),
                List.of(new EdgeTypeDeclaration("calls", "A invokes B", "EXACT", 1)));
        return EdgeTypeRegistry.build(List.of(descriptor), new SchemaRegistry());
    }

    @Test
    void registryKnownHopCarriesDescriptionAndConfidenceClass() {
        Artifact a = artifact("a:1");
        Artifact b = artifact("a:2");
        Link ab = link(a.id(), b.id(), "calls", Confidence.EXACT);
        ProofTrace trace = new ExplainRelatedFormatter(wired(List.of(a, b), List.of(ab)), registry())
                .formatTargetMode(ExplainRelatedRequest.of(a.id(), b.id()));

        ProofHop hop = trace.paths().get(0).hops().get(0);
        assertThat(hop.linkType()).isEqualTo("calls");
        assertThat(hop.registryMiss()).isFalse();
        assertThat(hop.edgeTypeDescription()).isEqualTo("A invokes B");
        assertThat(hop.edgeConfidenceClass()).isEqualTo("EXACT");
    }

    @Test
    void unregisteredNonManualHopIsRegistryMissWithRawTypeKept() {
        Artifact a = artifact("a:1");
        Artifact b = artifact("a:2");
        // "writes" is NOT declared by the test registry.
        Link ab = link(a.id(), b.id(), "writes", Confidence.INFERRED);
        ProofTrace trace = new ExplainRelatedFormatter(wired(List.of(a, b), List.of(ab)), registry())
                .formatTargetMode(ExplainRelatedRequest.of(a.id(), b.id()));

        ProofHop hop = trace.paths().get(0).hops().get(0);
        assertThat(hop.registryMiss()).isTrue();
        assertThat(hop.linkType()).isEqualTo("writes"); // raw type kept, never renamed/dropped
        assertThat(hop.edgeTypeDescription()).isNull();
        assertThat(hop.edgeConfidenceClass()).isNull();
    }

    @Test
    void manualPrefixedHopIsNotARegistryMiss() {
        Artifact a = artifact("a:1");
        Artifact b = artifact("a:2");
        Link ab = link(a.id(), b.id(), "manual.relates_to", Confidence.MANUAL);
        ProofTrace trace = new ExplainRelatedFormatter(wired(List.of(a, b), List.of(ab)), registry())
                .formatTargetMode(ExplainRelatedRequest.of(a.id(), b.id()));

        ProofHop hop = trace.paths().get(0).hops().get(0);
        assertThat(hop.registryMiss()).isFalse();
        assertThat(hop.linkType()).isEqualTo("manual.relates_to");
    }

    private RetrievalService wired(List<Artifact> artifacts, List<Link> links) {
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        GraphSnapshotStore graphStore = new GraphSnapshotStore();
        IndexingManifestStore manifestStore = new IndexingManifestStore();
        lucene.index(artifacts, "gen-1");
        graphStore.save(IndexingCoordinator.graphSnapshotPath(projectRoot),
                graphStore.build("gen-1", "gen-1", artifacts, links));
        manifestStore.save(IndexingCoordinator.manifestPath(projectRoot), new IndexingManifest("gen-1",
                artifacts.size(), Map.of(), List.of(), List.of(), "2026-05-25T00:00:00Z"));
        return new RetrievalService(null, lucene, new GraphTraversalService(), graphStore, manifestStore,
                projectRoot);
    }

    private static Artifact artifact(String id) {
        return new Artifact(id, id.substring(0, id.indexOf(':')), "module", id, id, "summary " + id,
                "search " + id, "src/" + id + ".java", Map.of(), "java-source", "gen-1",
                List.of(new Evidence("java-source", "src/" + id + ".java", 1, 1, "", "fixture", Confidence.EXACT)));
    }

    private static Link link(String from, String to, String type, Confidence conf) {
        return new Link(from + ":" + type + ":" + to, from, to, type, conf, type + " from " + from, Map.of(),
                "java-source", "gen-1",
                List.of(new Evidence("java-source", "src/edge.java", 2, 2, "", type + " edge", conf)));
    }
}
