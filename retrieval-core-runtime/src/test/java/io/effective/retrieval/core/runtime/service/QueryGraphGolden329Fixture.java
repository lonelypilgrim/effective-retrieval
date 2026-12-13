package io.effective.retrieval.core.runtime.service;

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
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Feature 329 — the shared fixture for the {@code golden329/} corpus, the clamp observer and the two
 * construction-capture guards. Follows the index pattern of {@code QueryGraphLexicalExclusionTest}.
 *
 * <h2>Two fixture decisions that are load-bearing, not incidental</h2>
 *
 * <b>The generation id is UUID-shaped.</b> {@code QueryGraphLexicalExclusionTest} uses the literal
 * {@code "generation-1"}, which {@link Canonical329} would leave un-symbolized — so a corpus built on
 * it would never exercise the minted-id rule, and the dual-capture check that is supposed to prove
 * the serializer is relationship-preserving would pass vacuously against a literal serializer too.
 * Every wiring here mints {@code "generation-" + UUID} instead.
 *
 * <p><b>Every wiring gets its OWN subdirectory</b> of the caller's {@code @TempDir}, the lesson
 * {@code TraverseGolden326Fixture} records: {@code status()} resolves the manifest from disk, so a
 * fixture that deliberately writes no manifest still sees one written by a fixture built earlier in
 * the same test method. On feature 326 that produced a golden named for the NOT_INDEXED
 * short-circuit that actually contained a successful six-path walk, and nothing failed.
 */
final class QueryGraphGolden329Fixture {

    static final String START = "java.class:Start";
    static final String CALLEE = "java.class:Callee";
    static final String CONFIG = "config.property:db.vfs.driver";
    static final String ABSENT = "java.class:NoSuchArtifact";

    private QueryGraphGolden329Fixture() {
    }

    /** A fresh minted generation id, the shape {@code IndexingCoordinator} produces. */
    static String mintedGeneration(String seed) {
        // Deterministic per seed so a capture is reproducible within a run, but UUID-SHAPED so
        // Canonical329's minted-id pattern matches it. A literal like "generation-1" would not.
        return "generation-" + java.util.UUID.nameUUIDFromBytes(seed.getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    /** The small graph: START -calls-> CALLEE, START -lexical-> CONFIG. */
    static RetrievalService smallGraph(Path parent, String name) throws IOException {
        List<Artifact> artifacts = List.of(
                artifact(START, "java.class"), artifact(CALLEE, "java.class"),
                artifact(CONFIG, "config.property"));
        List<Link> links = List.of(
                link(START, CALLEE, "calls", Confidence.EXACT),
                link(START, CONFIG, "lexical.resolves_config_key", Confidence.HEURISTIC));
        return index(subdirectory(parent, name), artifacts, links, mintedGeneration(name));
    }

    /**
     * A STAR of {@code leaves} nodes one hop from {@code START} — deliberately not a chain.
     *
     * <p>The {@code limit} clamp case asserts {@code nodes().size() == 1000}. A chain cannot satisfy
     * that: {@code maxDepth} defaults to 3 for a non-positive value, so a chain reaches three nodes
     * and the assertion could never go green. Every leaf here sits at depth 1, so the whole star is
     * inside any in-ceiling depth.
     */
    static RetrievalService star(Path parent, String name, int leaves) throws IOException {
        List<Artifact> artifacts = new ArrayList<>();
        List<Link> links = new ArrayList<>();
        artifacts.add(artifact(START, "java.class"));
        for (int i = 0; i < leaves; i++) {
            String id = "java.class:Leaf" + i;
            artifacts.add(artifact(id, "java.class"));
            links.add(link(START, id, "calls", Confidence.EXACT));
        }
        return index(subdirectory(parent, name), artifacts, links, mintedGeneration(name));
    }

    /** A CHAIN of {@code hops} nodes, for the {@code maxDepth} ceiling case. */
    static RetrievalService chain(Path parent, String name, int hops) throws IOException {
        List<Artifact> artifacts = new ArrayList<>();
        List<Link> links = new ArrayList<>();
        artifacts.add(artifact(START, "java.class"));
        String previous = START;
        for (int i = 0; i < hops; i++) {
            String id = "java.class:Hop" + i;
            artifacts.add(artifact(id, "java.class"));
            links.add(link(previous, id, "calls", Confidence.EXACT));
            previous = id;
        }
        return index(subdirectory(parent, name), artifacts, links, mintedGeneration(name));
    }

    /** A service whose graph snapshot file has been removed after indexing (arm 7). */
    static RetrievalService smallGraphWithoutSnapshot(Path parent, String name) throws IOException {
        Path root = subdirectory(parent, name);
        List<Artifact> artifacts = List.of(artifact(START, "java.class"), artifact(CALLEE, "java.class"));
        List<Link> links = List.of(link(START, CALLEE, "calls", Confidence.EXACT));
        RetrievalService service = index(root, artifacts, links, mintedGeneration(name));
        java.nio.file.Files.delete(IndexingCoordinator.graphSnapshotPath(root));
        return service;
    }

    /** A registry declaring exactly the supplied edge types. */
    static EdgeTypeRegistry registryDeclaring(String... types) {
        List<EdgeTypeDeclaration> declarations = new ArrayList<>();
        for (String type : types) {
            declarations.add(new EdgeTypeDeclaration(type, type + " fixture declaration", "EXACT", 1));
        }
        PluginDescriptor descriptor = new PluginDescriptor("fixture-329", "1", List.of(), List.of(),
                List.of(), List.of(types), List.of(), List.of(), List.of(), List.of(), List.of(),
                List.of(), List.of(), List.of(), List.of(), declarations);
        return EdgeTypeRegistry.build(List.of(descriptor), new SchemaRegistry());
    }

    private static Path subdirectory(Path parent, String name) throws IOException {
        Path root = parent.resolve(name);
        java.nio.file.Files.createDirectories(root);
        return root;
    }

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

    private static RetrievalService index(Path root, List<Artifact> artifacts, List<Link> links,
            String generation) {
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        GraphSnapshotStore graphStore = new GraphSnapshotStore();
        IndexingManifestStore manifestStore = new IndexingManifestStore();
        lucene.index(artifacts, generation);
        graphStore.save(IndexingCoordinator.graphSnapshotPath(root),
                graphStore.build(generation, generation, artifacts, links));
        manifestStore.save(IndexingCoordinator.manifestPath(root),
                new IndexingManifest(generation, artifacts.size(), Map.of(), List.of(), List.of(),
                        "2026-07-03T08:00:00Z"));
        return new RetrievalService(null, lucene, new GraphTraversalService(), graphStore, manifestStore,
                root);
    }
}
