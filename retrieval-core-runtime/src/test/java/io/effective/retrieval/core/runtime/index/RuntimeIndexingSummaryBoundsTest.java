package io.effective.retrieval.core.runtime.index;

import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.GenerationFreshnessState;
import io.effective.retrieval.core.api.model.IndexingValidationSummary;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 055 migration (T023): {@code new GraphSnapshot(...)} constructor calls
 * replaced with {@code new GraphSnapshotStore().build(...)} via the Builder-backed
 * store.
 */
class RuntimeIndexingSummaryBoundsTest {
    @Test
    void reportsDeterministicTruncationMetadataAndFollowUpHintsWhenAggregateCollectionsExceedBounds() {
        IndexingManifest manifest = new IndexingManifest("generation-123", 7,
                Map.of("java.class", 3, "spring.bean", 2, "mybatis.statement", 2),
                List.of(
                        new PluginStatus("java-source", "0.1.0", PluginRunStatus.COMPLETED, 3, 1, List.of()),
                        new PluginStatus("spring-beans", "0.1.0", PluginRunStatus.COMPLETED, 2, 1, List.of()),
                        new PluginStatus("mybatis", "0.1.0", PluginRunStatus.COMPLETED, 2, 1, List.of())),
                List.of(), "2026-05-23T00:00:00Z", Map.of("maven-inferred", 3),
                Map.of("java.source", List.of("module-a/src/main/java", "module-b/src/main/java"),
                        "resource.main", List.of("module-c/src/main/resources")));
        // 055 migration: empty snapshot via Builder
        GraphSnapshot snapshot = new GraphSnapshotStore().build("generation-123", "generation-123",
                List.of(), List.of());

        IndexingValidationSummary summary = new RuntimeIndexingSummaryBuilder()
                .build(manifest, snapshot, GenerationFreshnessState.CURRENT, 25, 2);

        assertThat(summary.truncated()).isTrue();
        assertThat(summary.truncation().maxItems()).isEqualTo(2);
        assertThat(summary.truncation().originalItems()).isEqualTo(10);
        assertThat(summary.truncation().returnedItems()).isEqualTo(7);
        assertThat(summary.truncation().omittedItems()).isEqualTo(3);
        assertThat(summary.followUpHints()).containsExactly(
                "Re-run validation summary with a higher maxItems value for more aggregate buckets.",
                "Use index_status to compare artifact and graph freshness.");
        assertThat(summary.artifactKindCounts().keySet()).containsExactly("java.class", "mybatis.statement");
        assertThat(summary.activePlugins()).containsExactly("java-source", "spring-beans");
        assertThat(summary.pluginStatuses()).extracting(IndexingValidationSummary.PluginStatusSummary::pluginId)
                .containsExactly("java-source", "spring-beans");
    }
}
