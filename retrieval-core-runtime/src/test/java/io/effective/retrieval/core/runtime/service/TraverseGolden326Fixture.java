package io.effective.retrieval.core.runtime.service;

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

/**
 * Feature 326 — the service wirings and graph shapes behind the eleven {@code golden326/} cases.
 *
 * <p>Wiring mirrors production exactly, as {@code RetrievalServiceTraverseTest:361-371} does: a real
 * in-memory Lucene index, a real saved graph snapshot, a real manifest.
 *
 * <h2>The three freshness wirings, and why one of them is subtle</h2>
 *
 * <ul>
 *   <li>{@link #wiredDiffering} — all five collaborators present, so {@code isWired()} is true and
 *       {@code status()} resolves {@code FRESH} from the manifest, while the raw {@code freshness}
 *       field is set to a distinct marker.
 *   <li>{@link #partiallyWiredDiffering} — the discriminating one. {@code manifestStore} and
 *       {@code projectRoot} are present so {@code status()} still takes its manifest branch
 *       but {@code artifactSearch} is null, so {@code isWired()} — which
 *       requires all five collaborators — is <b>false</b>.
 *       <p><b>A fully unwired service would not work here.</b> With {@code manifestStore == null},
 *       {@code status()} falls through to its final return and yields the <em>same</em> {@code freshness}
 *       field the raw read uses — the two vocabularies become identical by construction and an
 *       "always call {@code status().freshness()}" substitution is output-equivalent. The case
 *       would prove nothing. {@code TraverseEnvelopeByteIdentityTest} asserts the values actually
 *       differ before capture so this cannot silently regress.
 *   <li>{@link #staleGeneration} / {@link #notIndexed} — the remaining short-circuit arms.
 * </ul>
 */
final class TraverseGolden326Fixture {

    /** The raw-field marker. Deliberately not a member of the status vocabulary. */
    static final String RAW_FRESHNESS_MARKER = "RAW-FIELD-MARKER";

    static final String CHAIN_HEAD = "java.method:p.Chain#a()";
    static final String CHAIN_TAIL = "java.method:p.Chain#g()";
    static final String HUB = "java.method:p.Hub#hub()";
    static final String ISOLATED = "java.method:p.Lonely#alone()";
    static final String UNION_SUBJECT = "java.method:p.Svc#m()";

    private TraverseGolden326Fixture() {
    }

    // ------------------------------------------------------------------ wirings

    /**
     * Every wiring gets its OWN subdirectory of the shared {@code @TempDir}.
     *
     * <p>They must not share one: {@code status()} resolves the manifest from disk, so a fixture
     * that deliberately writes no manifest still sees one written by a fixture built earlier in the
     * same test method. That is not hypothetical — the first capture run of this corpus produced a
     * {@code traverse-not-indexed} golden reading {@code freshness=FRESH} with six paths, i.e. a
     * successful walk recorded under the name of the NOT_INDEXED short-circuit. It was caught by
     * reading the captured bytes; nothing in the test would have failed.
     */
    private static Path root(Path projectRoot, String name) {
        Path dir = projectRoot.resolve(name);
        try {
            java.nio.file.Files.createDirectories(dir);
        } catch (java.io.IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
        return dir;
    }

    /** Wired and indexed: `status()` reports FRESH; the raw field holds a different value. */
    static RetrievalService wiredDiffering(Path projectRoot) {
        return indexed(root(projectRoot, "wired-differing"), "gen-1", "gen-1")
                .withFreshness(RAW_FRESHNESS_MARKER);
    }

    /**
     * `isWired()` false (null `artifactSearch`) but `status()` still manifest-resolved — the only
     * configuration in which the `:2600` ternary's false branch is observably different from its
     * true branch. See the class javadoc.
     */
    static RetrievalService partiallyWiredDiffering(Path tempRoot) {
        Path projectRoot = root(tempRoot, "partially-wired");
        GraphSnapshotStore graphStore = new GraphSnapshotStore();
        IndexingManifestStore manifestStore = new IndexingManifestStore();
        saveGraph(graphStore, projectRoot, "gen-1");
        saveManifest(manifestStore, projectRoot, "gen-1");
        return new RetrievalService(null, null, new GraphTraversalService(), graphStore,
                manifestStore, projectRoot).withFreshness(RAW_FRESHNESS_MARKER);
    }

    /** Wired, but the Lucene and manifest generations differ, so `status()` reports STALE. */
    static RetrievalService staleGeneration(Path projectRoot) {
        return indexed(root(projectRoot, "stale-generation"), "gen-lucene", "gen-manifest");
    }

    /** Wired, but no manifest was ever written, so `status()` reports NOT_INDEXED. */
    static RetrievalService notIndexed(Path tempRoot) {
        Path projectRoot = root(tempRoot, "not-indexed");
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        GraphSnapshotStore graphStore = new GraphSnapshotStore();
        lucene.index(artifacts(), "gen-1");
        saveGraph(graphStore, projectRoot, "gen-1");
        return new RetrievalService(null, lucene, new GraphTraversalService(), graphStore,
                new IndexingManifestStore(), projectRoot);
    }

    /** The ordinary healthy service every walk case uses. */
    static RetrievalService healthy(Path projectRoot) {
        return indexed(root(projectRoot, "healthy"), "gen-1", "gen-1");
    }

    private static RetrievalService indexed(Path projectRoot, String luceneGen, String manifestGen) {
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        GraphSnapshotStore graphStore = new GraphSnapshotStore();
        IndexingManifestStore manifestStore = new IndexingManifestStore();
        lucene.index(artifacts(), luceneGen);
        saveGraph(graphStore, projectRoot, luceneGen);
        saveManifest(manifestStore, projectRoot, manifestGen);
        return new RetrievalService(null, lucene, new GraphTraversalService(), graphStore,
                manifestStore, projectRoot);
    }

    private static void saveGraph(GraphSnapshotStore store, Path projectRoot, String generation) {
        store.save(IndexingCoordinator.graphSnapshotPath(projectRoot),
                store.build(generation, generation, artifacts(), links()));
    }

    private static void saveManifest(IndexingManifestStore store, Path projectRoot, String generation) {
        store.save(IndexingCoordinator.manifestPath(projectRoot),
                new IndexingManifest(generation, artifacts().size(), Map.of(), List.of(), List.of(),
                        "2026-08-12T00:00:00Z"));
    }

    // ------------------------------------------------------------------ graph

    /**
     * One graph serving every walk case:
     *
     * <ul>
     *   <li>a seven-node {@code Chain#a → … → Chain#g} so a default-depth target walk reaches
     *       (six hops) and per-hop evidence is populated;
     *   <li>a {@code Hub} with 18 direct callees so a discovery walk truncates at the default
     *       {@code maxPaths} of 15;
     *   <li>a {@code Svc#m} / {@code ImplA#m} / {@code ImplB#m} override triangle with one direct
     *       and two override-reached callers, for the REVERSE polymorphic union;
     *   <li>an isolated node with no edges at all, for the empty-plus-{@code whyNot} case.
     * </ul>
     */
    static List<Artifact> artifacts() {
        List<Artifact> out = new ArrayList<>();
        for (char c = 'a'; c <= 'g'; c++) {
            out.add(method("java.method:p.Chain#" + c + "()"));
        }
        out.add(method(HUB));
        for (int i = 0; i < 18; i++) {
            out.add(method("java.method:p.Spoke#s" + i + "()"));
        }
        out.add(method(UNION_SUBJECT));
        out.add(method("java.method:p.ImplA#m()"));
        out.add(method("java.method:p.ImplB#m()"));
        out.add(method("java.method:p.DirectCaller#run()"));
        out.add(method("java.method:p.OverrideCallerA#run()"));
        out.add(method("java.method:p.OverrideCallerB#run()"));
        out.add(method(ISOLATED));
        return List.copyOf(out);
    }

    static List<Link> links() {
        List<Link> out = new ArrayList<>();
        for (char c = 'a'; c < 'g'; c++) {
            out.add(link("java.method:p.Chain#" + c + "()",
                    "java.method:p.Chain#" + (char) (c + 1) + "()", "calls", Confidence.EXACT));
        }
        for (int i = 0; i < 18; i++) {
            out.add(link(HUB, "java.method:p.Spoke#s" + i + "()", "calls", Confidence.EXACT));
        }
        out.add(link("java.method:p.ImplA#m()", UNION_SUBJECT, "overrides", Confidence.EXACT));
        out.add(link("java.method:p.ImplB#m()", UNION_SUBJECT, "overrides", Confidence.EXACT));
        out.add(link("java.method:p.DirectCaller#run()", UNION_SUBJECT, "calls", Confidence.HEURISTIC));
        out.add(link("java.method:p.OverrideCallerA#run()", "java.method:p.ImplA#m()", "calls",
                Confidence.EXACT));
        out.add(link("java.method:p.OverrideCallerB#run()", "java.method:p.ImplB#m()", "calls",
                Confidence.EXACT));
        return List.copyOf(out);
    }

    private static Artifact method(String id) {
        String simple = id.substring(id.indexOf(':') + 1);
        return new Artifact(id, "java.method", "fixture-module", simple, simple,
                "summary " + simple, "search " + simple, "src/" + simple.replace('#', '_') + ".java",
                Map.of(), "test", "gen-1",
                List.of(new Evidence("test", "src/fixture.java", 1, 1, "", "fixture", Confidence.EXACT)));
    }

    private static Link link(String sourceId, String targetId, String type, Confidence confidence) {
        return new Link(sourceId + "|" + type + "|" + targetId, sourceId, targetId, type, confidence,
                "fixture link", Map.of(), "test", "gen-1",
                List.of(new Evidence("test", "src/link.xml", 4, 4, "", "fixture", Confidence.EXACT)));
    }
}
