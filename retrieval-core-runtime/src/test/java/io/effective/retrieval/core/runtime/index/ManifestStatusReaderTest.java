package io.effective.retrieval.core.runtime.index;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.IndexDiagnosticCodes;
import io.effective.retrieval.core.api.model.RetrievalStatus;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 107: the SHARED manifest-derived-status reader used by BOTH the MCP and CLI facades. Direct unit
 * coverage of its exact bounded outputs (not-indexed, switch-failed, manifest-derived with/without the 104
 * mismatch and the older-manifest degradation).
 */
class ManifestStatusReaderTest {
    @TempDir
    Path projectRoot;

    private final ManifestStatusReader reader = new ManifestStatusReader();
    private final IndexingManifestStore store = new IndexingManifestStore();

    @Test
    void notIndexedReturnsBoundedStatusWithExactDiagnosticCode() {
        RetrievalStatus status = reader.notIndexed("nothing bound");

        assertThat(status.freshness()).isEqualTo("NOT_INDEXED");
        assertThat(status.state()).isEqualTo("NOT_INDEXED");
        assertThat(status.validationSummary()).isNull();
        assertThat(status.diagnostics()).extracting(Diagnostic::code).containsExactly("index.not_indexed");
        assertThat(status.diagnostics().getFirst().severity()).isEqualTo(DiagnosticSeverity.WARN);
    }

    @Test
    void switchFailedNamesTheRequestedRootAndCarriesSwitchFailedCode() {
        Path requested = projectRoot.resolve("nope").toAbsolutePath().normalize();

        RetrievalStatus status = reader.switchFailed(requested);

        assertThat(status.freshness()).isEqualTo("NOT_INDEXED");
        assertThat(status.projectRoot()).isEqualTo(requested.toString());
        assertThat(status.validationSummary()).isNull();
        assertThat(status.diagnostics()).extracting(Diagnostic::code)
                .containsExactly(IndexDiagnosticCodes.SWITCH_FAILED);
        assertThat(status.diagnostics().getFirst().message()).contains(requested.toString());
    }

    @Test
    void manifestDerivedReturnsEmptyWhenNoManifestPresent() {
        assertThat(reader.manifestDerived(projectRoot, null, null)).isEmpty();
    }

    @Test
    void manifestDerivedBuildsSucceededStatusFromManifest() {
        IndexingManifest manifest = fullManifest("generation-G1");
        saveLegacyGeneration(manifest);

        RetrievalStatus status = reader.manifestDerived(projectRoot, null, null).orElseThrow();

        assertThat(status.state()).isEqualTo("SUCCEEDED");
        assertThat(status.freshness()).isEqualTo("FRESH");
        assertThat(status.artifactGenerationId()).isEqualTo("generation-G1");
        assertThat(status.graphGenerationId()).isEqualTo("generation-G1");
        assertThat(status.validationSummary().generatedLinkCount()).isEqualTo(3);
        assertThat(status.validationSummary().graphLinkCount()).isEqualTo(3);
        assertThat(status.validationSummary().droppedLinkCount()).isZero();
        assertThat(status.validationSummary().artifactKindCounts())
                .containsExactlyInAnyOrderEntriesOf(Map.of("java.class", 2));
        // No async generation supplied → no mismatch diagnostic.
        assertThat(status.diagnostics()).extracting(Diagnostic::code)
                .doesNotContain(IndexDiagnosticCodes.GENERATION_MISMATCH);
    }

    @Test
    void manifestDerivedEmitsMismatchWhenAsyncGenerationDiffers() {
        saveLegacyGeneration(fullManifest("generation-G2"));

        RetrievalStatus status = reader.manifestDerived(projectRoot, "generation-G1", "index-job-7")
                .orElseThrow();

        assertThat(status.artifactGenerationId()).isEqualTo("generation-G2");
        Diagnostic mismatch = status.diagnostics().stream()
                .filter(d -> IndexDiagnosticCodes.GENERATION_MISMATCH.equals(d.code()))
                .findFirst().orElseThrow();
        assertThat(mismatch.severity()).isEqualTo(DiagnosticSeverity.WARN);
        assertThat(mismatch.message()).contains("generation-G2").contains("generation-G1");
    }

    @Test
    void manifestDerivedDoesNotEmitMismatchWhenAsyncGenerationAgrees() {
        saveLegacyGeneration(fullManifest("generation-G1"));

        RetrievalStatus status = reader.manifestDerived(projectRoot, "generation-G1", "index-job-7")
                .orElseThrow();

        assertThat(status.diagnostics()).extracting(Diagnostic::code)
                .doesNotContain(IndexDiagnosticCodes.GENERATION_MISMATCH);
        assertThat(status.jobId()).isEqualTo("index-job-7");
    }

    @Test
    void manifestDerivedFlagsOlderManifestWithSummaryUnavailableCode() {
        // An older manifest in the 107 sense: pluginStatuses present, but no persisted SUMMARY fields. It
        // DOES carry the 174 compatibility fingerprint (a manifest written by the current build), so the
        // freshness is FRESH and only the summary-unavailable diagnostic fires.
        CompatibilityFingerprint fp = CompatibilityFingerprint.current();
        IndexingManifest older = new IndexingManifest("generation-old", 2, Map.of("java.class", 2),
                List.of(new PluginStatus("java-source", "0.1.0", PluginRunStatus.COMPLETED, 2, 0, List.of())),
                List.of(), List.of(), "2026-05-01T03:00:00Z", Map.of(), Map.of(),
                0, Map.of(), List.of(), 0L, null, Map.of(),
                fp.engineIndexSchemaVersion(), fp.luceneMajorMinor(), fp.producerBuild());
        saveLegacyGeneration(older);

        RetrievalStatus status = reader.manifestDerived(projectRoot, null, null).orElseThrow();

        assertThat(status.freshness()).isEqualTo("FRESH");
        assertThat(status.diagnostics()).extracting(Diagnostic::code)
                .contains(IndexDiagnosticCodes.MANIFEST_SUMMARY_UNAVAILABLE);
        assertThat(status.validationSummary().elapsedMillis()).isZero();
    }

    private void saveLegacyGeneration(IndexingManifest manifest) {
        var workspace = IndexingCoordinator.workspacePath(projectRoot);
        var search = new io.effective.retrieval.index.lucene.LuceneArtifactSearch();
        try {
            search.indexFullRebuildToWorkspace(workspace, List.of(), manifest.generationId());
        } finally {
            search.close();
        }
        var graphs = new io.effective.retrieval.graph.snapshot.GraphSnapshotStore();
        graphs.save(IndexingCoordinator.graphSnapshotPath(projectRoot),
                graphs.build(manifest.generationId(), manifest.generationId(), List.of(), List.of()));
        store.save(IndexingCoordinator.manifestPath(projectRoot), manifest);
    }

    private IndexingManifest fullManifest(String generation) {
        // Feature 174: a current-build manifest carries the compatibility fingerprint so manifestDerived
        // reports FRESH (a fingerprint-less manifest is MISSING_METADATA → INCOMPATIBLE, by design).
        CompatibilityFingerprint fp = CompatibilityFingerprint.current();
        return new IndexingManifest(generation, 2, Map.of("java.class", 2),
                List.of(new PluginStatus("java-source", "0.1.0", PluginRunStatus.COMPLETED, 2, 3, List.of())),
                List.of(), List.of(), "2026-06-02T03:00:00Z", Map.of("module-a", 2), Map.of(),
                3, Map.of("reads", 2, "configured_as", 1), List.of("java-source"), 4_200L,
                3, Map.of(), // Feature 112: graph == generated (no drops) for this fixture
                fp.engineIndexSchemaVersion(), fp.luceneMajorMinor(), fp.producerBuild());
    }
}
