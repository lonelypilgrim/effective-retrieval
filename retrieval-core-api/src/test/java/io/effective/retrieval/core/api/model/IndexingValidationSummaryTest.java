package io.effective.retrieval.core.api.model;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class IndexingValidationSummaryTest {
    @Test
    void capturesExactAggregateValidationFieldsAndDefensivelyCopiesCollections() {
        Map<String, Integer> artifactKinds = new LinkedHashMap<>(Map.of("java.class", 2, "mybatis.statement", 1));
        Map<String, Integer> linkTypes = new LinkedHashMap<>(Map.of("calls", 1, "reads", 1));
        Map<String, Integer> diagnostics = new LinkedHashMap<>(Map.of("profile.source_root_inferred", 2));
        List<String> activePlugins = new ArrayList<>(List.of("java-source", "mybatis"));
        List<IndexingValidationSummary.PluginStatusSummary> pluginStatuses = new ArrayList<>(List.of(
                new IndexingValidationSummary.PluginStatusSummary("java-source", "0.1.0", "COMPLETED", 2, 1, 0),
                new IndexingValidationSummary.PluginStatusSummary("mybatis", "0.1.0", "COMPLETED", 1, 1, 0)));
        Map<String, Integer> rootOrigins = new LinkedHashMap<>(Map.of("maven-inferred", 2));
        List<String> followUpHints = new ArrayList<>(List.of("Run index_status to compare freshness."));

        IndexingValidationSummary summary = new IndexingValidationSummary(
                "generation-123",
                "generation-123",
                "generation-123",
                GenerationFreshnessState.CURRENT,
                42,
                activePlugins,
                3,
                artifactKinds,
                2,
                2,
                linkTypes,
                diagnostics,
                pluginStatuses,
                rootOrigins,
                false,
                IndexingValidationSummary.Truncation.none(128),
                followUpHints);

        artifactKinds.clear();
        linkTypes.clear();
        diagnostics.clear();
        activePlugins.clear();
        pluginStatuses.clear();
        rootOrigins.clear();
        followUpHints.clear();

        assertThat(summary.generationId()).isEqualTo("generation-123");
        assertThat(summary.artifactGenerationId()).isEqualTo("generation-123");
        assertThat(summary.graphGenerationId()).isEqualTo("generation-123");
        assertThat(summary.freshness()).isEqualTo(GenerationFreshnessState.CURRENT);
        assertThat(summary.elapsedMillis()).isEqualTo(42);
        assertThat(summary.activePlugins()).containsExactly("java-source", "mybatis");
        assertThat(summary.artifactCount()).isEqualTo(3);
        assertThat(summary.artifactKindCounts()).containsExactlyInAnyOrderEntriesOf(
                Map.of("java.class", 2, "mybatis.statement", 1));
        assertThat(summary.generatedLinkCount()).isEqualTo(2);
        assertThat(summary.graphLinkCount()).isEqualTo(2);
        assertThat(summary.droppedLinkCount()).isZero();
        assertThat(summary.linkCountReason()).isNull(); // no drops ⇒ no reason
        assertThat(summary.linkTypeCounts()).containsExactlyInAnyOrderEntriesOf(Map.of("calls", 1, "reads", 1));
        assertThat(summary.diagnosticCounts()).containsExactlyInAnyOrderEntriesOf(
                Map.of("profile.source_root_inferred", 2));
        assertThat(summary.pluginStatuses()).containsExactly(
                new IndexingValidationSummary.PluginStatusSummary("java-source", "0.1.0", "COMPLETED", 2, 1, 0),
                new IndexingValidationSummary.PluginStatusSummary("mybatis", "0.1.0", "COMPLETED", 1, 1, 0));
        assertThat(summary.rootOriginCounts()).containsExactlyInAnyOrderEntriesOf(Map.of("maven-inferred", 2));
        assertThat(summary.truncated()).isFalse();
        assertThat(summary.truncation().maxItems()).isEqualTo(128);
        assertThat(summary.followUpHints()).containsExactly("Run index_status to compare freshness.");
    }

    @Test
    void rejectsMissingRequiredGenerationAndNegativeCounts() {
        assertThatThrownBy(() -> new IndexingValidationSummary(
                "",
                "generation-123",
                "generation-123",
                GenerationFreshnessState.CURRENT,
                0,
                List.of("java-source"),
                0,
                Map.of(),
                0,
                0,
                Map.of(),
                Map.of(),
                List.of(),
                Map.of(),
                false,
                IndexingValidationSummary.Truncation.none(100),
                List.of("Run index_status.")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("generationId");

        assertThatThrownBy(() -> IndexingValidationSummary.Truncation.bounded(10, 9, 11, "items"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("returned");
    }

    // ---- Feature 112: link-count contract ----

    private static IndexingValidationSummary summaryWith(int generated, Integer graph) {
        return new IndexingValidationSummary("g", "g", "g", GenerationFreshnessState.CURRENT, 0,
                List.of(), 0, Map.of(), generated, graph, Map.of(), Map.of(), List.of(), Map.of(),
                false, IndexingValidationSummary.Truncation.none(100), List.of());
    }

    @Test
    void droppedLinkCountIsDerivedAndIdentityHolds() {
        IndexingValidationSummary summary = summaryWith(100_403, 60_939);
        assertThat(summary.generatedLinkCount()).isEqualTo(100_403);
        assertThat(summary.graphLinkCount()).isEqualTo(60_939);
        assertThat(summary.droppedLinkCount()).isEqualTo(39_464);
        // identity: generated = graph + dropped
        assertThat(summary.graphLinkCount() + summary.droppedLinkCount()).isEqualTo(summary.generatedLinkCount());
        assertThat(summary.linkCountReason()).isEqualTo(IndexingValidationSummary.LINK_COUNT_REASON);
    }

    @Test
    void noDropsYieldsZeroDroppedAndNullReason() {
        IndexingValidationSummary summary = summaryWith(7, 7);
        assertThat(summary.droppedLinkCount()).isZero();
        assertThat(summary.linkCountReason()).isNull();
    }

    @Test
    void allDroppedIsRepresentable() {
        IndexingValidationSummary summary = summaryWith(5, 0);
        assertThat(summary.droppedLinkCount()).isEqualTo(5);
        assertThat(summary.linkCountReason()).isEqualTo(IndexingValidationSummary.LINK_COUNT_REASON);
    }

    @Test
    void legacyManifestGraphCountIsNullAndDroppedIsNull() {
        IndexingValidationSummary summary = summaryWith(42, null);
        assertThat(summary.generatedLinkCount()).isEqualTo(42);
        assertThat(summary.graphLinkCount()).isNull();
        assertThat(summary.droppedLinkCount()).isNull(); // identity not asserted when graph unknown
        assertThat(summary.linkCountReason()).isNull();
    }

    @Test
    void graphExceedingGeneratedIsRejected() {
        assertThatThrownBy(() -> summaryWith(10, 11))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("graphLinkCount");
    }

    @Test
    void negativeGraphCountIsRejected() {
        assertThatThrownBy(() -> summaryWith(10, -1))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("graphLinkCount");
    }
}
