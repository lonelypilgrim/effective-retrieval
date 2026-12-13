package io.effective.retrieval.core.runtime.index;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.IndexingValidationSummary;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 264 (T003/T004): direct coverage of the lean manifest-summary accessor seam
 * {@link ManifestStatusReader#validationSummaryForRoot(Path)} that {@code quality_report} reads to compute
 * its {@code linkResolution} block. The seam MUST disambiguate three states for a project root:
 *
 * <ul>
 *   <li>{@code ABSENT} — no manifest on disk (not-indexed); empty summary, never throws.</li>
 *   <li>{@code CORRUPT} — a present-but-unparseable manifest file, OR a syntactically-valid but
 *       reconciliation-invalid manifest ({@code graphLinkCount > linkCount}) whose
 *       constructor/mapper rejects it at load: the seam catches the throw and returns CORRUPT,
 *       NEVER propagating (so FR-006/FR-014's agent-visible {@code manifest-corrupt} contract cannot
 *       regress at the boundary).</li>
 *   <li>{@code PRESENT} — a loadable manifest yields the EXACT {@link IndexingValidationSummary} from the
 *       existing mapper (no compatibility-fingerprint gate: a hand-built fixture with no fingerprint must
 *       still surface its counts, unlike {@code manifestDerived}).</li>
 * </ul>
 *
 * Exact assertions only.
 */
class ManifestStatusReaderSummaryAccessorTest {

    @TempDir
    Path projectRoot;

    private final ManifestStatusReader reader = new ManifestStatusReader();
    private final IndexingManifestStore store = new IndexingManifestStore();

    @Test
    void absentManifestYieldsAbsentDiscriminatorAndNoSummary() {
        ManifestStatusReader.ManifestSummarySource source = reader.validationSummaryForRoot(projectRoot);

        assertThat(source.kind()).isEqualTo(ManifestStatusReader.ManifestSummaryKind.ABSENT);
        assertThat(source.summary()).isNull();
    }

    @Test
    void corruptUnparseableManifestYieldsCorruptDiscriminatorAndNeverThrows() throws Exception {
        Path manifestPath = IndexingCoordinator.manifestPath(projectRoot);
        Files.createDirectories(manifestPath.getParent());
        Files.writeString(manifestPath, "{ this is not valid json :: }");

        ManifestStatusReader.ManifestSummarySource source = reader.validationSummaryForRoot(projectRoot);

        assertThat(source.kind()).isEqualTo(ManifestStatusReader.ManifestSummaryKind.CORRUPT);
        assertThat(source.summary()).isNull();
    }

    @Test
    void reconciliationInvalidManifestIsClassifiedCorruptWithoutPropagatingTheThrow() throws Exception {
        // graphLinkCount (100) > linkCount (80): the IndexingManifest constructor rejects this at
        // deserialization, so store.load throws IndexingException. The seam MUST catch it and report
        // CORRUPT — this is the production origin of the agent-visible "manifest-corrupt" reason (FR-014).
        Path manifestPath = IndexingCoordinator.manifestPath(projectRoot);
        Files.createDirectories(manifestPath.getParent());
        Files.writeString(manifestPath, "{ \"generationId\":\"gen-invar\", \"artifactCount\":5, "
                + "\"completedAt\":\"2026-06-20T00:00:00Z\", \"linkCount\":80, \"graphLinkCount\":100 }");

        ManifestStatusReader.ManifestSummarySource source = reader.validationSummaryForRoot(projectRoot);

        assertThat(source.kind()).isEqualTo(ManifestStatusReader.ManifestSummaryKind.CORRUPT);
        assertThat(source.summary()).isNull();
    }

    @Test
    void presentManifestYieldsTheExactMapperSummaryWithoutTheFingerprintGate() {
        // A hand-built manifest carries NO compatibility fingerprint, so manifestDerived would report
        // INCOMPATIBLE. The lean accessor MUST bypass that gate and surface the raw mapper summary.
        IndexingManifest manifest = baselineManifest();
        store.save(IndexingCoordinator.manifestPath(projectRoot), manifest);

        ManifestStatusReader.ManifestSummarySource source = reader.validationSummaryForRoot(projectRoot);

        assertThat(source.kind()).isEqualTo(ManifestStatusReader.ManifestSummaryKind.PRESENT);
        assertThat(source.lacksPersistedSummary()).isFalse();
        IndexingValidationSummary summary = source.summary();
        assertThat(summary).isNotNull();
        assertThat(summary.generationId()).isEqualTo("gen-264-baseline");
        assertThat(summary.generatedLinkCount()).isEqualTo(100);
        assertThat(summary.graphLinkCount()).isEqualTo(80);
        assertThat(summary.droppedLinkCount()).isEqualTo(20);
        assertThat(summary.linkTypeCounts())
                .containsExactlyInAnyOrderEntriesOf(Map.of("calls", 60, "injects", 10, "writes", 30));
        assertThat(summary.diagnosticCounts())
                .containsExactlyInAnyOrderEntriesOf(Map.of(
                        "java.external_dependency_target", 2,
                        "java.call_receiver_unresolved", 1,
                        "java.recall.typed-miss", 1));
    }

    @Test
    void lacksPersistedSummaryManifestIsPresentWithTheLacksFlagSet() {
        // activePlugins empty + pluginStatuses non-empty + linkCount 0 + empty linkTypeCounts + elapsed 0.
        PluginStatus pluginStatus = new PluginStatus("java-extractor", "1.0.0", PluginRunStatus.COMPLETED,
                5, 0, List.of());
        IndexingManifest manifest = new IndexingManifest("gen-lacks", 5, Map.of("java.class", 5),
                List.of(pluginStatus), List.of(), List.of(), "2026-06-20T00:00:00Z", Map.of(), Map.of(),
                0, Map.of(), List.of(), 0L, null);
        store.save(IndexingCoordinator.manifestPath(projectRoot), manifest);

        ManifestStatusReader.ManifestSummarySource source = reader.validationSummaryForRoot(projectRoot);

        assertThat(source.kind()).isEqualTo(ManifestStatusReader.ManifestSummaryKind.PRESENT);
        assertThat(source.lacksPersistedSummary()).isTrue();
        assertThat(source.summary()).isNotNull();
        assertThat(source.summary().generationId()).isEqualTo("gen-lacks");
    }

    private IndexingManifest baselineManifest() {
        Diagnostic ext1 = diag("java.external_dependency_target", "ext-1");
        Diagnostic ext2 = diag("java.external_dependency_target", "ext-2");
        Diagnostic recv = diag("java.call_receiver_unresolved", "recv");
        Diagnostic typed = diag("java.recall.typed-miss", "typed-miss");
        return new IndexingManifest("gen-264-baseline", 5, Map.of("java.class", 5), List.of(),
                List.of(ext1, ext2, recv, typed), List.of(), "2026-06-20T00:00:00Z", Map.of(), Map.of(),
                100, Map.of("calls", 60, "injects", 10, "writes", 30), List.of("java-extractor"), 1234L, 80);
    }

    private Diagnostic diag(String code, String message) {
        return new Diagnostic(code, DiagnosticSeverity.INFO, message, List.of(), null, List.of(),
                "verify", "gen-264-baseline", "java-extractor");
    }
}
