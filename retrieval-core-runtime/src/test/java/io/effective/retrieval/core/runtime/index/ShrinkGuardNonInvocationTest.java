package io.effective.retrieval.core.runtime.index;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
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
 * Feature 337 (T028) — the shrink guard does not run on the paths that publish nothing.
 *
 * <p><strong>Why the oracle is an invocation COUNT and not durable state.</strong> On the no-op path
 * the artifact count is unchanged, so the loss is zero and the guard — if wrongly invoked — would
 * simply account, leave every on-disk generation id identical, and emit no refusal. Asserting "nothing
 * was refused" or "the ids did not move" would therefore pass against the exact defect this exclusion
 * contract exists to prevent. That is a vacuous oracle of the kind this repo has shipped before, and it
 * is why {@code IndexingCoordinator} carries a package-private {@code withShrinkGuard} seam at all.
 */
class ShrinkGuardNonInvocationTest {

    /** Counts invocations. The count is the oracle. */
    private static final class CountingGuard extends GenerationShrinkGuard {
        private final AtomicInteger calls = new AtomicInteger();

        @Override
        public ShrinkAssessment assess(IndexingManifest prior, int currentArtifactCount,
                ChangeDetector.ChangeSet changeSet,
                Map<String, FileFactCache.FileFactEntry> cachedEntries,
                List<PluginStatus> currentPluginStatuses, boolean force, boolean profileInputsChanged) {
            calls.incrementAndGet();
            return super.assess(prior, currentArtifactCount, changeSet, cachedEntries,
                    currentPluginStatuses, force, profileInputsChanged);
        }
    }

    private static Artifact artifact(String name) {
        Evidence evidence = new Evidence("noinvoke-fixture", "src/" + name + ".java", 1, 2, name,
                "fixture", Confidence.EXACT);
        return new Artifact("java.class:" + name, "java.class", "app", name, "app." + name,
                "summary " + name, name + " search", "src/" + name + ".java:L1-L2", Map.of(),
                "noinvoke-fixture", "fixture-generation", List.of(evidence));
    }

    private static RetrievalPlugin plugin() {
        ArtifactExtractor extractor = (root, context) -> List.of(artifact("Alpha"), artifact("Beta"));
        return new RetrievalPlugin() {
            @Override
            public PluginDescriptor descriptor() {
                // Declared per-file-safe so an unchanged re-index can actually take the incremental /
                // no-op route. Without it the coordinator conservatively falls back to a full rebuild
                // (index.incremental_fallback) and the no-op path is unreachable — which would make the
                // exclusion cell below silently prove nothing.
                return new PluginDescriptor("noinvoke-fixture", "0.1.0", List.of(), List.of(),
                        List.of("java.class"), List.of(), List.of(), List.of(), List.of(), List.of(),
                        List.of(), List.of(), List.of(),
                        List.of(io.effective.retrieval.core.api.plugin.IncrementalCapabilities.PER_FILE_SAFE),
                        List.of(), List.of(), List.of());
            }

            @Override
            public List<ArtifactExtractor> artifactExtractors() {
                return List.of(extractor);
            }
        };
    }

    private static void writeSources(Path root) throws IOException {
        Files.createDirectories(root.resolve("src"));
        for (String name : List.of("Alpha", "Beta")) {
            Files.writeString(root.resolve("src").resolve(name + ".java"),
                    "package app; public class " + name + " {}");
        }
    }

    @Test
    void aNormalPublishInvokesTheGuardExactlyOnce(@TempDir Path root) throws IOException {
        // The positive control. Without it, a guard that is never invoked at all would pass both
        // exclusion cells below and the whole feature would be inert.
        writeSources(root);
        CountingGuard guard = new CountingGuard();
        IndexingCoordinator coordinator = new IndexingCoordinator(new LuceneArtifactSearch(),
                new GraphSnapshotStore(), new IndexingManifestStore(), List.of(plugin()))
                .withShrinkGuard(guard);

        coordinator.index(root);

        assertThat(guard.calls).hasValue(1);
    }

    @Test
    void theNoOpReIndexPathNeverInvokesTheGuard(@TempDir Path root) throws IOException {
        // A re-index with no file change and an unchanged profile hash returns the prior manifest
        // verbatim and re-saves nothing. Running the guard there would be assessing a generation that
        // is not being published.
        writeSources(root);
        CountingGuard guard = new CountingGuard();
        IndexingCoordinator coordinator = new IndexingCoordinator(new LuceneArtifactSearch(),
                new GraphSnapshotStore(), new IndexingManifestStore(), List.of(plugin()))
                .withShrinkGuard(guard);
        coordinator.index(root);
        int afterFirst = guard.calls.get();

        IndexingManifest second = coordinator.index(root);

        // Precondition: the fixture must actually REACH the no-op path, or this cell proves nothing.
        assertThat(second.diagnostics()).extracting(io.effective.retrieval.core.api.model.Diagnostic::code)
                .as("fixture must reach the no-op route: diagnostics were %s",
                        second.diagnostics().stream()
                                .map(io.effective.retrieval.core.api.model.Diagnostic::code).toList())
                .contains(IndexDiagnosticCodes.INCREMENTAL_NOOP);
        assertThat(guard.calls.get() - afterFirst)
                .as("the no-op path must not assess a generation it is not publishing")
                .isZero();
    }

    @Test
    void theConcurrentCallStubNeverInvokesTheGuard(@TempDir Path root) throws IOException {
        // index.concurrent_call returns a minimal manifest without publishing anything. There is no
        // generation to assess, and the stub's artifactCount of 0 would look like a total wipe.
        writeSources(root);
        CountingGuard guard = new CountingGuard();
        IndexingCoordinator coordinator = new IndexingCoordinator(new LuceneArtifactSearch(),
                new GraphSnapshotStore(), new IndexingManifestStore(), List.of(plugin()))
                .withShrinkGuard(guard);
        coordinator.index(root);
        int afterFirst = guard.calls.get();

        // The stub is produced by the compareAndSet flag on index(): a second call while the first
        // still holds it returns the minimal manifest. Reached here by re-entering from inside an
        // extractor of the same coordinator, which is the only single-threaded way to observe it.
        AtomicInteger nestedArtifactCount = new AtomicInteger(-1);
        IndexingCoordinator[] holder = new IndexingCoordinator[1];
        IndexingCoordinator outer = new IndexingCoordinator(new LuceneArtifactSearch(),
                new GraphSnapshotStore(), new IndexingManifestStore(),
                List.of(new RetrievalPlugin() {
                    @Override
                    public PluginDescriptor descriptor() {
                        return new PluginDescriptor("outer-fixture", "0.1.0", List.of(), List.of(),
                                List.of(), List.of(), List.of(), List.of(), List.of(), List.of());
                    }

                    @Override
                    public List<ArtifactExtractor> artifactExtractors() {
                        return List.of((r, context) -> {
                            IndexingManifest nested = holder[0].index(r);
                            nestedArtifactCount.set(nested.artifactCount());
                            return List.of(artifact("Alpha"), artifact("Beta"));
                        });
                    }
                }))
                .withShrinkGuard(guard);
        holder[0] = outer;

        outer.index(root);

        // The nested call took the concurrent-stub path (artifactCount 0, no publish)...
        assertThat(nestedArtifactCount).hasValue(0);
        // ...and contributed no guard invocation of its own: only the outer publish assessed anything.
        assertThat(guard.calls.get() - afterFirst)
                .as("the concurrent stub publishes nothing, so it must assess nothing")
                .isEqualTo(1);
    }
}
