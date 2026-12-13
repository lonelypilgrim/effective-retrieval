package io.effective.retrieval.core.api.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Feature 203 (T003, US1) — registry contract for the clustering diagnostic codes. Mirrors the
 * feature-200 {@link TestCoverageDiagnosticCodes} convention: a closed {@code clustering.*}
 * vocabulary surfaced through the shared {@link Diagnostic} channel, validated by
 * {@link NamespacedName#requireValid}. {@code clustering.orphans_dropped} is NOT migrated here — it
 * is produced by {@code retrieval-cluster-core}, a different module.
 */
class ClusteringDiagnosticCodesTest {

    @Test
    void canonicalCodesHaveStableStrings() {
        assertThat(ClusteringDiagnosticCodes.NOT_INDEXED).isEqualTo("clustering.not_indexed");
        assertThat(ClusteringDiagnosticCodes.NO_CLUSTERS).isEqualTo("clustering.no_clusters");
        assertThat(ClusteringDiagnosticCodes.LOAD_ERROR).isEqualTo("clustering.load_error");
        assertThat(ClusteringDiagnosticCodes.PERSIST_ERROR).isEqualTo("clustering.persist_error");
        assertThat(ClusteringDiagnosticCodes.CLEANUP_ERROR).isEqualTo("clustering.cleanup_error");
        assertThat(ClusteringDiagnosticCodes.INVALIDATE_ERROR).isEqualTo("clustering.invalidate_error");
        assertThat(ClusteringDiagnosticCodes.HOOK_ERROR).isEqualTo("clustering.hook_error");
        assertThat(ClusteringDiagnosticCodes.RECOVERED).isEqualTo("clustering.recovered");
        assertThat(ClusteringDiagnosticCodes.LINEAGE_RESET).isEqualTo("clustering.lineage_reset");
        assertThat(ClusteringDiagnosticCodes.PRODUCER).isEqualTo("core-runtime");
    }

    @Test
    void allContainsExactlyTheSeventeenClusteringCodes() {
        assertThat(ClusteringDiagnosticCodes.all()).containsExactly(
                "clustering.not_indexed",
                "clustering.no_clusters",
                "clustering.artifact_not_found",
                "clustering.artifact_not_clustered",
                "clustering.cluster_not_found",
                "clustering.truncated",
                "clustering.stale_cursor",
                "clustering.invalid_cursor",
                "clustering.record_note",
                "clustering.duplicate_membership",
                "clustering.load_error",
                "clustering.persist_error",
                "clustering.cleanup_error",
                "clustering.invalidate_error",
                "clustering.hook_error",
                "clustering.recovered",
                "clustering.lineage_reset");
    }

    @Test
    void allOmitsOrphansDroppedWhichLivesInClusterCore() {
        assertThat(ClusteringDiagnosticCodes.all()).hasSize(17);
        assertThat(ClusteringDiagnosticCodes.all()).doesNotContain("clustering.orphans_dropped");
    }

    @Test
    void notIndexedRecommendedActionIsByteExactCanonicalText() {
        assertThat(ClusteringDiagnosticCodes.NOT_INDEXED_RECOMMENDED_ACTION)
                .isEqualTo("Enable clustering via pluginSettings.clustering.enabled=true and reindex.");
    }

    @Test
    void storageRecoveryExplainsAccessRepairAndIntentionalHistoryLoss() {
        assertThat(ClusteringDiagnosticCodes.STORAGE_RECOVERY_RECOMMENDED_ACTION)
                .contains("filesystem access or path obstructions", "back up", "Disable clustering and reindex",
                        "then re-enable and reindex", "discards old cluster lineage",
                        "does not reconstruct lost history")
                .doesNotStartWith("Enable clustering");
    }

    @Test
    void everyCodeIsAValidNamespacedName() {
        for (String code : ClusteringDiagnosticCodes.all()) {
            assertThatCode(() -> NamespacedName.requireValid(code, "clustering code"))
                    .as(code)
                    .doesNotThrowAnyException();
        }
    }

    @Test
    void allIsImmutable() {
        List<String> all = ClusteringDiagnosticCodes.all();
        assertThatCode(() -> all.add("clustering.extra"))
                .isInstanceOf(UnsupportedOperationException.class);
    }
}
