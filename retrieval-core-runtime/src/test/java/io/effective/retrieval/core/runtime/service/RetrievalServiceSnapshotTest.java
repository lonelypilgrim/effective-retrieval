package io.effective.retrieval.core.runtime.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.RetrievalStatus;
import io.effective.retrieval.core.runtime.index.BundleManifest;
import io.effective.retrieval.core.runtime.index.FileFactCache;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.SnapshotBundleStore;
import io.effective.retrieval.core.runtime.index.SnapshotDiagnosticCodes;
import io.effective.retrieval.core.runtime.index.SnapshotTestFixtures;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * T023: RetrievalService.exportSnapshot and importSnapshot delegate via the coordinator;
 * successful import ends FRESH at the bundle gen; profileHash mismatch imports + WARN.
 */
class RetrievalServiceSnapshotTest {

    @TempDir
    Path sourceProject;

    @TempDir
    Path targetProject;

    @TempDir
    Path bundleDir;

    @Test
    void exportSnapshotDelegatesToCoordinatorAndReturnsStatus() throws Exception {
        buildAndIndex(sourceProject);
        RetrievalService svc = buildService(sourceProject);
        svc.loadStoredIndex(sourceProject);

        Path bundle = bundleDir.resolve("snap.bundle");
        RetrievalStatus result = svc.exportSnapshot(bundle);

        assertThat(result.freshness()).isNotEqualTo("FAILED");
        assertThat(bundle).exists();
    }

    @Test
    void importSnapshotEndsFreshAtBundleGeneration() throws Exception {
        buildAndIndex(sourceProject);
        RetrievalService sourceSvc = buildService(sourceProject);
        sourceSvc.loadStoredIndex(sourceProject);
        String sourceGen = sourceSvc.status().artifactGenerationId();

        Path bundle = bundleDir.resolve("snap.bundle");
        sourceSvc.exportSnapshot(bundle);

        RetrievalService targetSvc = buildService(targetProject);
        RetrievalStatus importResult = targetSvc.importSnapshot(bundle, false);

        assertThat(importResult.freshness()).isEqualTo("FRESH");
        assertThat(importResult.artifactGenerationId()).isEqualTo(sourceGen);
    }

    @Test
    void importSnapshotForcesReloadPastIdempotencyGuard_T_C1() throws Exception {
        buildAndIndex(sourceProject);
        RetrievalService sourceSvc = buildService(sourceProject);
        sourceSvc.loadStoredIndex(sourceProject);

        Path bundle1 = bundleDir.resolve("snap1.bundle");
        sourceSvc.exportSnapshot(bundle1);

        // Import G1 to target
        RetrievalService targetSvc = buildService(targetProject);
        targetSvc.importSnapshot(bundle1, false);
        String g1 = targetSvc.status().artifactGenerationId();

        // Build a second source for G2
        Path project2 = Files.createTempDirectory("project2-snap-test");
        try {
            writeSource(project2);
            buildAndIndex(project2);
            RetrievalService svc2 = buildService(project2);
            svc2.loadStoredIndex(project2);
            String g2 = svc2.status().artifactGenerationId();
            assertThat(g2).isNotEqualTo(g1);

            Path bundle2 = bundleDir.resolve("snap2.bundle");
            svc2.exportSnapshot(bundle2);

            // Import G2 with overwrite — must force reload, not serve cached G1
            RetrievalStatus afterImport = targetSvc.importSnapshot(bundle2, true);
            assertThat(afterImport.freshness()).isEqualTo("FRESH");
            assertThat(afterImport.artifactGenerationId()).isEqualTo(g2);
        } finally {
            deleteRecursive(project2);
        }
    }

    @Test
    void coordinatorImportWithProfileHashMismatch_succeedsWithWarn_T_I5b() throws Exception {
        buildAndIndex(sourceProject);
        RetrievalService sourceSvc = buildService(sourceProject);
        sourceSvc.loadStoredIndex(sourceProject);

        // Export with a specific profile hash in the bundle
        Path bundle = bundleDir.resolve("snap.bundle");
        new SnapshotBundleStore().export(
                IndexingCoordinator.workspacePath(sourceProject), bundle, "profile-FROM-EXPORT");

        // Import via coordinator with a different currentProfileHash → advisory WARN
        IndexingCoordinator coordinator = sourceSvc.coordinator();
        RetrievalStatus importResult = coordinator.importSnapshot(bundle,
                IndexingCoordinator.workspacePath(targetProject), false, "profile-DIFFERENT");

        // Must succeed (not FAILED) and have a profile_changed WARN
        assertThat(importResult.freshness()).isNotEqualTo("FAILED");
        assertThat(importResult.diagnostics()).extracting(Diagnostic::code)
                .contains(SnapshotDiagnosticCodes.PROFILE_CHANGED);
        assertThat(importResult.diagnostics()).filteredOn(d -> SnapshotDiagnosticCodes.PROFILE_CHANGED.equals(d.code()))
                .first().satisfies(d -> assertThat(d.severity()).isEqualTo(DiagnosticSeverity.WARN));
    }

    @Test
    void importSnapshotWithMatchingProfileHash_noWarn() throws Exception {
        buildAndIndex(sourceProject);
        RetrievalService sourceSvc = buildService(sourceProject);
        sourceSvc.loadStoredIndex(sourceProject);

        Path bundle = bundleDir.resolve("snap.bundle");
        String sameHash = "same-profile-hash";
        new SnapshotBundleStore().export(IndexingCoordinator.workspacePath(sourceProject), bundle, sameHash);

        IndexingCoordinator coordinator = sourceSvc.coordinator();
        RetrievalStatus importResult = coordinator.importSnapshot(bundle,
                IndexingCoordinator.workspacePath(targetProject), false, sameHash);

        assertThat(importResult.freshness()).isNotEqualTo("FAILED");
        assertThat(importResult.diagnostics()).extracting(Diagnostic::code)
                .doesNotContain(SnapshotDiagnosticCodes.PROFILE_CHANGED);
    }

    // --- Feature 251 (T003): round-trip WARN tests through the RetrievalService entry points ---

    /** US1 #4 / SC-005: same-profile round-trip (different dir) → NO profile_changed WARN, FRESH. */
    @Test
    void roundTripSameProfileNoWarn_251() throws Exception {
        buildAndIndexWithProfile(sourceProject, "pluginSettings:\n  k: same\n");
        buildAndIndexWithProfile(targetProject, "pluginSettings:\n  k: same\n");

        Path bundle = bundleDir.resolve("same.bundle");
        buildService(sourceProject).exportSnapshot(bundle);
        RetrievalStatus importResult = buildService(targetProject).importSnapshot(bundle, true);

        assertThat(importResult.freshness()).isEqualTo("FRESH");
        assertThat(importResult.diagnostics()).extracting(Diagnostic::code)
                .doesNotContain(SnapshotDiagnosticCodes.PROFILE_CHANGED);
    }

    /** US1 #5 / SC-005: different-profile round-trip → EXACTLY ONE profile_changed WARN, still FRESH. */
    @Test
    void roundTripDifferentProfileExactlyOneWarn_251() throws Exception {
        buildAndIndexWithProfile(sourceProject, "pluginSettings:\n  k: PROFILE_X\n");
        buildAndIndexWithProfile(targetProject, "pluginSettings:\n  k: PROFILE_Y\n");

        Path bundle = bundleDir.resolve("diff.bundle");
        buildService(sourceProject).exportSnapshot(bundle);
        RetrievalStatus importResult = buildService(targetProject).importSnapshot(bundle, true);

        assertThat(importResult.freshness()).isEqualTo("FRESH");
        long warnCount = importResult.diagnostics().stream()
                .filter(d -> SnapshotDiagnosticCodes.PROFILE_CHANGED.equals(d.code()))
                .count();
        assertThat(warnCount).isEqualTo(1L);
    }

    /** US2 #3: unknown-side import (target never indexed → sentinel) → WARN fires, import still FRESH. */
    @Test
    void roundTripUnknownSideImportWarnsStillFresh_251() throws Exception {
        buildAndIndexWithProfile(sourceProject, "pluginSettings:\n  k: real\n");

        Path bundle = bundleDir.resolve("unknown.bundle");
        buildService(sourceProject).exportSnapshot(bundle);
        // targetProject has NO fact-cache → resolver yields "profile-unknown".
        RetrievalStatus importResult = buildService(targetProject).importSnapshot(bundle, false);

        assertThat(importResult.freshness()).isEqualTo("FRESH");
        assertThat(importResult.diagnostics()).extracting(Diagnostic::code)
                .contains(SnapshotDiagnosticCodes.PROFILE_CHANGED);
    }

    /**
     * Export-stamp (pre-impl REVISE): the exported bundle's BundleManifest.profileHash EQUALS the
     * persisted peekProfileInputHash (real sha256:), NOT the sentinel nor a dir-name placeholder.
     * Catches a partial wiring bug where both sides resolve wrong identically.
     */
    @Test
    void exportStampsPersistedHash_251() throws Exception {
        buildAndIndexWithProfile(sourceProject, "pluginSettings:\n  k: stamp\n");

        Path bundle = bundleDir.resolve("stamp.bundle");
        buildService(sourceProject).exportSnapshot(bundle);

        String persisted = FileFactCache.peekProfileInputHash(
                IndexingCoordinator.workspacePath(sourceProject)).orElseThrow();
        BundleManifest manifest = readBundleManifest(bundle);

        assertThat(manifest.profileHash()).isEqualTo(persisted);
        assertThat(manifest.profileHash()).startsWith("sha256:");
        assertThat(manifest.profileHash()).isNotEqualTo("profile-unknown");
        assertThat(manifest.profileHash())
                .isNotEqualTo("profile-" + sourceProject.getFileName().toString().hashCode());
    }

    private void buildAndIndexWithProfile(Path project, String profileYaml) throws Exception {
        writeSource(project);
        Files.writeString(project.resolve("retrieval-profile.yml"), profileYaml);
        RetrievalRuntimeFactory.withPlugins(List.of(new SnapshotTestFixtures.MinimalPlugin()))
                .create(project).indexProject(project);
    }

    private static BundleManifest readBundleManifest(Path bundle) throws IOException {
        ObjectMapper mapper = new ObjectMapper();
        try (ZipInputStream zis = new ZipInputStream(Files.newInputStream(bundle))) {
            ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) {
                if (BundleManifest.ENTRY_NAME.equals(entry.getName())) {
                    return mapper.readValue(zis.readAllBytes(), BundleManifest.class);
                }
                zis.closeEntry();
            }
        }
        throw new AssertionError("bundle-manifest.json not found in bundle");
    }

    // --- helpers ---

    private void buildAndIndex(Path project) throws Exception {
        writeSource(project);
        RetrievalRuntimeFactory.withPlugins(List.of(new SnapshotTestFixtures.MinimalPlugin()))
                .create(project).indexProject(project);
    }

    private RetrievalService buildService(Path project) {
        return RetrievalRuntimeFactory.withPlugins(List.of(new SnapshotTestFixtures.MinimalPlugin()))
                .create(project);
    }

    private void writeSource(Path project) throws Exception {
        Files.writeString(project.resolve("pom.xml"),
                "<project><modelVersion>4.0.0</modelVersion><groupId>test</groupId><artifactId>app</artifactId><version>1.0</version></project>");
    }

    private void deleteRecursive(Path dir) {
        try (Stream<Path> walk = Files.walk(dir)) {
            walk.sorted(Comparator.reverseOrder())
                    .forEach(p -> { try { Files.deleteIfExists(p); } catch (IOException ignored) {} });
        } catch (IOException ignored) {}
    }
}
