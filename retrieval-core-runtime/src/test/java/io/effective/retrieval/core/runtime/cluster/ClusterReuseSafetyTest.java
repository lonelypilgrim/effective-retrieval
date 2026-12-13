package io.effective.retrieval.core.runtime.cluster;

import io.effective.retrieval.cluster.core.ClusterStateStore;
import io.effective.retrieval.cluster.core.ClusterPersistence;
import io.effective.retrieval.core.api.model.Diagnostic;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.Comparator;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;

/** Reuse requires the signature of the selected committed cluster state, not the newer fact cache. */
class ClusterReuseSafetyTest {
    @ParameterizedTest(name = "failed P2 retries with projection-neutral edit={0}")
    @ValueSource(booleans = {false, true})
    void failedChangedProjectionIsRetriedInsteadOfReusingOldClusters(boolean neutralEdit,
            @TempDir Path root) throws Exception {
        try (var fixture = new ClusterRuntimeFixture(root, true)) {
            fixture.index();
            var p1 = fixture.state();
            assertThat(p1.projectionSignature()).isNotBlank();
            Path obstruction = fixture.obstruct("cluster-state/slot.tmp");
            fixture.edit("P2");
            var failedClusterRun = fixture.index();
            fixture.assertPublished(failedClusterRun);
            ClusterRuntimeFixture.warning(failedClusterRun, "clustering.persist_error");
            assertThat(fixture.state().reference()).isEqualTo(p1.reference());
            assertThat(ClusterRuntimeFixture.members(fixture.state())).containsExactlyElementsOf(ClusterRuntimeFixture.P1_MEMBERS);
            fixture.removeObstruction(obstruction);
            if (neutralEdit) {
                fixture.neutralEdit();
            }

            var retried = fixture.index();

            assertThat(retried.generationId()).isNotEqualTo(failedClusterRun.generationId());
            if (neutralEdit) {
                ClusterRuntimeFixture.assertIncremental(retried);
            }
            ClusterRuntimeFixture.assertNotSkipped(retried);
            fixture.assertPublished(retried);
            var repaired = fixture.state();
            assertThat(repaired.availability()).isEqualTo(ClusterStateStore.Availability.AVAILABLE);
            assertThat(repaired.reference()).isNotEqualTo(p1.reference());
            assertThat(repaired.snapshot().generationId()).isEqualTo(retried.generationId());
            assertThat(repaired.projectionSignature()).isNotBlank().isNotEqualTo(p1.projectionSignature());
            assertThat(ClusterRuntimeFixture.members(repaired)).containsExactlyElementsOf(ClusterRuntimeFixture.P2_MEMBERS);
            assertThat(retried.diagnostics()).extracting(Diagnostic::code).doesNotContain("clustering.persist_error");
            fixture.assertNextRunIsNoop(retried);
        }
    }

    @ParameterizedTest(name = "same-signature failure retries with neutral edit={0}")
    @ValueSource(booleans = {false, true})
    void sameProjectionFailureRetriesWhileBlockedThenClearsWarningAndConverges(boolean neutralEdit,
            @TempDir Path root) throws Exception {
        try (var fixture = new ClusterRuntimeFixture(root, true)) {
            fixture.index();
            var prior = fixture.state();
            Path obstruction = fixture.obstruct("cluster-state/slot.tmp");
            var priorBytes = fixture.ownedBytes();
            // A forced publication of the SAME graph can fail while the committed signature still
            // matches the cache. The manifest's unresolved persist warning must prevent NOOP/reuse.
            var failed = fixture.forcedIndex();
            ClusterRuntimeFixture.warning(failed, "clustering.persist_error");
            assertThat(fixture.state().projectionSignature()).isEqualTo(prior.projectionSignature());
            if (neutralEdit) {
                fixture.neutralEdit();
            }

            var blockedAgain = fixture.index();

            assertThat(blockedAgain.generationId()).isNotEqualTo(failed.generationId());
            if (neutralEdit) {
                ClusterRuntimeFixture.assertIncremental(blockedAgain);
            }
            ClusterRuntimeFixture.assertNotSkipped(blockedAgain);
            ClusterRuntimeFixture.warning(blockedAgain, "clustering.persist_error");
            fixture.assertPublished(blockedAgain);
            assertThat(fixture.ownedBytes()).isEqualTo(priorBytes);
            assertThat(fixture.state().reference()).isEqualTo(prior.reference());
            fixture.removeObstruction(obstruction);

            var repaired = fixture.index();

            assertThat(repaired.generationId()).isNotEqualTo(blockedAgain.generationId());
            fixture.assertPublished(repaired);
            assertThat(repaired.diagnostics()).extracting(Diagnostic::code).doesNotContain("clustering.persist_error");
            assertThat(fixture.state().reference()).isNotEqualTo(prior.reference());
            assertThat(fixture.state().projectionSignature()).isEqualTo(prior.projectionSignature());
            assertThat(fixture.state().snapshot().generationId()).isEqualTo(repaired.generationId());
            fixture.assertNextRunIsNoop(repaired);
        }
    }

    @Test
    void recoveryFromP2ToP1CannotReuseTheFactCachesP2Signature(@TempDir Path root) throws Exception {
        try (var fixture = new ClusterRuntimeFixture(root, true)) {
            fixture.index();
            var p1 = fixture.state();
            fixture.edit("P2");
            fixture.index();
            var p2 = fixture.state();
            assertThat(p2.projectionSignature()).isNotEqualTo(p1.projectionSignature());
            Files.writeString(fixture.currentSlot(), "{");
            assertThat(fixture.state().availability()).isEqualTo(ClusterStateStore.Availability.RECOVERED);
            assertThat(fixture.state().reference()).isEqualTo(p1.reference());
            fixture.neutralEdit();

            var result = fixture.index();

            ClusterRuntimeFixture.assertIncremental(result);
            ClusterRuntimeFixture.assertNotSkipped(result);
            ClusterRuntimeFixture.warning(result, "clustering.recovered");
            fixture.assertPublished(result);
            var repaired = fixture.state();
            assertThat(repaired.availability()).isEqualTo(ClusterStateStore.Availability.AVAILABLE);
            assertThat(repaired.reference()).isNotEqualTo(p1.reference()).isNotEqualTo(p2.reference());
            assertThat(repaired.snapshot().generationId()).isEqualTo(result.generationId());
            assertThat(repaired.projectionSignature()).isEqualTo(p2.projectionSignature());
            assertThat(ClusterRuntimeFixture.members(repaired)).containsExactlyElementsOf(ClusterRuntimeFixture.P2_MEMBERS);
            assertThat(fixture.control().path("previous").path("publicationId").asText())
                    .isEqualTo(p1.reference().publicationId());
        }
    }

    @Test
    void matchingRecoveredProjectionIsRecomputedAndBecomesNormallyReadable(@TempDir Path root) throws Exception {
        try (var fixture = new ClusterRuntimeFixture(root, true)) {
            fixture.index();
            var first = fixture.state();
            fixture.forcedIndex();
            var second = fixture.state();
            assertThat(second.projectionSignature()).isEqualTo(first.projectionSignature()).isNotBlank();
            Files.writeString(fixture.currentSlot(), "{");
            fixture.neutralEdit();

            var result = fixture.index();

            ClusterRuntimeFixture.assertIncremental(result);
            ClusterRuntimeFixture.assertNotSkipped(result);
            ClusterRuntimeFixture.warning(result, "clustering.recovered");
            fixture.assertPublished(result);
            assertThat(fixture.state().availability()).isEqualTo(ClusterStateStore.Availability.AVAILABLE);
            assertThat(fixture.state().snapshot().generationId()).isEqualTo(result.generationId());
            assertThat(fixture.state().projectionSignature()).isEqualTo(first.projectionSignature());
            assertThat(fixture.state().reference()).isNotEqualTo(first.reference()).isNotEqualTo(second.reference());
            assertThat(ClusterRuntimeFixture.members(fixture.state())).containsExactlyElementsOf(ClusterRuntimeFixture.P1_MEMBERS);
            fixture.assertNextRunIsNoop(result);
        }
    }

    @Test
    void unchangedTreeWithRecoveredStateStillRepairsInsteadOfTakingWholeIndexNoop(@TempDir Path root)
            throws Exception {
        try (var fixture = new ClusterRuntimeFixture(root, true)) {
            fixture.index();
            var latest = fixture.forcedIndex();
            Files.writeString(fixture.currentSlot(), "{");
            assertThat(fixture.state().recovered()).isTrue();

            var repaired = fixture.index();

            assertThat(repaired.generationId()).isNotEqualTo(latest.generationId());
            ClusterRuntimeFixture.warning(repaired, "clustering.recovered");
            fixture.assertPublished(repaired);
            assertThat(fixture.state().availability()).isEqualTo(ClusterStateStore.Availability.AVAILABLE);
            assertThat(fixture.state().snapshot().generationId()).isEqualTo(repaired.generationId());
            fixture.assertNextRunIsNoop(repaired);
        }
    }

    @Test
    void validLegacyPairHasNoCommittedSignatureAndMustBeRecomputed(@TempDir Path root) throws Exception {
        try (var fixture = new ClusterRuntimeFixture(root, true)) {
            var original = fixture.index();
            try (var paths = Files.walk(fixture.stateDirectory())) {
                for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
                    Files.delete(path);
                }
            }
            assertThat(fixture.state().available()).isTrue();
            assertThat(fixture.state().reference()).isNull();
            assertThat(fixture.state().projectionSignature()).isNull();
            fixture.neutralEdit();

            var result = fixture.index();

            ClusterRuntimeFixture.assertIncremental(result);
            ClusterRuntimeFixture.assertNotSkipped(result);
            assertThat(result.generationId()).isNotEqualTo(original.generationId());
            assertThat(fixture.state().reference()).isNotNull();
            assertThat(fixture.state().projectionSignature()).isNotBlank();
            assertThat(fixture.state().snapshot().generationId()).isEqualTo(result.generationId());
            assertThat(ClusterRuntimeFixture.members(fixture.state())).containsExactlyElementsOf(ClusterRuntimeFixture.P1_MEMBERS);
            fixture.assertNextRunIsNoop(result);
        }
    }

    @Test
    void matchingCurrentBehindFailedDisableFenceCannotTakeProjectionReuse(@TempDir Path root) throws Exception {
        try (var fixture = new ClusterRuntimeFixture(root, true)) {
            fixture.index();
            var original = fixture.state();
            byte[] originalSlot = Files.readAllBytes(fixture.currentSlot());
            Path obstruction = fixture.obstruct("cluster-snapshot.json");
            fixture.configure(false);
            ClusterRuntimeFixture.warning(fixture.index(), "clustering.invalidate_error");
            fixture.configure(true);
            ClusterRuntimeFixture.warning(fixture.index(), "clustering.invalidate_error");
            assertThat(fixture.state().pendingInvalidation()).isTrue();
            // This is an enabled-profile cache with P1's signature and intact old committed slots;
            // the next neutral single-file edit reaches the lever-C reuse branch itself.
            assertThat(Files.readAllBytes(fixture.stateDirectory().resolve("slot-" + original.reference().slot() + ".json")))
                    .isEqualTo(originalSlot);
            fixture.removeObstruction(obstruction);
            fixture.neutralEdit();

            var result = fixture.index();

            ClusterRuntimeFixture.assertIncremental(result);
            ClusterRuntimeFixture.assertNotSkipped(result);
            assertThat(result.diagnostics().stream().filter(d -> d.code().equals("clustering.lineage_reset")))
                    .hasSize(1);
            assertThat(fixture.state().availability()).isEqualTo(ClusterStateStore.Availability.AVAILABLE);
            assertThat(fixture.state().projectionSignature()).isEqualTo(original.projectionSignature());
            assertThat(fixture.state().reference()).isNotEqualTo(original.reference());
            assertThat(fixture.state().snapshot().generationId()).isEqualTo(result.generationId());
            assertThat(fixture.control().path("previous").isNull() || fixture.control().path("previous").isMissingNode())
                    .isTrue();
        }
    }

    @Test
    void healthyProjectionReusePreservesExactStateWhileCoreAdvances(@TempDir Path root) throws Exception {
        try (var fixture = new ClusterRuntimeFixture(root, true)) {
            var original = fixture.index();
            var originalBytes = fixture.ownedBytes();
            FileTime sentinel = FileTime.fromMillis(946684800000L);
            Files.setLastModifiedTime(fixture.controlPath(), sentinel);
            fixture.neutralEdit();

            var result = fixture.index();

            ClusterRuntimeFixture.assertIncremental(result);
            assertThat(result.generationId()).isNotEqualTo(original.generationId());
            assertThat(result.diagnostics()).anyMatch(d -> Boolean.TRUE.equals(d.details().get("clusteringSkipped")));
            assertThat(fixture.ownedBytes()).isEqualTo(originalBytes);
            assertThat(Files.getLastModifiedTime(fixture.controlPath())).isEqualTo(sentinel);
            assertThat(fixture.state().snapshot().generationId()).isEqualTo(original.generationId());
            fixture.assertPublished(result);
        }
    }

    @Test
    void healthyNoopProbeLeavesAllHarmlessFixedTempsUntouched(@TempDir Path root) throws Exception {
        try (var fixture = new ClusterRuntimeFixture(root, true)) {
            fixture.index();
            fixture.neutralEdit();
            var healthy = fixture.index();
            ClusterRuntimeFixture.assertIncremental(healthy);
            FileTime sentinel = FileTime.fromMillis(946684800000L);
            var names = java.util.List.of("slot.tmp", "control.tmp", "snapshot-view.tmp", "lineage-view.tmp");
            for (String name : names) {
                Path temporary = fixture.stateDirectory().resolve(name);
                Files.writeString(temporary, "uncommitted harmless leftover: " + name);
                Files.setLastModifiedTime(temporary, sentinel);
            }
            var before = fixture.ownedBytes();

            var unchanged = fixture.index();

            assertThat(unchanged.generationId()).isEqualTo(healthy.generationId());
            assertThat(unchanged.diagnostics()).extracting(Diagnostic::code)
                    .contains("index.incremental_noop").doesNotContain("index.incremental_fallback");
            assertThat(fixture.ownedBytes()).isEqualTo(before);
            for (String name : names) {
                assertThat(Files.getLastModifiedTime(fixture.stateDirectory().resolve(name))).isEqualTo(sentinel);
            }
            assertThat(fixture.state().availability()).isEqualTo(ClusterStateStore.Availability.AVAILABLE);
        }
    }

    @Test
    void unfamiliarStoredSignatureCannotAuthorizeLeverCReuse(@TempDir Path root) throws Exception {
        try (var fixture = new ClusterRuntimeFixture(root, true)) {
            fixture.index();
            var produced = fixture.state();
            assertThat(produced.projectionSignature()).matches("cluster-policy[.]v2:sha256:[0-9a-f]{64}");
            // Storage accepts an opaque nonblank signature for compatibility, while the optimization
            // must require the known producer contract and equality to the expected projection.
            new ClusterPersistence().publish(fixture.workspace(), produced.snapshot(), produced.lineage(),
                    "legacy-opaque-signature");
            var unfamiliar = fixture.state();
            assertThat(unfamiliar.availability()).isEqualTo(ClusterStateStore.Availability.AVAILABLE);
            assertThat(unfamiliar.projectionSignature()).isEqualTo("legacy-opaque-signature");
            fixture.neutralEdit();

            var result = fixture.index();

            ClusterRuntimeFixture.assertIncremental(result);
            ClusterRuntimeFixture.assertNotSkipped(result);
            fixture.assertPublished(result);
            assertThat(fixture.state().reference()).isNotEqualTo(unfamiliar.reference());
            assertThat(fixture.state().snapshot().generationId()).isEqualTo(result.generationId());
            assertThat(fixture.state().projectionSignature()).isEqualTo(produced.projectionSignature());
            assertThat(ClusterRuntimeFixture.members(fixture.state())).containsExactlyElementsOf(ClusterRuntimeFixture.P1_MEMBERS);
            fixture.assertNextRunIsNoop(result);
        }
    }

    @Test
    void healthyUnchangedTreeRetainsTrueNoopAndExactClusterBytes(@TempDir Path root) throws Exception {
        try (var fixture = new ClusterRuntimeFixture(root, true)) {
            var original = fixture.index();
            var originalBytes = fixture.ownedBytes();
            FileTime sentinel = FileTime.fromMillis(946684800000L);
            Files.setLastModifiedTime(fixture.controlPath(), sentinel);

            var unchanged = fixture.index();

            assertThat(unchanged.generationId()).isEqualTo(original.generationId());
            assertThat(fixture.ownedBytes()).isEqualTo(originalBytes);
            assertThat(Files.getLastModifiedTime(fixture.controlPath())).isEqualTo(sentinel);
            assertThat(fixture.state().availability()).isEqualTo(ClusterStateStore.Availability.AVAILABLE);
            assertThat(fixture.state().snapshot().generationId()).isEqualTo(original.generationId());
        }
    }
}
