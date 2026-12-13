package io.effective.retrieval.core.runtime.service;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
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
 * Feature 395 — the ONE corpus and the ONE wiring every packet-prompt test and the golden capture use.
 *
 * <p>Shared deliberately: a golden captured against one corpus and asserted against another is a
 * comparison of two different things that reads as a pass. The corpus is fixed, small and deterministic
 * — 40 methods whose searchable text all matches the probe prompts — and the manifest timestamp is a
 * literal so nothing in the packet's envelope varies with the wall clock.
 */
final class PacketPromptFixtures {

    /** The generation id every fixture artifact, snapshot and manifest carries. */
    static final String GEN = "gen-395";

    private PacketPromptFixtures() {
    }

    /** The fixed 40-method corpus. Every artifact matches "handlePayload" / "widgetronic payload". */
    static List<Artifact> corpus() {
        List<Artifact> artifacts = new ArrayList<>();
        for (int i = 0; i < 40; i++) {
            artifacts.add(artifact("java.method:com.x.Alpha" + i + "#handlePayload()",
                    "handlePayload", "widgetronic frobnicator payload handler " + i));
        }
        return List.copyOf(artifacts);
    }

    /**
     * A production-shaped generation id: {@code generation-<uuid>}, 47 characters, the form real
     * indexes carry (sampled from the pinned benchmark run's manifests).
     *
     * <p>It exists because the refusal packet writes its generation id THREE times — once as
     * {@code generationId} and twice inside {@code snapshotId} — so a size budget verified against the
     * 7-character fixture id would be verified against 120 bytes the shipped refusal actually carries.
     * The goldens keep {@link #GEN}; only the size assertions use this.
     */
    static final String PRODUCTION_SHAPED_GEN = "generation-54f6e68f-c6a7-4efb-9a3e-76114fb80971";

    /** A service with a real Lucene index, a real graph snapshot and a real manifest under {@code root}. */
    static RetrievalService wiredService(Path root, List<Artifact> artifacts) {
        return wiredService(root, artifacts, new LuceneArtifactSearch(), new GraphSnapshotStore());
    }

    /** The same wiring under a caller-chosen generation id. */
    static RetrievalService wiredService(Path root, List<Artifact> artifacts, String generation) {
        return wiredService(root, artifacts, new LuceneArtifactSearch(), new GraphSnapshotStore(),
                generation);
    }

    /**
     * The same wiring, with the two collaborators supplied — so a test can hand in counting subclasses
     * and observe that an over-ceiling prompt touches neither (contract C4).
     */
    static RetrievalService wiredService(Path root, List<Artifact> artifacts,
            LuceneArtifactSearch lucene, GraphSnapshotStore graphStore) {
        return wiredService(root, artifacts, lucene, graphStore, GEN);
    }

    static RetrievalService wiredService(Path root, List<Artifact> artifacts,
            LuceneArtifactSearch lucene, GraphSnapshotStore graphStore, String generation) {
        IndexingManifestStore manifestStore = new IndexingManifestStore();
        lucene.index(artifacts, generation);
        graphStore.save(IndexingCoordinator.graphSnapshotPath(root),
                graphStore.build(generation, generation, artifacts, List.of()));
        manifestStore.save(IndexingCoordinator.manifestPath(root),
                new IndexingManifest(generation, artifacts.size(), Map.of(), List.of(), List.of(),
                        "2026-08-14T00:00:00Z"));
        return new RetrievalService(null, lucene, new GraphTraversalService(), graphStore,
                manifestStore, root);
    }

    /**
     * A service on which the THREE generation ids all differ: Lucene's, the manifest's and the graph
     * snapshot's. It exists because contract C5 pins the ORDER of the two ids inside the refusal's
     * {@code snapshotId}, and on a coherent index — where they are equal — that order is unobservable:
     * a test written only against the shared-generation fixture stays green with the two swapped.
     *
     * <p>Diverging Lucene from the manifest is what makes {@code status()} report two different ids
     * ({@code RetrievalService:588}); diverging the snapshot's graph generation is what makes a SERVED
     * packet report a third. The index is {@code STALE} by construction, which is the state this
     * combination describes and is asserted rather than worked around.
     */
    static RetrievalService staleGenerationService(Path root, List<Artifact> artifacts,
            String luceneGeneration, String manifestGeneration, String graphGeneration) {
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        GraphSnapshotStore graphStore = new GraphSnapshotStore();
        IndexingManifestStore manifestStore = new IndexingManifestStore();
        lucene.index(artifacts, luceneGeneration);
        graphStore.save(IndexingCoordinator.graphSnapshotPath(root),
                graphStore.build(luceneGeneration, graphGeneration, artifacts, List.of()));
        manifestStore.save(IndexingCoordinator.manifestPath(root),
                new IndexingManifest(manifestGeneration, artifacts.size(), Map.of(), List.of(),
                        List.of(), "2026-08-14T00:00:00Z"));
        return new RetrievalService(null, lucene, new GraphTraversalService(), graphStore,
                manifestStore, root);
    }

    /** A service with nothing indexed and nothing bound — the unbound arm of contract C4. */
    static RetrievalService unwiredService(Path root) {
        return new RetrievalService(null, new LuceneArtifactSearch(), new GraphTraversalService(),
                new GraphSnapshotStore(), new IndexingManifestStore(), root);
    }

    /**
     * A realistic paste: a first line, then repeated stack-frame text, cut to an EXACT code-point count.
     *
     * <p>The body is BMP-only, so its code-point count and its {@code String.length()} agree — which is
     * what lets {@link #astralPrompt(int)} isolate the difference between the two units.
     */
    static String prompt(int codePoints) {
        StringBuilder sb = new StringBuilder();
        sb.append("NullPointerException in handlePayload\n");
        while (sb.length() < codePoints) {
            sb.append("at com.x.Alpha7.handlePayload(Alpha7.java:42) widgetronic frobnicator payload\n");
        }
        sb.setLength(codePoints);
        return sb.toString();
    }

    /**
     * A prompt of exactly {@code codePoints} code points built from supplementary-plane characters, so
     * {@code String.length()} is 2x that. U+1D400 MATHEMATICAL BOLD CAPITAL A is outside the BMP and is
     * not a surrogate on its own.
     */
    static String astralPrompt(int codePoints) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < codePoints; i++) {
            sb.appendCodePoint(0x1D400);
        }
        return sb.toString();
    }

    private static Artifact artifact(String id, String name, String searchableText) {
        return new Artifact(id, "java.method", "module", name, id, "summary " + name, searchableText,
                "src/X.java", Map.of(), "java-source", GEN,
                List.of(new Evidence("java-source", "src/X.java", 1, 1, "", "fixture", Confidence.EXACT)));
    }
}
