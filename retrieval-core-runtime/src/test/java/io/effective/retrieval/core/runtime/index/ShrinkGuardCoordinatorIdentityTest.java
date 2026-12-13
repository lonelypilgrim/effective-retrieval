package io.effective.retrieval.core.runtime.index;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.IndexDiagnosticCodes;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.plugin.ArtifactExtractor;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.Test;

/**
 * Feature 337 (T027/T031, SC-002/SC-003/SC-011) — the DURABLE-STATE oracle for the shrink guard.
 *
 * <p>Deliberately separate from {@link GenerationShrinkGuardTest}. That class proves the arithmetic
 * decides "refuse"; this one proves something actually refrained from writing. Asserting the identity
 * of the on-disk generation against a {@code ShrinkAssessment} would be a false green — a guard that
 * computed the right verdict and then published anyway would pass every cell over there.
 *
 * <p>The sabotage is input-level (FR-009): a plugin whose extractor emits fewer artifacts on its second
 * run, with only one source file touched, so the change-set ceiling cannot cover the loss. No
 * production source is reverted — a revert-based "sabotage" is neither reproducible in CI nor
 * distinguishable from a broken build.
 */
class ShrinkGuardCoordinatorIdentityTest {

    /** Emits one artifact per declared name; the second run emits only the first name. */
    private static final class ShrinkingExtractor implements ArtifactExtractor {
        private final AtomicInteger runs = new AtomicInteger();

        @Override
        public List<Artifact> extract(Path root, io.effective.retrieval.core.api.plugin.ExtractionContext context) {
            int run = runs.incrementAndGet();
            List<String> names = run == 1 ? List.of("Alpha", "Beta", "Gamma", "Delta") : List.of("Alpha");
            return names.stream().map(ShrinkGuardCoordinatorIdentityTest::artifact).toList();
        }
    }

    private static Artifact artifact(String name) {
        Evidence evidence = new Evidence("shrink-fixture", "src/" + name + ".java", 1, 2, name,
                "fixture", Confidence.EXACT);
        return new Artifact("java.class:" + name, "java.class", "app", name, "app." + name,
                "summary " + name, name + " search", "src/" + name + ".java:L1-L2", Map.of(),
                "shrink-fixture", "fixture-generation", List.of(evidence));
    }

    private static RetrievalPlugin plugin(ArtifactExtractor extractor) {
        return new RetrievalPlugin() {
            @Override
            public PluginDescriptor descriptor() {
                return new PluginDescriptor("shrink-fixture", "0.1.0", List.of(), List.of(), List.of(),
                        List.of(), List.of(), List.of(), List.of(), List.of());
            }

            @Override
            public List<ArtifactExtractor> artifactExtractors() {
                return List.of(extractor);
            }
        };
    }

    private static IndexingCoordinator coordinator(RetrievalPlugin plugin) {
        return new IndexingCoordinator(new LuceneArtifactSearch(), new GraphSnapshotStore(),
                new IndexingManifestStore(), List.of(plugin));
    }

    private static void writeSources(Path root) throws IOException {
        for (String name : List.of("Alpha", "Beta", "Gamma", "Delta")) {
            Files.createDirectories(root.resolve("src"));
            Files.writeString(root.resolve("src").resolve(name + ".java"),
                    "package app; public class " + name + " {}");
        }
    }

    /** Touch one file so the run is not a no-op, but leave the ceiling far below the loss. */
    private static void touchOneSource(Path root) throws IOException {
        Files.writeString(root.resolve("src").resolve("Alpha.java"),
                "package app; public class Alpha { int x; }");
    }

    /** Delete the persisted fact cache, leaving the manifest and index intact. */
    private static void deleteFactCache(Path root) throws IOException {
        Files.deleteIfExists(FileFactCache.cachePath(IndexingCoordinator.workspacePath(root)));
    }

    private record OnDiskState(String manifestGeneration, String snapshotGeneration,
            String luceneGeneration) {}

    private static OnDiskState readState(Path root) {
        IndexingManifest manifest =
                new IndexingManifestStore().load(IndexingCoordinator.manifestPath(root)).orElseThrow();
        String snapshotGeneration = new GraphSnapshotStore()
                .load(IndexingCoordinator.graphSnapshotPath(root)).graphGenerationId();
        // SC-002 requires the LUCENE generation too, not just manifest + snapshot: the refusal claim is
        // that NOTHING durable moved, and Lucene is the first thing commitToLucene would have written.
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        lucene.load(IndexingCoordinator.workspacePath(root));
        String luceneGeneration = lucene.currentGenerationId().orElse(null);
        return new OnDiskState(manifest.generationId(), snapshotGeneration, luceneGeneration);
    }

    @Test
    void anUnaccountedShrinkLeavesTheOnDiskGenerationByteIdentical(@TempDir Path root) throws IOException {
        writeSources(root);
        IndexingCoordinator coordinator = coordinator(plugin(new ShrinkingExtractor()));
        coordinator.index(root);
        OnDiskState before = readState(root);
        touchOneSource(root);

        IndexingManifest result = coordinator.index(root);

        // SC-002: the refusal is real, not merely computed. Nothing on disk moved.
        OnDiskState after = readState(root);
        assertThat(after.manifestGeneration()).isEqualTo(before.manifestGeneration());
        assertThat(after.snapshotGeneration()).isEqualTo(before.snapshotGeneration());
        assertThat(after.luceneGeneration()).isEqualTo(before.luceneGeneration());
        assertThat(result.diagnostics()).extracting(Diagnostic::code)
                .contains(IndexDiagnosticCodes.SHRINK_REFUSED);
        // The prior generation is what is still being served, so that is what the result reports.
        assertThat(result.generationId()).isEqualTo(before.manifestGeneration());
    }

    @Test
    void theRefusalDiagnosticNamesTheRealNumbers(@TempDir Path root) throws IOException {
        writeSources(root);
        IndexingCoordinator coordinator = coordinator(plugin(new ShrinkingExtractor()));
        IndexingManifest first = coordinator.index(root);
        touchOneSource(root);

        IndexingManifest result = coordinator.index(root);

        Diagnostic refusal = result.diagnostics().stream()
                .filter(d -> IndexDiagnosticCodes.SHRINK_REFUSED.equals(d.code()))
                .findFirst().orElseThrow();
        assertThat(refusal.details())
                .containsEntry(IndexDiagnosticCodes.SHRINK_DETAIL_PRIOR_COUNT, first.artifactCount())
                .containsEntry(IndexDiagnosticCodes.SHRINK_DETAIL_NEW_COUNT, 1)
                .containsEntry(IndexDiagnosticCodes.SHRINK_DETAIL_PRIOR_GENERATION, first.generationId());
    }

    @Test
    void forcePublishesTheSmallerGenerationAndSaysSo(@TempDir Path root) throws IOException {
        // SC-003.
        writeSources(root);
        IndexingCoordinator coordinator = coordinator(plugin(new ShrinkingExtractor()));
        coordinator.index(root);
        OnDiskState before = readState(root);
        touchOneSource(root);

        IndexingManifest result = coordinator.index(root, true);

        assertThat(result.generationId()).isNotEqualTo(before.manifestGeneration());
        assertThat(readState(root).manifestGeneration()).isEqualTo(result.generationId());
        assertThat(result.diagnostics()).extracting(Diagnostic::code)
                .contains(IndexDiagnosticCodes.SHRINK_OVERRIDE)
                .doesNotContain(IndexDiagnosticCodes.SHRINK_REFUSED);
    }

    @Test
    void refusalIsIdempotentAndNeverRequiresForceToRecover(@TempDir Path root) throws IOException {
        // SC-011. Because the refusal precedes every durable write, a retry against an unchanged tree
        // simply refuses again — it does not accumulate state, and it does not wedge the project into
        // needing --force to escape.
        writeSources(root);
        IndexingCoordinator coordinator = coordinator(plugin(new ShrinkingExtractor()));
        coordinator.index(root);
        OnDiskState before = readState(root);
        touchOneSource(root);

        IndexingManifest first = coordinator.index(root);
        IndexingManifest second = coordinator.index(root);

        assertThat(first.diagnostics()).extracting(Diagnostic::code)
                .contains(IndexDiagnosticCodes.SHRINK_REFUSED);
        assertThat(second.diagnostics()).extracting(Diagnostic::code)
                .contains(IndexDiagnosticCodes.SHRINK_REFUSED);
        OnDiskState after = readState(root);
        assertThat(after).isEqualTo(before);
    }

    @Test
    void aCorruptPriorManifestDoesNotBlockReIndexing(@TempDir Path root) throws IOException {
        // Regression, found by the full suite rather than by design: the guard is the first thing on the
        // publish path ever to LOAD the prior manifest, so a corrupt one used to be harmless and started
        // throwing straight out of index(). Treated as "no prior" — without a baseline no loss can be
        // computed, and refusing here would block re-indexing at exactly the moment a corrupt manifest
        // makes re-indexing the remedy.
        writeSources(root);
        IndexingCoordinator coordinator =
                coordinator(plugin((r, context) -> List.of(artifact("Alpha"))));
        Files.createDirectories(IndexingCoordinator.manifestPath(root).getParent());
        Files.writeString(IndexingCoordinator.manifestPath(root), "{\"not\":\"a manifest\"}");

        IndexingManifest result = coordinator.index(root);

        assertThat(result.artifactCount()).isEqualTo(1);
        assertThat(result.diagnostics()).extracting(Diagnostic::code)
                .doesNotContain(IndexDiagnosticCodes.SHRINK_REFUSED);
    }

    @Test
    void aMissingFactCacheDoesNotAccountForTheLoss(@TempDir Path root) throws IOException {
        // The diff gate's Critical, pinned. The first implementation computed profileInputsChanged as
        // `cache.map(...).orElse(true)`, so an ABSENT fact-cache header was read as "the profile
        // changed" and every loss was accounted — silently disabling the entire shrink guard on the
        // common recovery path where the manifest survives but the cache does not.
        //
        // A missing cache is "no baseline", which is FR-005 case 6 (unattributable ⇒ unaccounted), the
        // exact opposite. Silence is not permission.
        writeSources(root);
        IndexingCoordinator coordinator = coordinator(plugin(new ShrinkingExtractor()));
        coordinator.index(root);
        OnDiskState before = readState(root);
        touchOneSource(root);
        deleteFactCache(root);

        IndexingManifest result = coordinator.index(root);

        assertThat(result.diagnostics()).extracting(Diagnostic::code)
                .as("a missing fact cache must never account for a loss")
                .contains(IndexDiagnosticCodes.SHRINK_REFUSED);
        assertThat(readState(root)).isEqualTo(before);
    }

    @Test
    void aHealthyReIndexPublishesNormally(@TempDir Path root) throws IOException {
        // The control: without the shrinking sabotage the guard is invisible. A guard that refused
        // ordinary re-indexes would pass every cell above and break the product.
        writeSources(root);
        IndexingCoordinator coordinator =
                coordinator(plugin((r, context) -> List.of(artifact("Alpha"), artifact("Beta"))));
        coordinator.index(root);
        OnDiskState before = readState(root);
        touchOneSource(root);

        IndexingManifest result = coordinator.index(root);

        assertThat(result.diagnostics()).extracting(Diagnostic::code)
                .doesNotContain(IndexDiagnosticCodes.SHRINK_REFUSED, IndexDiagnosticCodes.SHRINK_OVERRIDE);
        assertThat(readState(root).manifestGeneration()).isNotEqualTo(before.manifestGeneration());
    }
}
