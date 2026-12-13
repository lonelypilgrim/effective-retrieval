package io.effective.retrieval.core.runtime.cluster;

import io.effective.retrieval.cluster.core.ClusterSnapshotLoadException;
import io.effective.retrieval.cluster.core.ClusterStateStore;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.runtime.index.GenerationPublication;
import io.effective.retrieval.core.runtime.index.IndexAttemptFailure;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** Durable disable intent owns retirement; stale eligible files never become readable behind it. */
class ClusterDisableRecoveryTest {
    @Test
    void pristineDisabledRunsNeverCreateOwnedClusterState(@TempDir Path root) throws Exception {
        try (var fixture = new ClusterRuntimeFixture(root, false)) {
            var first = fixture.index();
            fixture.assertPublished(first);
            assertThat(fixture.ownedBytes()).isEmpty();
            assertThat(fixture.stateDirectory()).doesNotExist();

            var unchanged = fixture.index();
            assertThat(unchanged.generationId()).isEqualTo(first.generationId());
            assertThat(fixture.ownedBytes()).isEmpty();
            fixture.forcedIndex();
            assertThat(fixture.ownedBytes()).isEmpty();
            assertThat(fixture.stateDirectory()).doesNotExist();
        }
    }

    @Test
    void absentProfileAndDefaultDisabledStepKeepHealthyWholeIndexNoop(@TempDir Path root) throws Exception {
        try (var fixture = new ClusterRuntimeFixture(root, false, false)) {
            Files.delete(root.resolve("retrieval-profile.yml"));
            var first = fixture.index();
            fixture.assertPublished(first);
            assertThat(first.artifactCount()).isEqualTo(3);
            assertThat(fixture.ownedBytes()).isEmpty();

            fixture.assertNextRunIsNoop(first);

            assertThat(fixture.stateDirectory()).doesNotExist();
            assertThat(fixture.ownedBytes()).isEmpty();
        }
    }

    @Test
    void retiredDisabledRunsDoNotRewriteTheMarkerEvenOnForcedIndex(@TempDir Path root) throws Exception {
        try (var fixture = new ClusterRuntimeFixture(root, true)) {
            fixture.index();
            fixture.configure(false);
            var disabled = fixture.index();
            fixture.assertPublished(disabled);
            assertThat(fixture.state().availability()).isEqualTo(ClusterStateStore.Availability.ABSENT);
            assertThat(fixture.state().intentionalReset()).isTrue();
            assertThat(fixture.control().path("mode").asText()).isEqualTo("RETIRED");
            assertThat(fixture.ownedBytes().keySet()).containsExactly("cluster-state/", "cluster-state/control.json");
            var retiredBytes = fixture.ownedBytes();
            FileTime sentinel = FileTime.fromMillis(946684800000L);
            Files.setLastModifiedTime(fixture.controlPath(), sentinel);

            var unchanged = fixture.index();
            assertThat(unchanged.generationId()).isEqualTo(disabled.generationId());
            fixture.forcedIndex();

            assertThat(fixture.ownedBytes()).isEqualTo(retiredBytes);
            assertThat(Files.getLastModifiedTime(fixture.controlPath())).isEqualTo(sentinel);
            assertThat(fixture.state().availability()).isEqualTo(ClusterStateStore.Availability.ABSENT);
        }
    }

    @Test
    void fencePublicationFailureDeletesNothingAndFailsCoreGenerationClosed(@TempDir Path root) throws Exception {
        try (var fixture = new ClusterRuntimeFixture(root, true)) {
            var prior = fixture.index();
            var priorState = fixture.state();
            Path manifestPath = IndexingCoordinator.manifestPath(root);
            byte[] manifestBytes = Files.readAllBytes(manifestPath);
            fixture.obstruct("cluster-state/control.tmp");
            var ownedBefore = fixture.ownedBytes();
            fixture.configure(false);

            IndexAttemptFailure failure = assertThrows(IndexAttemptFailure.class, fixture::index);

            assertThat(failure.diagnostic().code()).isEqualTo("index.publication_incomplete");
            assertThat(failure.getCause()).isInstanceOf(ClusterSnapshotLoadException.class);
            var storageFailure = (ClusterSnapshotLoadException) failure.getCause();
            assertThat(storageFailure.operation()).isEqualTo(ClusterSnapshotLoadException.Operation.INVALIDATE);
            assertThat(storageFailure.intentVisible()).isFalse();
            assertThat(storageFailure.intentDurable()).isFalse();
            assertThat(fixture.ownedBytes()).isEqualTo(ownedBefore);
            assertThat(Files.readAllBytes(manifestPath)).isEqualTo(manifestBytes);
            assertThat(fixture.manifests.load(manifestPath).orElseThrow().generationId()).isEqualTo(prior.generationId());
            assertThat(GenerationPublication.inspect(root).incomplete()).isTrue();
            assertThat(fixture.state().snapshot()).isEqualTo(priorState.snapshot());
            assertThat(fixture.state().reference()).isEqualTo(priorState.reference());
        }
    }

    @ParameterizedTest(name = "pending disable retries with projection-neutral edit={0}")
    @ValueSource(booleans = {false, true})
    void durableIntentBlocksReadsAndLaterDisabledRetryRetiresState(boolean neutralEdit,
            @TempDir Path root) throws Exception {
        try (var fixture = new ClusterRuntimeFixture(root, true)) {
            fixture.index();
            fixture.forcedIndex();
            var before = fixture.control();
            Path currentSlot = fixture.currentSlot();
            byte[] currentBytes = Files.readAllBytes(currentSlot);
            Path priorSlot = fixture.stateDirectory().resolve("slot-" + before.path("previous").path("slot").asInt() + ".json");
            byte[] priorBytes = Files.readAllBytes(priorSlot);
            // Damage only the compatibility view. Both authoritative eligible containers remain intact.
            Path obstruction = fixture.obstruct("cluster-snapshot.json");
            fixture.configure(false);

            var disabled = fixture.index();

            fixture.assertPublished(disabled);
            Diagnostic warning = ClusterRuntimeFixture.warning(disabled, "clustering.invalidate_error");
            assertThat(warning.details()).containsEntry("intentVisible", true).containsEntry("intentDurable", true);
            assertThat(fixture.service.status().diagnostics()).contains(warning);
            assertThat(fixture.control().path("mode").asText()).isEqualTo("INVALIDATING");
            assertThat(Files.readAllBytes(currentSlot)).isEqualTo(currentBytes);
            assertThat(Files.readAllBytes(priorSlot)).isEqualTo(priorBytes);
            assertUnavailable(fixture);
            var stillBlocked = fixture.ownedBytes();
            var blockedAgain = disabled;
            for (int attempt = 0; attempt < 2; attempt++) {
                // The source/profile tree is literally unchanged: pending retirement must not
                // disappear behind a whole-index NOOP, even on repeated unsuccessful retries.
                var retry = fixture.index();
                assertThat(retry.generationId()).isNotEqualTo(blockedAgain.generationId());
                ClusterRuntimeFixture.warning(retry, "clustering.invalidate_error");
                fixture.assertPublished(retry);
                assertThat(fixture.ownedBytes()).isEqualTo(stillBlocked);
                assertUnavailable(fixture);
                blockedAgain = retry;
            }
            fixture.removeObstruction(obstruction);
            if (neutralEdit) {
                fixture.neutralEdit();
            }

            var retired = fixture.index();

            assertThat(retired.generationId()).isNotEqualTo(blockedAgain.generationId());
            fixture.assertPublished(retired);
            assertThat(fixture.control().path("mode").asText()).isEqualTo("RETIRED");
            assertThat(fixture.state().availability()).isEqualTo(ClusterStateStore.Availability.ABSENT);
            assertThat(fixture.ownedBytes().keySet()).containsExactly("cluster-state/", "cluster-state/control.json");
            assertThat(retired.diagnostics()).extracting(Diagnostic::code).doesNotContain("clustering.invalidate_error");
            var packet = fixture.service.listClusters(ListClustersRequest.defaults());
            assertThat(packet.diagnostics()).extracting(Diagnostic::code).contains("clustering.not_indexed")
                    .doesNotContain("clustering.load_error", "clustering.recovered");
            fixture.assertNextRunIsNoop(retired);
        }
    }

    @Test
    void enabledRetryAfterFailedDisablePublishesOneDisclosedNewHistory(@TempDir Path root) throws Exception {
        try (var fixture = new ClusterRuntimeFixture(root, true)) {
            fixture.index();
            var original = fixture.state();
            Path obstruction = fixture.obstruct("cluster-snapshot.json");
            fixture.configure(false);
            ClusterRuntimeFixture.warning(fixture.index(), "clustering.invalidate_error");
            fixture.removeObstruction(obstruction);
            fixture.configure(true);

            var enabled = fixture.index();

            fixture.assertPublished(enabled);
            var reset = enabled.diagnostics().stream().filter(d -> d.code().equals("clustering.lineage_reset")).toList();
            assertThat(reset).hasSize(1);
            assertThat(reset.getFirst().severity()).isEqualTo(DiagnosticSeverity.INFO);
            assertThat(reset.getFirst().generationId()).isEqualTo(enabled.generationId());
            assertThat(reset.getFirst().details()).containsEntry("committed", true);
            assertThat(fixture.state().availability()).isEqualTo(ClusterStateStore.Availability.AVAILABLE);
            assertThat(fixture.state().reference()).isNotEqualTo(original.reference());
            assertThat(fixture.state().snapshot().generationId()).isEqualTo(enabled.generationId());
            assertThat(fixture.state().lineage()).extracting(entry -> entry.event()).containsExactly("NEW");
            assertThat(fixture.control().path("previous").isNull() || fixture.control().path("previous").isMissingNode())
                    .isTrue();
            assertThat(fixture.service.listClusters(ListClustersRequest.defaults()).clusters()).hasSize(1);
        }
    }

    @Test
    void failedResetKeepsRetiredAuthorityAndNoFalseResetSuccess(@TempDir Path root) throws Exception {
        try (var fixture = new ClusterRuntimeFixture(root, true)) {
            fixture.index();
            fixture.configure(false);
            fixture.index();
            byte[] retiredControl = Files.readAllBytes(fixture.controlPath());
            Path obstruction = fixture.obstruct("cluster-state/slot.tmp");
            fixture.configure(true);

            var failedReset = fixture.index();

            fixture.assertPublished(failedReset);
            ClusterRuntimeFixture.warning(failedReset, "clustering.persist_error");
            assertThat(failedReset.diagnostics()).extracting(Diagnostic::code).doesNotContain("clustering.lineage_reset");
            assertThat(Files.readAllBytes(fixture.controlPath())).isEqualTo(retiredControl);
            assertThat(fixture.state().availability()).isEqualTo(ClusterStateStore.Availability.ABSENT);
            assertThat(fixture.state().intentionalReset()).isTrue();
            fixture.removeObstruction(obstruction);

            var repaired = fixture.index();

            assertThat(repaired.generationId()).isNotEqualTo(failedReset.generationId());
            fixture.assertPublished(repaired);
            assertThat(repaired.diagnostics().stream().filter(d -> d.code().equals("clustering.lineage_reset")).toList())
                    .hasSize(1);
            assertThat(fixture.state().availability()).isEqualTo(ClusterStateStore.Availability.AVAILABLE);
            assertThat(fixture.state().snapshot().generationId()).isEqualTo(repaired.generationId());
        }
    }

    private static void assertUnavailable(ClusterRuntimeFixture fixture) {
        var fresh = fixture.state();
        assertThat(fresh.availability()).isEqualTo(ClusterStateStore.Availability.UNAVAILABLE);
        assertThat(fresh.pendingInvalidation()).isTrue();
        assertThat(fresh.snapshot()).isNull();
        assertThat(fresh.reference()).isNull();
        var packet = fixture.service.listClusters(ListClustersRequest.defaults());
        assertThat(packet.clusters()).isEmpty();
        assertThat(packet.diagnostics()).extracting(Diagnostic::code).contains("clustering.load_error")
                .doesNotContain("clustering.not_indexed", "clustering.recovered");
    }
}
