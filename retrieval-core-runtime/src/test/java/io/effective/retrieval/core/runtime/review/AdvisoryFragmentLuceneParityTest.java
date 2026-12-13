package io.effective.retrieval.core.runtime.review;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.review.ReviewControls;
import io.effective.retrieval.core.api.model.review.ReviewExecution;
import io.effective.retrieval.core.api.model.review.ReviewExecutorConfig;
import io.effective.retrieval.core.api.model.review.ReviewFragment;
import io.effective.retrieval.core.api.model.review.ReviewPacket;
import io.effective.retrieval.core.api.model.review.ReviewTarget;
import io.effective.retrieval.core.api.model.review.TargetKind;
import io.effective.retrieval.core.runtime.coverage.TestCoverageReadModel;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.core.runtime.source.FragmentResult;
import io.effective.retrieval.core.runtime.structure.ArtifactStructureService;
import io.effective.retrieval.core.runtime.structure.StructureProviderRegistry;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 220 (D5): REAL Lucene-index round-trip parity test. This is the only seam that can reproduce the
 * bug, because an in-memory/stub source returns the SAME artifact object for both the snapshot and the
 * Lucene lookup, hiding the divergence the fix targets.
 *
 * <p>The fixture deliberately diverges the two lookups for the same artifactId:
 * <ul>
 *   <li>the on-disk graph snapshot stores a PATH-LESS artifact (null evidence sourcePath, blank
 *       {@code sourceLocation}) — exactly what the live snapshot materializes for a member, so the
 *       pre-fix {@code snapshot::artifact} resolver yields an empty path (the bug);</li>
 *   <li>the real {@link LuceneArtifactSearch} index stores the PATH-BEARING artifact (Feature-127
 *       coordinate fields), so {@code getById} reconstructs a resolvable {@code sourcePath} — the same
 *       lookup {@code get_code_fragment} uses.</li>
 * </ul>
 *
 * <p>Pins: (US1) advisory fragment {@code path}/{@code language} non-empty via the composed Lucene-first
 * lookup; (FR-004/SC-002) {@code path}/{@code lines}/{@code text} byte-equal to what
 * {@link RetrievalService#getCodeFragment} returns for the same artifactId; (root-cause) the snapshot-only
 * lookup over the SAME path-less snapshot resolves nothing → {@code fragments.unresolved}, proving the
 * divergence the fix closes.
 */
class AdvisoryFragmentLuceneParityTest {

    @TempDir
    Path projectRoot;

    private static final String CLASS_ID = "java.class:p.Order";
    private static final String METHOD_ID = "java.method:p.Order#submit";
    private static final String SOURCE_PATH = "api/src/main/java/p/Order.java";
    private static final String GENERATION = "generation-1";

    /** The submit() body spans lines 2-4 in the fixture file. */
    private static final String FILE_BODY =
            "package p;\n"                  // 1
                    + "  void submit() {\n" // 2
                    + "    persist();\n"    // 3
                    + "  }\n"               // 4
                    + "  void persist() {}\n"; // 5

    @Test
    void advisoryFragmentPathMatchesGetCodeFragmentViaRealLuceneIndex() throws IOException {
        write(SOURCE_PATH, FILE_BODY);

        // --- snapshot side: PATH-LESS artifacts (the divergence the live snapshot exhibits) ---
        Artifact classPathless = pathless(CLASS_ID, "Order", "java.class");
        Artifact methodPathless = pathless(METHOD_ID, "submit", "java.method");
        Link declares = declares(CLASS_ID, METHOD_ID);
        GraphSnapshotStore graphStore = new GraphSnapshotStore();
        GraphSnapshot snapshot = graphStore.build(GENERATION, GENERATION,
                List.of(classPathless, methodPathless), List.of(declares));
        graphStore.save(IndexingCoordinator.graphSnapshotPath(projectRoot), snapshot);
        new IndexingManifestStore().save(IndexingCoordinator.manifestPath(projectRoot),
                new IndexingManifest(GENERATION, 2, Map.of(), List.of(), List.of(),
                        "2026-06-14T00:00:00Z"));

        // --- Lucene side: PATH-BEARING artifacts (same ids) indexed into a REAL Lucene index ---
        Artifact classWithPath = withPath(CLASS_ID, "Order", "java.class", 1, 5);
        Artifact methodWithPath = withPath(METHOD_ID, "submit", "java.method", 2, 4);
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        lucene.index(List.of(classWithPath, methodWithPath), GENERATION);

        // The advisory service uses the Lucene-backed lookup (get_code_fragment's lookup); a capturing enabled
        // executor lets the advisory branch run and records the FULL-body list fed to the executor (Feature
        // 232: the returned packet carries only the manifest, so body parity is asserted on the executor input).
        java.util.List<java.util.List<ReviewFragment>> captured = new java.util.ArrayList<>();
        AssembleReviewContextService service = new AssembleReviewContextService(
                new TargetResolver(new ReviewTargetSearchStub()),
                new ReviewContextAssembler(
                        new ArtifactStructureService(new StructureProviderRegistry(List.of())),
                        new TestCoverageReadModel(), new GraphTraversalService()),
                StubReviewExecutor.capturingFragments(captured), enabledConfig(),
                lucene::getById);

        ReviewPacket packet = service.assemble(projectRoot, "code-reviewer",
                List.of(new ReviewTarget(CLASS_ID, TargetKind.ARTIFACT_ID)), List.of(),
                ReviewControls.defaults(), advisory(), null, graphStore);

        // The served fragment (fed to the executor with full body) for submit() carries a non-empty path + lang.
        assertThat(captured).hasSize(1);
        ReviewFragment served = captured.get(0).stream()
                .filter(f -> METHOD_ID.equals(f.mapsTo()))
                .findFirst().orElseThrow();
        assertThat(served.path()).isEqualTo(SOURCE_PATH);
        assertThat(served.language()).isEqualTo("java");
        assertThat(served.lines()).isEqualTo("2-4");
        assertThat(served.text()).isEqualTo("  void submit() {\n    persist();\n  }");
        assertThat(served.fragmentId()).isEqualTo("frag:" + METHOD_ID + ":2-4");

        // The RETURNED packet carries the slim manifest entry (no body) with the same path/lines (FR-001/FR-002).
        assertThat(packet.fragments()).isNull();
        assertThat(packet.fragmentManifest()).isNotNull();
        assertThat(packet.fragmentManifest().entries()).anySatisfy(e -> {
            assertThat(e.mapsTo()).isEqualTo(METHOD_ID);
            assertThat(e.path()).isEqualTo(SOURCE_PATH);
            assertThat(e.lines()).isEqualTo("2-4");
        });

        // FR-004 / SC-002: byte-equal parity with get_code_fragment for the same artifactId (same real
        // Lucene-backed RetrievalService, so getArtifact == lucene::getById).
        RetrievalService served2 = new RetrievalService(null, lucene, new GraphTraversalService(),
                graphStore, new IndexingManifestStore(), projectRoot);
        FragmentResult gcf = served2.getCodeFragment(projectRoot, METHOD_ID, null, 0, Integer.MAX_VALUE);
        assertThat(served.path()).isEqualTo(gcf.path());
        assertThat(served.lines()).isEqualTo(gcf.lineStart() + "-" + gcf.lineEnd());
        assertThat(served.text()).isEqualTo(gcf.content());
    }

    @Test
    void snapshotOnlyLookupOverPathlessSnapshotResolvesNothingProvingDivergence() {
        // Drive the SAME path-less snapshot through the resolver WITHOUT the Lucene lookup. The pre-fix
        // snapshot::artifact lookup yields an empty path → content==null → unresolved (the bug), which is
        // why threading the Lucene lookup is necessary.
        Artifact methodPathless = pathless(METHOD_ID, "submit", "java.method");
        Function<String, Optional<Artifact>> snapshotLookup =
                id -> METHOD_ID.equals(id) ? Optional.of(methodPathless) : Optional.empty();
        Function<String, Optional<FragmentResult>> resolver =
                AssembleReviewContextService.bodyResolver(projectRoot, snapshotLookup);
        assertThat(resolver.apply(METHOD_ID)).isEmpty();
    }

    // ----- helpers -----

    private void write(String relative, String content) throws IOException {
        Path file = projectRoot.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }

    /** A path-less artifact: no usable path in evidence or sourceLocation (snapshot materialization). */
    private static Artifact pathless(String id, String name, String kind) {
        Evidence ev = new Evidence("snapshot", null, null, null, null, "snapshot evidence", Confidence.EXACT);
        return new Artifact(id, kind, "root", name, id.substring(id.indexOf(':') + 1), name + " summary",
                "", "", Map.of(), "snapshot", GENERATION, List.of(ev));
    }

    /** A path-bearing artifact: resolvable coordinates (the Lucene/get_code_fragment lookup). */
    private static Artifact withPath(String id, String name, String kind, int start, int end) {
        Evidence ev = new Evidence("java-source", SOURCE_PATH, start, end, null, "declaration",
                Confidence.EXACT);
        return new Artifact(id, kind, "root", name, id.substring(id.indexOf(':') + 1), name + " summary",
                "", SOURCE_PATH + ":L" + start + "-L" + end, Map.of(), "java-source", GENERATION, List.of(ev));
    }

    private static Link declares(String classId, String methodId) {
        Evidence ev = new Evidence("snapshot", null, null, null, null, "declares", Confidence.EXACT);
        return new Link("declares:" + classId + "->" + methodId, classId, methodId, "declares",
                Confidence.EXACT, "fixture", Map.of(), "snapshot", GENERATION, List.of(ev));
    }

    private static ReviewExecutorConfig enabledConfig() {
        return new ReviewExecutorConfig(true, "http://127.0.0.1:8182/", "stub-model", 0.0, 60, List.of());
    }

    private static ReviewExecution advisory() {
        return new ReviewExecution(ReviewExecution.MODE_ADVISORY, "local", List.of());
    }
}
