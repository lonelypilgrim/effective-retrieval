package io.effective.retrieval.core.runtime.index;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.RetrievalStatus;
import io.effective.retrieval.core.runtime.index.SnapshotDiagnosticCodes;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * T016: import over an existing coherent workspace WITHOUT overwrite → REFUSE with coded diagnostic,
 * workspace unchanged; WITH overwrite → atomic replace at the new gen, no mixed-generation residue.
 */
class SnapshotImportOverExistingTest {

    @TempDir
    Path sourceProject;

    @TempDir
    Path targetProject;

    @TempDir
    Path bundleDir;

    private final RetrievalRuntimeFactory factory = RetrievalRuntimeFactory.withPlugins(
            List.of(new SnapshotTestFixtures.MinimalPlugin()));

    @Test
    void importOverExistingWorkspaceWithoutOverwrite_refusesWithError() throws Exception {
        buildIndex(targetProject);
        RetrievalService targetSvc = factory.create(targetProject);
        String originalGen = targetSvc.loadStoredIndex(targetProject).artifactGenerationId();

        buildIndex(sourceProject);
        Path bundle = bundleDir.resolve("snap.bundle");
        new SnapshotBundleStore().export(IndexingCoordinator.workspacePath(sourceProject), bundle, "ph");

        // Attempt import WITHOUT overwrite
        List<Diagnostic> refusal = new SnapshotBundleStore().importInto(bundle,
                IndexingCoordinator.workspacePath(targetProject), false);

        assertThat(refusal).isNotEmpty();
        assertThat(refusal).extracting(Diagnostic::code)
                .contains(SnapshotDiagnosticCodes.INDEX_EXISTS);
        assertThat(refusal).filteredOn(d -> SnapshotDiagnosticCodes.INDEX_EXISTS.equals(d.code()))
                .first().satisfies(d -> assertThat(d.severity()).isEqualTo(DiagnosticSeverity.ERROR));

        // Workspace must be unchanged
        RetrievalService freshSvc = factory.create(targetProject);
        RetrievalStatus afterRefusal = freshSvc.loadStoredIndex(targetProject);
        assertThat(afterRefusal.freshness()).isEqualTo("FRESH");
        assertThat(afterRefusal.artifactGenerationId()).isEqualTo(originalGen);
    }

    @Test
    void importOverExistingWorkspaceWithOverwrite_atomicReplaceAtNewGen() throws Exception {
        buildIndex(targetProject);
        RetrievalService targetSvc = factory.create(targetProject);
        String originalGen = targetSvc.loadStoredIndex(targetProject).artifactGenerationId();

        buildIndex(sourceProject);
        RetrievalStatus sourceStatus = factory.create(sourceProject).loadStoredIndex(sourceProject);
        String sourceGen = sourceStatus.artifactGenerationId();
        assertThat(sourceGen).isNotEqualTo(originalGen);

        Path bundle = bundleDir.resolve("snap.bundle");
        new SnapshotBundleStore().export(IndexingCoordinator.workspacePath(sourceProject), bundle, "ph");

        // Import WITH overwrite
        List<Diagnostic> result = new SnapshotBundleStore().importInto(bundle,
                IndexingCoordinator.workspacePath(targetProject), true);
        assertThat(result).filteredOn(d -> d.severity() == DiagnosticSeverity.ERROR).isEmpty();

        // Workspace should now be at source gen
        RetrievalService freshSvc = factory.create(targetProject);
        RetrievalStatus afterImport = freshSvc.loadStoredIndex(targetProject);
        assertThat(afterImport.freshness()).isEqualTo("FRESH");
        assertThat(afterImport.artifactGenerationId()).isEqualTo(sourceGen);
    }

    private void buildIndex(Path project) throws Exception {
        Files.writeString(project.resolve("pom.xml"),
                "<project><modelVersion>4.0.0</modelVersion><groupId>test</groupId><artifactId>app</artifactId><version>1.0</version></project>");
        factory.create(project).indexProject(project);
    }
}
