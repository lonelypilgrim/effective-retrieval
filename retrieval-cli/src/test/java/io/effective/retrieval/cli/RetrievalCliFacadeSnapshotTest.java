package io.effective.retrieval.cli;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.RetrievalStatus;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.SnapshotBundleStore;
import io.effective.retrieval.core.runtime.index.SnapshotDiagnosticCodes;
import io.effective.retrieval.core.runtime.index.SnapshotTestFixtures;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * T030 (Feature 094, Phase 6, X): {@link RetrievalCliFacade#exportSnapshot} and
 * {@link RetrievalCliFacade#importSnapshot} delegate to the shared {@link RetrievalService}
 * and return bounded payloads (no raw exceptions).
 */
class RetrievalCliFacadeSnapshotTest {

    @TempDir
    Path sourceProject;

    @TempDir
    Path targetProject;

    @TempDir
    Path bundleDir;

    // -----------------------------------------------------------------------
    // exportSnapshot
    // -----------------------------------------------------------------------

    @Test
    void exportSnapshotDelegatesToServiceAndReturnsFreshStatus() throws Exception {
        // Index sourceProject first, then export.
        RetrievalRuntimeFactory factory = RetrievalRuntimeFactory.withPlugins(
                List.of(new SnapshotTestFixtures.MinimalPlugin()));
        RetrievalService svc = factory.create(sourceProject);
        svc.indexProject(sourceProject);

        RetrievalCliFacade facade = new RetrievalCliFacade(svc);
        Path bundlePath = bundleDir.resolve("out.bundle");

        RetrievalStatus result = facade.exportSnapshot(bundlePath);

        assertThat(result).isNotNull();
        assertThat(result.freshness()).isNotEqualTo("FAILED");
        assertThat(Files.exists(bundlePath)).as("bundle file must be created").isTrue();
    }

    @Test
    void exportSnapshotWhenNotIndexedReturnsBoundedFailure() throws Exception {
        // An unindexed service has no coordinator → must return a bounded failure, not throw.
        RetrievalService svc = new RetrievalService(); // no coordinator
        RetrievalCliFacade facade = new RetrievalCliFacade(svc);
        Path bundlePath = bundleDir.resolve("out.bundle");

        RetrievalStatus result = facade.exportSnapshot(bundlePath);

        assertThat(result).isNotNull();
        assertThat(result.freshness()).isEqualTo("FAILED");
        assertThat(result.diagnostics()).isNotEmpty();
        assertThat(Files.exists(bundlePath)).as("bundle file must NOT be created on failure").isFalse();
    }

    @Test
    void exportSnapshotProducesVerifiableBundle() throws Exception {
        RetrievalRuntimeFactory factory = RetrievalRuntimeFactory.withPlugins(
                List.of(new SnapshotTestFixtures.MinimalPlugin()));
        RetrievalService svc = factory.create(sourceProject);
        svc.indexProject(sourceProject);

        RetrievalCliFacade facade = new RetrievalCliFacade(svc);
        Path bundlePath = bundleDir.resolve("out.bundle");

        facade.exportSnapshot(bundlePath);

        // Verify the produced bundle passes verification (no diagnostics)
        List<Diagnostic> verifyDiags = new SnapshotBundleStore().verify(bundlePath);
        assertThat(verifyDiags).as("exported bundle must pass verification").isEmpty();
    }

    // -----------------------------------------------------------------------
    // importSnapshot
    // -----------------------------------------------------------------------

    @Test
    void importSnapshotDelegatesToServiceAndReturnsFreshStatus() throws Exception {
        // Export a bundle from sourceProject, then import into targetProject.
        RetrievalRuntimeFactory factory = RetrievalRuntimeFactory.withPlugins(
                List.of(new SnapshotTestFixtures.MinimalPlugin()));
        RetrievalService sourceSvc = factory.create(sourceProject);
        sourceSvc.indexProject(sourceProject);
        String sourceGen = sourceSvc.loadStoredIndex(sourceProject).artifactGenerationId();

        Path bundlePath = bundleDir.resolve("test.bundle");
        new SnapshotBundleStore().export(
                IndexingCoordinator.workspacePath(sourceProject), bundlePath, "profile-test");

        RetrievalService targetSvc = factory.create(targetProject);
        RetrievalCliFacade facade = new RetrievalCliFacade(targetSvc);
        RetrievalStatus result = facade.importSnapshot(bundlePath, true);

        assertThat(result.freshness()).isEqualTo("FRESH");
        assertThat(result.artifactGenerationId()).isEqualTo(sourceGen);
    }

    @Test
    void importSnapshotWithoutOverwriteOverExistingIndexRefuses() throws Exception {
        // Index targetProject first, then try to import without overwrite — must refuse.
        RetrievalRuntimeFactory factory = RetrievalRuntimeFactory.withPlugins(
                List.of(new SnapshotTestFixtures.MinimalPlugin()));
        RetrievalService sourceSvc = factory.create(sourceProject);
        sourceSvc.indexProject(sourceProject);
        RetrievalService targetSvc = factory.create(targetProject);
        targetSvc.indexProject(targetProject);

        Path bundlePath = bundleDir.resolve("test.bundle");
        new SnapshotBundleStore().export(
                IndexingCoordinator.workspacePath(sourceProject), bundlePath, "profile-test");

        RetrievalCliFacade facade = new RetrievalCliFacade(targetSvc);
        RetrievalStatus result = facade.importSnapshot(bundlePath, false);

        // Must refuse — workspace unchanged (still FRESH at targetProject gen)
        assertThat(result.freshness()).isEqualTo("FAILED");
        assertThat(result.diagnostics()).isNotEmpty();
    }

    @Test
    void importSnapshotWhenNotIndexedReturnsBoundedFailure() throws Exception {
        // No coordinator → bounded failure, no exception.
        RetrievalService svc = new RetrievalService();
        RetrievalCliFacade facade = new RetrievalCliFacade(svc);
        Path bundlePath = bundleDir.resolve("test.bundle");

        RetrievalStatus result = facade.importSnapshot(bundlePath, true);

        assertThat(result).isNotNull();
        assertThat(result.freshness()).isEqualTo("FAILED");
        assertThat(result.diagnostics()).isNotEmpty();
    }

    @Test
    void importSnapshotEmitsImportedDiagnosticOnSuccess() throws Exception {
        RetrievalRuntimeFactory factory = RetrievalRuntimeFactory.withPlugins(
                List.of(new SnapshotTestFixtures.MinimalPlugin()));
        RetrievalService sourceSvc = factory.create(sourceProject);
        sourceSvc.indexProject(sourceProject);

        Path bundlePath = bundleDir.resolve("test.bundle");
        new SnapshotBundleStore().export(
                IndexingCoordinator.workspacePath(sourceProject), bundlePath, "profile-test");

        RetrievalService targetSvc = factory.create(targetProject);
        RetrievalCliFacade facade = new RetrievalCliFacade(targetSvc);
        RetrievalStatus result = facade.importSnapshot(bundlePath, true);

        assertThat(result.diagnostics()).extracting(Diagnostic::code)
                .contains(SnapshotDiagnosticCodes.IMPORTED);
    }

    @Test
    void exportAndImportPayloadsAreBounded() throws Exception {
        // No raw exceptions should escape — both return RetrievalStatus (bounded payload).
        RetrievalRuntimeFactory factory = RetrievalRuntimeFactory.withPlugins(
                List.of(new SnapshotTestFixtures.MinimalPlugin()));
        RetrievalService svc = factory.create(sourceProject);
        svc.indexProject(sourceProject);

        RetrievalCliFacade facade = new RetrievalCliFacade(svc);
        Path bundlePath = bundleDir.resolve("bounded.bundle");

        // Export
        RetrievalStatus exportResult = facade.exportSnapshot(bundlePath);
        assertThat(exportResult).isNotNull();
        assertThat(exportResult.freshness()).isNotNull();

        // Import (fresh workspace = overwrite is ok)
        RetrievalService importSvc = factory.create(targetProject);
        RetrievalCliFacade importFacade = new RetrievalCliFacade(importSvc);
        RetrievalStatus importResult = importFacade.importSnapshot(bundlePath, true);
        assertThat(importResult).isNotNull();
        assertThat(importResult.freshness()).isNotNull();
    }
}
