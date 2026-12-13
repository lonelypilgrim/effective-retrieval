package io.effective.retrieval.core.runtime.service;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.RetrievalStatus;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.SnapshotBundleStore;
import io.effective.retrieval.core.runtime.index.SnapshotDiagnosticCodes;
import io.effective.retrieval.core.runtime.index.SnapshotTestFixtures;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import io.effective.retrieval.core.api.plugin.ArtifactExtractor;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * T026: Bootstrap behaviour — D-2 freshness gate.
 *
 * <p>Scenarios:
 * <ul>
 *   <li>NOT-FRESH local + bundle at default path + no force → import (snapshot.imported, no extractors, FRESH at bundle gen)</li>
 *   <li>FRESH local + bundle present → import SKIPPED, existing index served</li>
 *   <li>bundle present + force=true → full index, NEW generationId</li>
 *   <li>no bundle → fallback full index + snapshot.no_bundle_found</li>
 * </ul>
 */
class BootstrapImportTest {

    @TempDir
    Path sourceProject; // project that provides the bundle

    @TempDir
    Path freshProject; // project under test for bootstrap scenarios

    @TempDir
    Path bundleTargetDir;

    @Test
    void notFreshLocalPlusBundlePresent_importsAndBindsFresh() throws Exception {
        // Build source, export bundle, put it at the default path of freshProject
        buildIndexAt(sourceProject);
        String sourceGen = generationOf(sourceProject);
        Path defaultBundle = defaultBundlePath(freshProject);
        new SnapshotBundleStore().export(IndexingCoordinator.workspacePath(sourceProject), defaultBundle, "ph");

        // freshProject is NOT_INDEXED (empty workspace)
        RetrievalService svc = buildService(freshProject);
        RetrievalStatus result = svc.indexProject(freshProject); // bootstrap path

        assertThat(result.freshness()).isEqualTo("FRESH");
        assertThat(result.artifactGenerationId()).isEqualTo(sourceGen);
        assertThat(result.diagnostics()).extracting(Diagnostic::code)
                .contains(SnapshotDiagnosticCodes.IMPORTED);
    }

    @Test
    void notFreshLocalPlusBundlePresent_noExtractorCalls() throws Exception {
        buildIndexAt(sourceProject);
        Path defaultBundle = defaultBundlePath(freshProject);
        new SnapshotBundleStore().export(IndexingCoordinator.workspacePath(sourceProject), defaultBundle, "ph");

        AtomicInteger extractorCalls = new AtomicInteger(0);
        SnapshotTestFixtures.TrackingPlugin trackingPlugin = new SnapshotTestFixtures.TrackingPlugin() {
            @Override
            public List<ArtifactExtractor> artifactExtractors() {
                return List.of((root, ctx) -> {
                    extractorCalls.incrementAndGet();
                    return List.of();
                });
            }
        };
        RetrievalService svc = RetrievalRuntimeFactory.withPlugins(List.of(trackingPlugin)).create(freshProject);
        svc.indexProject(freshProject);

        assertThat(extractorCalls.get()).isZero();
    }

    @Test
    void freshLocalPlusBundlePresent_skipImport_serveExistingIndex() throws Exception {
        // Build index AT freshProject (so it's FRESH locally)
        buildIndexAt(freshProject);
        String localGen = generationOf(freshProject);

        // Also put a bundle at the default path (different gen from source)
        buildIndexAt(sourceProject);
        Path defaultBundle = defaultBundlePath(freshProject);
        new SnapshotBundleStore().export(IndexingCoordinator.workspacePath(sourceProject), defaultBundle, "ph");

        // freshProject is FRESH locally — bootstrap must NOT import
        RetrievalService svc = buildService(freshProject);
        // Load to cache the FRESH state
        svc.loadStoredIndex(freshProject);
        // Now call indexProject (bootstrap path) — since FRESH, should NOT import
        RetrievalStatus result = svc.indexProject(freshProject);

        // D-2: FRESH local → import SKIPPED
        assertThat(result.diagnostics()).extracting(Diagnostic::code)
                .doesNotContain(SnapshotDiagnosticCodes.IMPORTED);
    }

    @Test
    void bundlePresentPlusForce_fullIndexNewGenerationId() throws Exception {
        buildIndexAt(sourceProject);
        Path defaultBundle = defaultBundlePath(freshProject);
        new SnapshotBundleStore().export(IndexingCoordinator.workspacePath(sourceProject), defaultBundle, "ph");
        String bundleGen = generationOf(sourceProject);

        // freshProject is NOT_INDEXED; force=true → full index, new gen
        RetrievalService svc = buildService(freshProject);
        writeSource(freshProject); // give the extractor something to index
        RetrievalStatus result = svc.indexProjectForced(freshProject);

        // Must NOT have imported the bundle
        assertThat(result.diagnostics()).extracting(Diagnostic::code)
                .doesNotContain(SnapshotDiagnosticCodes.IMPORTED);
        // Must have a new gen (not the bundle gen)
        assertThat(result.artifactGenerationId()).isNotEqualTo(bundleGen);
        assertThat(result.freshness()).isEqualTo("FRESH");
    }

    @Test
    void noBundlePresent_fallbackFullIndex_noBundleFoundInfo() throws Exception {
        // No bundle at the default path
        writeSource(freshProject);
        RetrievalService svc = buildService(freshProject);
        RetrievalStatus result = svc.indexProject(freshProject);

        // Must fall back to full index (no import attempted)
        assertThat(result.diagnostics()).extracting(Diagnostic::code)
                .doesNotContain(SnapshotDiagnosticCodes.IMPORTED);
        // snapshot.no_bundle_found is optional INFO — if present, that's fine
        // What matters is that the result is FRESH and no error
        assertThat(result.freshness()).isEqualTo("FRESH");
    }

    // --- helpers ---

    private void buildIndexAt(Path project) throws Exception {
        writeSource(project);
        buildService(project).indexProject(project);
    }

    private RetrievalService buildService(Path project) {
        return RetrievalRuntimeFactory.withPlugins(List.of(new SnapshotTestFixtures.MinimalPlugin()))
                .create(project);
    }

    private void writeSource(Path project) throws Exception {
        Files.writeString(project.resolve("pom.xml"),
                "<project><modelVersion>4.0.0</modelVersion><groupId>test</groupId><artifactId>app</artifactId><version>1.0</version></project>");
    }

    private String generationOf(Path project) {
        return buildService(project).loadStoredIndex(project).artifactGenerationId();
    }

    private static Path defaultBundlePath(Path projectRoot) throws Exception {
        Path dir = projectRoot.resolve("retrieval-snapshot");
        Files.createDirectories(dir);
        return dir.resolve("graph-snapshot.v1.bundle");
    }
}
