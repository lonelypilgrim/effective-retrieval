package io.effective.retrieval.core.runtime.index;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.ManualLinkSpec;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.ArtifactExtractor;
import io.effective.retrieval.core.api.plugin.LinkExtractor;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Feature 101 (FR-002): the 3-seam carry-through — loaded specs reach the resolved profile. */
class IndexingCoordinatorManualLinkWiringTest {

    @TempDir
    Path tempDir;

    @Test
    void parsedManualLinkSpecsReachTheResolvedProfile() throws Exception {
        Files.writeString(tempDir.resolve("retrieval-profile.yml"), """
                manualLinks:
                  - from: "a:1"
                    to: "b:2"
                    type: "configures"
                    rationale: "carry-through check"
                """);
        AtomicReference<ProjectProfile> captured = new AtomicReference<>();
        RetrievalPlugin plugin = new RetrievalPlugin() {
            @Override
            public PluginDescriptor descriptor() {
                return new PluginDescriptor("p", "0.1.0", List.of(), List.of(), List.of(),
                        List.of(), List.of(), List.of(), List.of(), List.of());
            }

            @Override
            public List<ArtifactExtractor> artifactExtractors() {
                return List.of((projectRoot, context) -> {
                    captured.set(context.projectProfile());
                    return List.of();
                });
            }

            @Override
            public List<LinkExtractor> linkExtractors() {
                return List.of();
            }
        };
        IndexingCoordinator coordinator = new IndexingCoordinator(new LuceneArtifactSearch(),
                new GraphSnapshotStore(), new IndexingManifestStore(), List.of(plugin));

        coordinator.index(tempDir);

        assertThat(captured.get()).isNotNull();
        assertThat(captured.get().manualLinks())
                .containsExactly(new ManualLinkSpec("a:1", "b:2", "configures", "carry-through check"));
    }
}
