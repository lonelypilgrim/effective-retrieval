package io.effective.retrieval.core.runtime.service;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.ImpactHop;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.core.runtime.service.RetrievalService.TraverseDirection;
import io.effective.retrieval.core.runtime.service.RetrievalService.TraversePath;
import io.effective.retrieval.core.runtime.service.RetrievalService.TraverseQuery;
import io.effective.retrieval.core.runtime.service.RetrievalService.TraverseResult;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import io.effective.retrieval.graph.snapshot.ImpactTraversalResult;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 287 (AC-019/FR-020/FR-021) — scoped-opt-in symmetry: with {@code includeLexical=false} but an
 * EXPLICIT scope naming a specific {@code lexical.*} type, that named edge IS traversed/impacted, while
 * an UNNAMED {@code lexical.*} type stays excluded. Asserted on BOTH impact and traverse.
 */
class LexicalScopedOptInTest {

    @TempDir
    Path projectRoot;

    private static Artifact artifact(String id, String kind) {
        return new Artifact(id, kind, "m", id, id, "s", "s", "src/x.java", Map.of(), "p", "generation-1",
                List.of(new Evidence("p", "src/x.java", 1, 1, "", "f", Confidence.EXACT)));
    }

    private static Link link(String source, String target, String type, Confidence confidence) {
        Evidence evidence = new Evidence("test", "src/Graph.java", 1, 1, source + " -> " + target,
                "fixture", confidence);
        return new Link(source + "|" + type + "|" + target, source, target, type, confidence, "fixture",
                Map.of(), "test", "generation-1", List.of(evidence));
    }

    @Test
    void impactHonorsAnExplicitlyScopedLexicalTypeButNotAnUnnamedOne() {
        GraphTraversalService traversal = new GraphTraversalService();
        List<Artifact> artifacts = List.of(
                artifact("java.method:Named#m()", "java.method"),
                artifact("java.method:Unnamed#m()", "java.method"),
                artifact("config.property:db.vfs.driver", "config.property"));
        List<Link> links = List.of(
                link("java.method:Named#m()", "config.property:db.vfs.driver",
                        "lexical.resolves_config_key", Confidence.HEURISTIC),
                link("java.method:Unnamed#m()", "config.property:db.vfs.driver",
                        "lexical.binds_class", Confidence.HEURISTIC));
        GraphSnapshot snapshot = new GraphSnapshotStore().build("generation-1", "generation-1",
                artifacts, links);

        ImpactTraversalResult result = traversal.findImpacted(snapshot,
                "config.property:db.vfs.driver", 8, Set.of("lexical.resolves_config_key"), false);

        assertThat(result.hops()).extracting(ImpactHop::artifactId)
                .containsExactly("java.method:Named#m()");
        assertThat(result.hops()).extracting(ImpactHop::artifactId)
                .doesNotContain("java.method:Unnamed#m()");
    }

    @Test
    void traverseHonorsAnExplicitlyScopedLexicalTypeButNotAnUnnamedOne() {
        List<Artifact> artifacts = List.of(
                artifact("java.class:Start", "java.class"),
                artifact("config.property:named", "config.property"),
                artifact("config.property:unnamed", "config.property"));
        List<Link> links = List.of(
                link("java.class:Start", "config.property:named",
                        "lexical.resolves_config_key", Confidence.HEURISTIC),
                link("java.class:Start", "config.property:unnamed",
                        "lexical.binds_class", Confidence.HEURISTIC));

        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        GraphSnapshotStore graphStore = new GraphSnapshotStore();
        IndexingManifestStore manifestStore = new IndexingManifestStore();
        lucene.index(artifacts, "generation-1");
        graphStore.save(IndexingCoordinator.graphSnapshotPath(projectRoot),
                graphStore.build("generation-1", "generation-1", artifacts, links));
        manifestStore.save(IndexingCoordinator.manifestPath(projectRoot),
                new IndexingManifest("generation-1", artifacts.size(), Map.of(), List.of(), List.of(),
                        "2026-07-03T08:00:00Z"));
        RetrievalService service = new RetrievalService(null, lucene, new GraphTraversalService(),
                graphStore, manifestStore, projectRoot);

        TraverseResult result = service.traverse(new TraverseQuery("java.class:Start", null, 8, 10,
                Set.of("lexical.resolves_config_key"), TraverseDirection.FORWARD, false));

        List<String> terminalIds = result.paths().stream()
                .map(p -> p.artifactIds().get(p.artifactIds().size() - 1)).toList();
        assertThat(terminalIds).contains("config.property:named");
        assertThat(terminalIds).doesNotContain("config.property:unnamed");
    }
}
