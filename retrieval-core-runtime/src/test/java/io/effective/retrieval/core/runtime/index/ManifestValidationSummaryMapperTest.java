package io.effective.retrieval.core.runtime.index;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.GenerationFreshnessState;
import io.effective.retrieval.core.api.model.IndexingValidationSummary;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 107 T004: the manifest→{@code IndexingValidationSummary} mapper rebuilds the summary from a
 * manifest alone with exact field mapping, and degrades gracefully for an older manifest lacking the new
 * persisted fields.
 */
class ManifestValidationSummaryMapperTest {
    private final ManifestValidationSummaryMapper mapper = new ManifestValidationSummaryMapper();

    @Test
    void mapsAllSummaryFieldsExactlyFromManifest() {
        IndexingManifest manifest = new IndexingManifest(
                "generation-G2", 4,
                Map.of("java.class", 3, "db.table", 1),
                List.of(new PluginStatus("java-source", "0.1.0", PluginRunStatus.COMPLETED, 3, 2,
                                List.of(diagnostic("java.unresolved", DiagnosticSeverity.WARN))),
                        new PluginStatus("sql-schema", "0.1.0", PluginRunStatus.PARTIAL, 1, 5, List.of())),
                List.of(diagnostic("java.unresolved", DiagnosticSeverity.WARN),
                        diagnostic("java.unresolved", DiagnosticSeverity.WARN),
                        diagnostic("index.no_plugins", DiagnosticSeverity.INFO)),
                List.of(),
                "2026-06-02T03:00:00Z",
                Map.of("module-a", 4),
                Map.of(),
                7,
                Map.of("reads", 5, "configured_as", 2),
                List.of("java-source", "sql-schema"),
                9_999L,
                5); // Feature 112: persisted graph count (generated 7, graph 5 ⇒ dropped 2)

        IndexingValidationSummary summary = mapper.toSummary(manifest);

        assertThat(summary.generationId()).isEqualTo("generation-G2");
        assertThat(summary.artifactGenerationId()).isEqualTo("generation-G2");
        assertThat(summary.graphGenerationId()).isEqualTo("generation-G2");
        assertThat(summary.freshness()).isEqualTo(GenerationFreshnessState.CURRENT);
        assertThat(summary.elapsedMillis()).isEqualTo(9_999L);
        assertThat(summary.artifactCount()).isEqualTo(4);
        assertThat(summary.artifactKindCounts())
                .containsExactlyInAnyOrderEntriesOf(Map.of("java.class", 3, "db.table", 1));
        assertThat(summary.generatedLinkCount()).isEqualTo(7);
        assertThat(summary.graphLinkCount()).isEqualTo(5);
        assertThat(summary.droppedLinkCount()).isEqualTo(2); // identity: 7 = 5 + 2
        assertThat(summary.linkCountReason()).isEqualTo(IndexingValidationSummary.LINK_COUNT_REASON);
        assertThat(summary.linkTypeCounts())
                .containsExactlyInAnyOrderEntriesOf(Map.of("reads", 5, "configured_as", 2));
        assertThat(summary.activePlugins()).containsExactly("java-source", "sql-schema");
        assertThat(summary.diagnosticCounts())
                .containsExactlyInAnyOrderEntriesOf(Map.of("java.unresolved", 2, "index.no_plugins", 1));
        assertThat(summary.rootOriginCounts()).containsExactlyInAnyOrderEntriesOf(Map.of("module-a", 4));
        assertThat(summary.pluginStatuses()).extracting(IndexingValidationSummary.PluginStatusSummary::pluginId)
                .containsExactly("java-source", "sql-schema");
        assertThat(summary.pluginStatuses().getFirst().runStatus()).isEqualTo("COMPLETED");
        assertThat(summary.pluginStatuses().getFirst().diagnosticCount()).isEqualTo(1);
        assertThat(summary.truncated()).isFalse();
    }

    @Test
    void olderManifestLackingNewFieldsIsDetectedAndDerivesActivePluginsFromStatuses() {
        IndexingManifest older = new IndexingManifest(
                "generation-old", 2,
                Map.of("java.class", 2),
                List.of(new PluginStatus("java-source", "0.1.0", PluginRunStatus.COMPLETED, 2, 0, List.of())),
                List.of(diagnostic("index.no_plugins", DiagnosticSeverity.INFO)),
                "2026-05-01T03:00:00Z");

        assertThat(mapper.lacksPersistedSummary(older)).isTrue();

        IndexingValidationSummary summary = mapper.toSummary(older);
        assertThat(summary.generationId()).isEqualTo("generation-old");
        assertThat(summary.freshness()).isEqualTo(GenerationFreshnessState.CURRENT);
        assertThat(summary.elapsedMillis()).isZero();
        // Feature 112: legacy manifest carries no persisted graph count ⇒ graph/dropped are null
        // (NOT zero), so status degrades to a partial graph count instead of implying "all dropped".
        assertThat(summary.generatedLinkCount()).isZero();
        assertThat(summary.graphLinkCount()).isNull();
        assertThat(summary.droppedLinkCount()).isNull();
        assertThat(summary.linkCountReason()).isNull();
        assertThat(summary.linkTypeCounts()).isEmpty();
        // activePlugins derived from pluginStatuses so the producer is still named (no throw).
        assertThat(summary.activePlugins()).containsExactly("java-source");
        assertThat(summary.diagnosticCounts()).containsExactlyInAnyOrderEntriesOf(Map.of("index.no_plugins", 1));
    }

    @Test
    void manifestWithPersistedSummaryIsNotFlaggedAsOlder() {
        IndexingManifest current = new IndexingManifest(
                "generation-G2", 1,
                Map.of("java.class", 1),
                List.of(new PluginStatus("java-source", "0.1.0", PluginRunStatus.COMPLETED, 1, 1, List.of())),
                List.of(),
                List.of(),
                "2026-06-02T03:00:00Z",
                Map.of(),
                Map.of(),
                1,
                Map.of("reads", 1),
                List.of("java-source"),
                100L);

        assertThat(mapper.lacksPersistedSummary(current)).isFalse();
    }

    private Diagnostic diagnostic(String code, DiagnosticSeverity severity) {
        return new Diagnostic(code, severity, "message", List.of(), null, List.of(),
                "inspect", "generation", "indexing-coordinator");
    }
}
