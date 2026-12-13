package io.effective.retrieval.core.runtime.index;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.model.RetrievalStatus;
import io.effective.retrieval.core.api.plugin.ArtifactExtractor;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * T018: export a zero-artifact project → valid bundle → import binds to an empty-but-coherent index
 * (no special-case error).
 */
class SnapshotImportEmptyProjectTest {

    @TempDir
    Path sourceProject;

    @TempDir
    Path targetProject;

    @TempDir
    Path bundleDir;

    @Test
    void emptyProjectBundleImportsToCoherentIndex() throws Exception {
        // Empty plugin — no artifacts
        RetrievalPlugin emptyPlugin = new RetrievalPlugin() {
            @Override
            public PluginDescriptor descriptor() {
                return new PluginDescriptor("empty-snap", "0.1.0",
                        List.of(), List.of(), List.of(), List.of(), List.of(),
                        List.of(), List.of(), List.of());
            }
            @Override
            public List<ArtifactExtractor> artifactExtractors() {
                return List.of();
            }
        };

        RetrievalRuntimeFactory factory = RetrievalRuntimeFactory.withPlugins(List.of(emptyPlugin));
        Files.writeString(sourceProject.resolve("pom.xml"),
                "<project><modelVersion>4.0.0</modelVersion><groupId>test</groupId><artifactId>empty</artifactId><version>1.0</version></project>");
        RetrievalService sourceSvc = factory.create(sourceProject);
        sourceSvc.indexProject(sourceProject);

        // Export the zero-artifact bundle
        Path bundle = bundleDir.resolve("empty.bundle");
        new SnapshotBundleStore().export(IndexingCoordinator.workspacePath(sourceProject), bundle, "ph");

        // Verify — should have no errors
        List<Diagnostic> verifyResult = new SnapshotBundleStore().verify(bundle);
        assertThat(verifyResult).filteredOn(d -> d.severity() == DiagnosticSeverity.ERROR).isEmpty();

        // Import into fresh target
        List<Diagnostic> importResult = new SnapshotBundleStore().importInto(
                bundle, IndexingCoordinator.workspacePath(targetProject), false);
        assertThat(importResult).filteredOn(d -> d.severity() == DiagnosticSeverity.ERROR).isEmpty();

        // Bind must succeed and be FRESH
        RetrievalService targetSvc = factory.create(targetProject);
        RetrievalStatus status = targetSvc.loadStoredIndex(targetProject);
        assertThat(status.freshness()).isEqualTo("FRESH");
    }
}
