package io.effective.retrieval.core.runtime.cluster;

import io.effective.retrieval.cluster.core.ClusterStateStore;
import io.effective.retrieval.core.api.model.Diagnostic;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

/** Optional cluster storage errors must not abort an otherwise complete core generation. */
class ClusterPublicationOutcomeTest {
    @Test
    void candidateStorageFailurePublishesCoreAndPersistsTheExactWarning(@TempDir Path root) throws Exception {
        try (var fixture = new ClusterRuntimeFixture(root, true)) {
            var first = fixture.index();
            var prior = fixture.state();
            assertThat(ClusterRuntimeFixture.members(prior)).containsExactlyElementsOf(ClusterRuntimeFixture.P1_MEMBERS);
            fixture.obstruct("cluster-state/slot.tmp");
            var priorBytes = fixture.ownedBytes();
            fixture.edit("P2");

            var changed = fixture.index();

            assertThat(changed.generationId()).isNotEqualTo(first.generationId());
            assertThat(changed.artifactCount()).isEqualTo(4);
            ClusterRuntimeFixture.assertIncremental(changed);
            ClusterRuntimeFixture.assertNotSkipped(changed);
            fixture.assertPublished(changed);
            Diagnostic warning = ClusterRuntimeFixture.warning(changed, "clustering.persist_error");
            assertThat(warning.details()).containsEntry("committed", false).containsEntry("category", "io");
            assertThat(fixture.service.status().diagnostics()).contains(warning);
            assertThat(fixture.ownedBytes()).isEqualTo(priorBytes);
            assertThat(fixture.state().snapshot()).isEqualTo(prior.snapshot());
            assertThat(fixture.state().reference()).isEqualTo(prior.reference());
            assertThat(fixture.state().projectionSignature()).isEqualTo(prior.projectionSignature());
            assertThat(fixture.service.getArtifact("java.class:Dispatch")).isPresent();
        }
    }

    @Test
    void unreadableAuthoritativeHistoryIsPreservedWhileCoreStillAdvances(@TempDir Path root) throws Exception {
        try (var fixture = new ClusterRuntimeFixture(root, true)) {
            fixture.index();
            Files.writeString(fixture.controlPath(), "{broken authoritative control");
            var damagedBytes = fixture.ownedBytes();
            fixture.neutralEdit();

            var result = fixture.index();

            fixture.assertPublished(result);
            ClusterRuntimeFixture.warning(result, "clustering.load_error");
            ClusterRuntimeFixture.assertNotSkipped(result);
            assertThat(result.diagnostics()).extracting(Diagnostic::code)
                    .doesNotContain("clustering.lineage_reset", "clustering.not_indexed");
            assertThat(fixture.ownedBytes()).isEqualTo(damagedBytes);
            assertThat(fixture.state().availability()).isEqualTo(ClusterStateStore.Availability.UNAVAILABLE);
            assertThatCode(() -> fixture.service.getArtifact(ClusterRuntimeFixture.FIRST)).doesNotThrowAnyException();
            assertThat(fixture.service.getArtifact(ClusterRuntimeFixture.FIRST)).isPresent();
        }
    }
}
