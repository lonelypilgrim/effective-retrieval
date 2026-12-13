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
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * T027: T-O5 / FR-019 — with a bundle present + a NOT-FRESH workspace,
 * loadStoredIndex and index_status (incl. MCP auto-bind) do NOT import the bundle.
 * Only index/indexProject bootstrap imports.
 */
class BootstrapReadPathsNeverImportTest {

    @TempDir
    Path sourceProject;

    @TempDir
    Path testProject; // NOT-FRESH workspace (will have a bundle but no local index)

    @BeforeEach
    void setup() throws Exception {
        // Build source, export bundle to testProject's default path
        Files.writeString(sourceProject.resolve("pom.xml"),
                "<project><modelVersion>4.0.0</modelVersion><groupId>test</groupId><artifactId>app</artifactId><version>1.0</version></project>");
        RetrievalRuntimeFactory.withPlugins(List.of(new SnapshotTestFixtures.MinimalPlugin()))
                .create(sourceProject).indexProject(sourceProject);

        Path defaultBundle = testProject.resolve("retrieval-snapshot").resolve("graph-snapshot.v1.bundle");
        Files.createDirectories(defaultBundle.getParent());
        new SnapshotBundleStore().export(IndexingCoordinator.workspacePath(sourceProject), defaultBundle, "ph");

        // testProject is NOT_INDEXED (no local workspace)
    }

    @Test
    void loadStoredIndex_withBundlePresent_doesNotImport() {
        RetrievalService svc = buildService(testProject);

        // loadStoredIndex must NOT import the bundle
        RetrievalStatus status = svc.loadStoredIndex(testProject);

        // Must remain NOT_INDEXED (no import happened)
        assertThat(status.freshness()).isEqualTo("NOT_INDEXED");
        assertThat(status.diagnostics()).extracting(Diagnostic::code)
                .doesNotContain(SnapshotDiagnosticCodes.IMPORTED);

        // Workspace must not have been modified
        assertThat(IndexingCoordinator.workspacePath(testProject)).doesNotExist();
    }

    @Test
    void statusCall_withBundlePresent_doesNotImport() {
        RetrievalService svc = buildService(testProject);

        // status() must NOT import
        RetrievalStatus status = svc.status();

        assertThat(status.freshness()).isEqualTo("NOT_INDEXED");
        assertThat(status.diagnostics()).extracting(Diagnostic::code)
                .doesNotContain(SnapshotDiagnosticCodes.IMPORTED);

        assertThat(IndexingCoordinator.workspacePath(testProject)).doesNotExist();
    }

    @Test
    void twoLoadStoredIndexCalls_neverImport() {
        RetrievalService svc = buildService(testProject);

        svc.loadStoredIndex(testProject);
        RetrievalStatus second = svc.loadStoredIndex(testProject);

        assertThat(second.freshness()).isEqualTo("NOT_INDEXED");
        assertThat(IndexingCoordinator.workspacePath(testProject)).doesNotExist();
    }

    private RetrievalService buildService(Path project) {
        return RetrievalRuntimeFactory.withPlugins(List.of(new SnapshotTestFixtures.MinimalPlugin()))
                .create(project);
    }
}
