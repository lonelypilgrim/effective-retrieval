package io.effective.retrieval.core.runtime.index;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.Link;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static io.effective.retrieval.core.runtime.index.GenerationFixture.*;
import static org.assertj.core.api.Assertions.assertThat;

class ArtifactRefreshIntegrityTest {
    @TempDir
    Path root;

    @Test
    void failedAlphaRefreshKeepsBothFactsAndRetriesSameBytes() throws Exception {
        try (var fixture = new GenerationFixture(root)) {
            var before = fixture.coordinator.index(root);
            assertThat(fixture.graphIds()).containsExactlyInAnyOrder(A, B);
            byte[] manifest = Files.readAllBytes(IndexingCoordinator.manifestPath(root));
            byte[] cache = Files.readAllBytes(FileFactCache.cachePath(fixture.workspace()));
            var original = fixture.search.getById(A).orElseThrow();
            fixture.editAlpha("editedAlpha");
            fixture.failAlpha = true;

            var failed = fixture.service.indexProject(root);

            assertThat(fixture.graphIds()).as("a failed extractor must leave both facts")
                    .containsExactlyInAnyOrder(A, B);
            assertThat(fixture.search.getById(A)).contains(original);
            assertThat(Files.readAllBytes(IndexingCoordinator.manifestPath(root))).isEqualTo(manifest);
            assertThat(Files.readAllBytes(FileFactCache.cachePath(fixture.workspace()))).isEqualTo(cache);
            assertThat(failed.freshness()).isEqualTo("FAILED");
            assertThat(failed.diagnostics()).filteredOn(d -> d.code().equals("index.artifact_extraction_refused"))
                    .singleElement().satisfies(d -> assertThat(d.details()).containsEntry("pluginId", PLUGIN));

            fixture.failAlpha = false;
            var recovered = fixture.coordinator.index(root);
            assertThat(recovered.generationId()).isNotEqualTo(before.generationId());
            assertThat(fixture.graphIds()).containsExactlyInAnyOrder(A, B);
            assertThat(fixture.search.getById(A).orElseThrow().summary()).contains("editedAlpha");
            assertThat(fixture.graphs.load(IndexingCoordinator.graphSnapshotPath(root)).linksFrom(A))
                    .extracting(Link::id).containsExactly(LINK);
            assertThat(fixture.cache().entries().get(ALPHA).artifactIds()).containsExactly(A);
        }
    }

    @Test
    void sameCountReplacementDoesNotHideArtifactFailure() throws Exception {
        try (var fixture = new GenerationFixture(root)) {
            var before = fixture.coordinator.index(root);
            fixture.editAlpha("editedAlpha");
            fixture.failAlpha = true;
            fixture.replacement = true;

            var failed = fixture.service.indexProject(root);

            assertThat(fixture.graphIds()).as("B/C at the same count cannot replace verified A/B")
                    .containsExactlyInAnyOrder(A, B);
            assertThat(fixture.manifests.load(IndexingCoordinator.manifestPath(root)).orElseThrow().generationId())
                    .isEqualTo(before.generationId());
            assertThat(failed.freshness()).isEqualTo("FAILED");
        }
    }

    @Test
    void firstBuildKeepsSurvivorAndRetriesWithoutAnotherEdit() throws Exception {
        try (var fixture = new GenerationFixture(root)) {
            fixture.failAlpha = true;
            var degraded = fixture.service.indexProject(root);
            assertThat(fixture.graphIds()).containsExactly(B);
            assertThat(degraded.diagnostics()).extracting(Diagnostic::code).contains("index.extractor_failed");

            fixture.failAlpha = false;
            fixture.service.indexProject(root);
            assertThat(fixture.graphIds()).containsExactlyInAnyOrder(A, B);
            assertThat(degraded.freshness()).isNotEqualTo("FRESH");
        }
    }

    @Test
    void forceCannotPublishRecordedArtifactFailure() throws Exception {
        try (var fixture = new GenerationFixture(root)) {
            var prior = fixture.coordinator.index(root);
            fixture.failAlpha = true;
            fixture.editAlpha("editedAlpha");

            var failed = fixture.service.indexProjectForced(root);

            assertThat(fixture.graphIds()).containsExactlyInAnyOrder(A, B);
            assertThat(fixture.search.currentGenerationId()).contains(prior.generationId());
            assertThat(failed.freshness()).isEqualTo("FAILED");
        }
    }

    @Test
    void healthyEmptyOutputCanRemoveFactsForChangedInput() throws Exception {
        try (var fixture = new GenerationFixture(root)) {
            fixture.coordinator.index(root);
            fixture.editAlpha("editedAlpha");
            fixture.emptyAlpha = true;

            var next = fixture.coordinator.index(root);

            assertThat(next.artifactCount()).isEqualTo(1);
            assertThat(fixture.graphIds()).containsExactly(B);
            assertThat(fixture.cache().entries().get(ALPHA).artifactIds()).isEmpty();
        }
    }
}
