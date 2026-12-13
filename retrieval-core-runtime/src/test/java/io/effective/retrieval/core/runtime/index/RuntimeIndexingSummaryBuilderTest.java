package io.effective.retrieval.core.runtime.index;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.DiagnosticSummary;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GenerationFreshnessState;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.IndexingValidationSummary;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 055 migration (T023): {@code new GraphSnapshot(...)} constructor calls
 * replaced with {@code new GraphSnapshotStore().build(...)} via the Builder-backed
 * store. All tests assert the same observable properties.
 */
class RuntimeIndexingSummaryBuilderTest {
    @Test
    void buildsAggregateSummaryWithoutSourceSnippetsSecretsOrRawGraphDumps() {
        Artifact artifact = artifact("java.class:synthetic.SecretCarrier",
                "src/main/java/synthetic/SecretCarrier.java",
                "PASSWORD=synthetic-secret-token");
        Link link = link(artifact.id(), "db.table:catalog=@missing;schema=@missing;table=u:ORDERS",
                "PRIVATE KEY synthetic material");
        Diagnostic diagnostic = new Diagnostic("profile.source_root_inferred", DiagnosticSeverity.INFO,
                "Synthetic source root inferred", List.of(), "src/main/java/synthetic/SecretCarrier.java",
                artifact.evidence(), "Review inferred roots", "generation-123", "indexing-coordinator",
                Map.of("sourcePath", "src/main/java/synthetic/SecretCarrier.java"));
        // Feature 112: generated link count on the manifest (1) matches the single produced link;
        // the snapshot retains 1 (no drop), so generated == graph == 1.
        IndexingManifest manifest = new IndexingManifest("generation-123", 2, Map.of("java.class", 1, "db.table", 1),
                List.of(new PluginStatus("java-source", "0.1.0", PluginRunStatus.COMPLETED, 2, 1, List.of())),
                List.of(diagnostic), List.of(), "2026-05-23T00:00:00Z", Map.of("maven-inferred", 1),
                Map.of("java.source", List.of("src/main/java")), 1, Map.of("reads", 1),
                List.of("java-source"), 0L);
        // 055 migration: use Builder via GraphSnapshotStore.build()
        // db.table stub: kind must match ID prefix, so cannot use the artifact() helper
        String dbTableId = "db.table:catalog=@missing;schema=@missing;table=u:ORDERS";
        Evidence dbEvidence = new Evidence("java-source", "src/main/java/synthetic/SecretCarrier.java",
                1, 1, "table stub", "fixture", Confidence.EXACT);
        Artifact dbTable = new Artifact(dbTableId, "db.table", "synthetic", "ORDERS", dbTableId,
                "ORDERS table stub", "ORDERS", "src/main/java/synthetic/SecretCarrier.java",
                Map.of(), "java-source", "generation-123", List.of(dbEvidence));
        GraphSnapshot snapshot = new GraphSnapshotStore().build("generation-123", "generation-123",
                List.of(artifact, dbTable), List.of(link));

        IndexingValidationSummary summary = new RuntimeIndexingSummaryBuilder()
                .build(manifest, snapshot, GenerationFreshnessState.CURRENT, 17, 32);

        assertThat(summary.generationId()).isEqualTo("generation-123");
        assertThat(summary.artifactCount()).isEqualTo(2); // artifact + db.table stub
        assertThat(summary.artifactKindCounts()).containsEntry("java.class", 1);
        assertThat(summary.generatedLinkCount()).isEqualTo(1);
        assertThat(summary.graphLinkCount()).isEqualTo(1);
        assertThat(summary.droppedLinkCount()).isZero();
        assertThat(summary.linkTypeCounts()).containsExactlyInAnyOrderEntriesOf(Map.of("reads", 1));
        assertThat(summary.diagnosticCounts()).containsExactlyInAnyOrderEntriesOf(
                Map.of("profile.source_root_inferred", 1));
        assertThat(summary.rootOriginCounts()).containsExactlyInAnyOrderEntriesOf(Map.of("maven-inferred", 1));
        assertThat(summary.activePlugins()).containsExactly("java-source");
        assertThat(summary.pluginStatuses()).containsExactly(
                new IndexingValidationSummary.PluginStatusSummary("java-source", "0.1.0", "COMPLETED", 2, 1, 0));
        assertThat(summary.artifactKindCounts().keySet()).doesNotContain("java.class:synthetic.SecretCarrier");
        assertThat(summary.linkTypeCounts().keySet()).doesNotContain("db.table:catalog=@missing");
        assertThat(summary.diagnosticCounts().keySet()).doesNotContain("synthetic-secret-token", "PRIVATE KEY");
        assertThat(summary.followUpHints()).containsExactly("Use index_status to compare artifact and graph freshness.");
        assertThat(summary.toString())
                .doesNotContain("synthetic-secret-token")
                .doesNotContain("PRIVATE KEY")
                .doesNotContain("SecretCarrier.java:L1-L1")
                .doesNotContain("java.class:synthetic.SecretCarrier")
                .doesNotContain("db.table:catalog=@missing");
    }

    @Test
    void exposesBoundedDiagnosticSummariesWithOmittedFollowUpHint() {
        Artifact artifact = artifact("java.class:synthetic.NoisyCaller",
                "src/main/java/synthetic/NoisyCaller.java", "safe synthetic source");
        IndexingManifest manifest = new IndexingManifest("generation-789", 1, Map.of("java.class", 1),
                List.of(new PluginStatus("java-source", "0.1.0", PluginRunStatus.COMPLETED, 1, 1,
                        List.of(), List.of(new DiagnosticSummary("java.call_resolution_fallback", 10, 90, 100)))),
                List.of(), List.of(
                new DiagnosticSummary("java.call_resolution_fallback", 10, 90, 100),
                new DiagnosticSummary("java.ambiguous_call_reference", 2, 0, 2)),
                "2026-05-23T00:00:00Z", Map.of("maven-inferred", 1), Map.of());
        GraphSnapshot snapshot = new GraphSnapshotStore().build("generation-789", "generation-789",
                List.of(artifact), List.of());

        IndexingValidationSummary summary = new RuntimeIndexingSummaryBuilder()
                .build(manifest, snapshot, GenerationFreshnessState.CURRENT, 23, 1);

        assertThat(summary.diagnosticSummaries()).containsExactly(
                new DiagnosticSummary("java.ambiguous_call_reference", 2, 0, 2));
        assertThat(summary.truncated()).isTrue();
        assertThat(summary.truncation().originalItems()).isEqualTo(6);
        assertThat(summary.truncation().returnedItems()).isEqualTo(5);
        assertThat(summary.followUpHints()).containsExactly(
                "Re-run validation summary with a higher maxItems value for more aggregate buckets.",
                "Use index_status to compare artifact and graph freshness.",
                "Inspect diagnosticSummaries for omitted diagnostic counts before requesting individual diagnostics.");
    }

    @Test
    void mergesDuplicateDiagnosticSummariesBeforeApplyingBounds() {
        Artifact artifact = artifact("java.class:synthetic.MergeCarrier",
                "src/main/java/synthetic/MergeCarrier.java", "safe synthetic source");
        IndexingManifest manifest = new IndexingManifest("generation-merge", 1, Map.of("java.class", 1),
                List.of(new PluginStatus("java-source", "0.1.0", PluginRunStatus.COMPLETED, 1, 0,
                        List.of(), List.of(
                        new DiagnosticSummary("java.call_resolution_fallback", 4, 6, 10),
                        new DiagnosticSummary("java.call_resolution_fallback", 6, 14, 20)))),
                List.of(), List.of(
                new DiagnosticSummary("java.call_resolution_fallback", 4, 6, 10),
                new DiagnosticSummary("java.call_resolution_fallback", 6, 14, 20),
                new DiagnosticSummary("java.ambiguous_call_reference", 2, 0, 2)),
                "2026-05-23T00:00:00Z", Map.of(), Map.of());
        GraphSnapshot snapshot = new GraphSnapshotStore().build("generation-merge", "generation-merge",
                List.of(artifact), List.of());

        IndexingValidationSummary summary = new RuntimeIndexingSummaryBuilder()
                .build(manifest, snapshot, GenerationFreshnessState.CURRENT, 31, 10);

        assertThat(summary.diagnosticSummaries()).containsExactly(
                new DiagnosticSummary("java.ambiguous_call_reference", 2, 0, 2),
                new DiagnosticSummary("java.call_resolution_fallback", 10, 20, 30));
        assertThat(summary.truncated()).isFalse();
        assertThat(summary.followUpHints()).containsExactly(
                "Use index_status to compare artifact and graph freshness.",
                "Inspect diagnosticSummaries for omitted diagnostic counts before requesting individual diagnostics.");
    }

    @Test
    void emitsOmittedDiagnosticHintEvenWhenSummaryIsNotTruncated() {
        Artifact artifact = artifact("java.class:synthetic.HintCarrier",
                "src/main/java/synthetic/HintCarrier.java", "safe synthetic source");
        IndexingManifest manifest = new IndexingManifest("generation-hint", 1, Map.of("java.class", 1),
                List.of(new PluginStatus("java-source", "0.1.0", PluginRunStatus.COMPLETED, 1, 0,
                        List.of(), List.of(new DiagnosticSummary("java.call_resolution_fallback", 10, 1, 11)))),
                List.of(), List.of(new DiagnosticSummary("java.call_resolution_fallback", 10, 1, 11)),
                "2026-05-23T00:00:00Z", Map.of(), Map.of());
        GraphSnapshot snapshot = new GraphSnapshotStore().build("generation-hint", "generation-hint",
                List.of(artifact), List.of());

        IndexingValidationSummary summary = new RuntimeIndexingSummaryBuilder()
                .build(manifest, snapshot, GenerationFreshnessState.CURRENT, 37, 10);

        assertThat(summary.truncated()).isFalse();
        assertThat(summary.diagnosticSummaries()).containsExactly(
                new DiagnosticSummary("java.call_resolution_fallback", 10, 1, 11));
        assertThat(summary.followUpHints()).containsExactly(
                "Use index_status to compare artifact and graph freshness.",
                "Inspect diagnosticSummaries for omitted diagnostic counts before requesting individual diagnostics.");
    }

    @Test
    void preservesGradleAndComponentRootOriginCountsInAggregateSummary() {
        Artifact artifact = artifact("java.class:synthetic.RootCarrier",
                "framework/entity/src/main/java/synthetic/RootCarrier.java",
                "root origin fixture");
        IndexingManifest manifest = new IndexingManifest("generation-456", 1, Map.of("java.class", 1),
                List.of(new PluginStatus("java-source", "0.1.0", PluginRunStatus.COMPLETED, 1, 0, List.of())),
                List.of(), "2026-05-23T00:00:00Z",
                Map.of("component-inferred", 2, "gradle-inferred", 1),
                Map.of("java.source", List.of(
                        "framework/entity/src/main/java",
                        "gradle-service/src/main/java")));
        GraphSnapshot snapshot = new GraphSnapshotStore().build("generation-456", "generation-456",
                List.of(artifact), List.of());

        IndexingValidationSummary summary = new RuntimeIndexingSummaryBuilder()
                .build(manifest, snapshot, GenerationFreshnessState.CURRENT, 19, 32);

        assertThat(summary.rootOriginCounts()).containsExactlyInAnyOrderEntriesOf(
                Map.of("gradle-inferred", 1, "component-inferred", 2));
        assertThat(summary.toString())
                .contains("gradle-inferred")
                .contains("component-inferred")
                .doesNotContain("framework/entity/src/main/java")
                .doesNotContain("gradle-service/src/main/java");
    }

    private Artifact artifact(String id, String sourcePath, String snippet) {
        Evidence evidence = new Evidence("java-source", sourcePath, 1, 1, snippet, "fixture", Confidence.EXACT);
        return new Artifact(id, "java.class", "synthetic", "SecretCarrier", "synthetic.SecretCarrier",
                "SecretCarrier", "SecretCarrier " + snippet, sourcePath + ":L1-L1", Map.of("secret", snippet),
                "java-source", "generation-123", List.of(evidence));
    }

    private Link link(String sourceId, String targetId, String snippet) {
        Evidence evidence = new Evidence("mybatis", "src/main/resources/SecretMapper.xml", 1, 1, snippet,
                "fixture", Confidence.INFERRED);
        return new Link(sourceId + ":reads:" + targetId, sourceId, targetId, "reads", Confidence.INFERRED,
                "fixture", Map.of("secret", snippet), "mybatis", "generation-123", List.of(evidence));
    }
}
