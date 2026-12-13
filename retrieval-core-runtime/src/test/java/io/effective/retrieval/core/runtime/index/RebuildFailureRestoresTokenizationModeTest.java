package io.effective.retrieval.core.runtime.index;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.plugin.ArtifactExtractor;
import io.effective.retrieval.core.api.plugin.LinkExtractor;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 351 (final review I-A) — the PRODUCTION wiring of the failed-rebuild restore.
 *
 * <p><b>Why this exists separately from the index-lucene test.</b>
 * {@code TokenizationModeRebuildExecutesTest.aFailedRebuildRestoresTheModeItWasServingUnder} proves
 * that {@code restoreServingTokenizationMode} WORKS — but it calls that method by hand, in its own
 * {@code catch} block. It never touches {@code IndexingCoordinator}, and structurally cannot:
 * {@code retrieval-index-lucene} does not depend on {@code retrieval-core-runtime}. So deleting the
 * coordinator's entire {@code catch} block left the whole suite green while restoring exactly the
 * permanent new-mode-analyzers-over-an-old-mode-index state the fix was written for — a falsification
 * step that never fails.
 *
 * <p>The size-pin note for {@code IndexingCoordinator} even claimed that index-lucene test pinned this
 * code. It did not. Both the claim and the gap are closed here.
 *
 * <p>The mechanism: a {@code LuceneArtifactSearch} subclass whose full rebuild throws. The coordinator
 * must adopt the profile's mode, attempt the rebuild, catch, restore the mode it was serving under,
 * and rethrow.
 */
class RebuildFailureRestoresTokenizationModeTest {

    /** A search whose full rebuild always fails, exactly where a corpus-scale OOM would. */
    private static final class FailingRebuildSearch extends LuceneArtifactSearch {
        boolean rebuildAttempted;

        @Override
        public synchronized void indexFullRebuildToWorkspace(Path workspace, List<Artifact> artifacts,
                String generationId) {
            rebuildAttempted = true;
            throw new IllegalStateException("simulated corpus-scale rebuild failure");
        }
    }

    @Test
    void theCoordinatorPutsTheModeBackWhenTheRebuildThrows(@TempDir Path projectRoot) throws Exception {
        Files.writeString(projectRoot.resolve("retrieval-profile.yml"),
                "pluginSettings:\n  search:\n    tokenization: identifier-aware\n");

        FailingRebuildSearch search = new FailingRebuildSearch();
        var modeBefore = search.servedTokenizationModeEnum();
        IndexingCoordinator coordinator = new IndexingCoordinator(search, new GraphSnapshotStore(),
                new IndexingManifestStore(), List.of(plugin()));

        assertThatThrownBy(() -> coordinator.index(projectRoot))
                .as("the rebuild failure must reach the operator, not be swallowed by the restore")
                .isInstanceOf(IndexAttemptFailure.class)
                .hasCauseInstanceOf(IllegalStateException.class)
                .hasRootCauseMessage("simulated corpus-scale rebuild failure");

        assertThat(search.rebuildAttempted)
                .as("the run must actually have reached the rebuild, or this test proves nothing")
                .isTrue();
        assertThat(search.servedTokenizationModeEnum())
                .as("the coordinator must restore the mode it was serving under; without its catch "
                        + "block the instance keeps identifier-aware analyzers permanently")
                .isEqualTo(modeBefore);
    }

    private static RetrievalPlugin plugin() {
        Evidence ev = new Evidence("test-producer", "Test.java", 1, 1, "Widget", "fixture", Confidence.EXACT);
        Artifact widget = new Artifact("java.class:com.acme.Widget", "java.class", "test-module",
                "Widget", "com.acme.Widget", "summary Widget", "Widget com.acme.Widget",
                "Test.java:1", Map.of(), "test-producer", "gen-test", List.of(ev));
        return new RetrievalPlugin() {
            @Override
            public PluginDescriptor descriptor() {
                return new PluginDescriptor("test-plugin", "1.0", List.of(), List.of(),
                        List.of("java.class"), List.of(), List.of(), List.of(), List.of(), List.of());
            }

            @Override
            public List<ArtifactExtractor> artifactExtractors() {
                return List.of((root, ctx) -> List.of(widget));
            }

            @Override
            public List<LinkExtractor> linkExtractors() {
                return List.of(ctx -> List.of());
            }
        };
    }
}
