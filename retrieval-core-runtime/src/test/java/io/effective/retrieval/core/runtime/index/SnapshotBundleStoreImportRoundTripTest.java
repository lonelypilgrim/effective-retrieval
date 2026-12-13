package io.effective.retrieval.core.runtime.index;

import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.api.model.RetrievalStatus;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * T013: export → import into a FRESH temp workspace → loadStoredIndex returns FRESH at the SAME
 * generationId, no extractor invocations; search results are equal (O-2: same generationId,
 * identical ranked artifactId sets/ranks/scores; timing/byteEstimate/cursor excluded).
 */
class SnapshotBundleStoreImportRoundTripTest {

    @TempDir
    Path sourceProject;

    @TempDir
    Path targetProject;

    @TempDir
    Path bundleDir;

    @Test
    void importedWorkspaceBindsFreshAtSameGenerationId() throws Exception {
        RetrievalService sourceService = buildAndIndex(sourceProject);
        RetrievalStatus indexed = sourceService.status();
        String sourceGeneration = indexed.artifactGenerationId();

        Path bundle = bundleDir.resolve("snap.bundle");
        new SnapshotBundleStore().export(IndexingCoordinator.workspacePath(sourceProject), bundle, "ph");

        // Import into fresh target project
        new SnapshotBundleStore().importInto(bundle, IndexingCoordinator.workspacePath(targetProject), false);

        RetrievalService targetService = buildServiceFor(targetProject);
        RetrievalStatus loaded = targetService.loadStoredIndex(targetProject);

        assertThat(loaded.freshness()).isEqualTo("FRESH");
        assertThat(loaded.artifactGenerationId()).isEqualTo(sourceGeneration);
        assertThat(loaded.graphGenerationId()).isEqualTo(sourceGeneration);
    }

    @Test
    void searchResultsAreEquivalentAfterImport_O2() throws Exception {
        RetrievalService sourceService = buildAndIndex(sourceProject);
        RetrievalStatus indexed = sourceService.status();

        Path bundle = bundleDir.resolve("snap.bundle");
        new SnapshotBundleStore().export(IndexingCoordinator.workspacePath(sourceProject), bundle, "ph");

        new SnapshotBundleStore().importInto(bundle, IndexingCoordinator.workspacePath(targetProject), false);
        RetrievalService targetService = buildServiceFor(targetProject);
        targetService.loadStoredIndex(targetProject);

        // O-2: same generationId; identical ranked artifactId sets/ranks/scores
        List<RankedResult> sourceResults = sourceService.searchArtifacts("App", null, null,
                RetrievalControls.defaults());
        List<RankedResult> targetResults = targetService.searchArtifacts("App", null, null,
                RetrievalControls.defaults());

        assertThat(targetResults).extracting(RankedResult::artifactId)
                .isEqualTo(sourceResults.stream().map(RankedResult::artifactId).toList());
        assertThat(targetResults).extracting(RankedResult::score)
                .isEqualTo(sourceResults.stream().map(RankedResult::score).toList());
        assertThat(targetResults).extracting(RankedResult::rank)
                .isEqualTo(sourceResults.stream().map(RankedResult::rank).toList());
        // generationId must match
        assertThat(indexed.artifactGenerationId()).isEqualTo(targetService.status().artifactGenerationId());
    }

    @Test
    void noExtractorCallsDuringImport() throws Exception {
        SnapshotTestFixtures.TrackingPlugin trackingPlugin = new SnapshotTestFixtures.TrackingPlugin();
        RetrievalRuntimeFactory factory = RetrievalRuntimeFactory.withPlugins(List.of(trackingPlugin));

        // Index the source
        writeSource(sourceProject);
        factory.create(sourceProject).indexProject(sourceProject);
        int callsAfterIndex = trackingPlugin.callCount();

        // Export
        Path bundle = bundleDir.resolve("snap.bundle");
        new SnapshotBundleStore().export(IndexingCoordinator.workspacePath(sourceProject), bundle, "ph");

        // Import — should NOT call extractors
        new SnapshotBundleStore().importInto(bundle, IndexingCoordinator.workspacePath(targetProject), false);

        assertThat(trackingPlugin.callCount()).isEqualTo(callsAfterIndex); // no new extractor calls
    }

    // --- helpers ---

    private RetrievalService buildAndIndex(Path project) throws Exception {
        writeSource(project);
        RetrievalService service = RetrievalRuntimeFactory.withPlugins(
                List.of(new SnapshotTestFixtures.MinimalPlugin())).create(project);
        service.indexProject(project);
        return service;
    }

    private RetrievalService buildServiceFor(Path project) {
        return RetrievalRuntimeFactory.withPlugins(
                List.of(new SnapshotTestFixtures.MinimalPlugin())).create(project);
    }

    private void writeSource(Path project) throws Exception {
        Files.writeString(project.resolve("pom.xml"),
                "<project><modelVersion>4.0.0</modelVersion><groupId>test</groupId><artifactId>app</artifactId><version>1.0</version></project>");
    }
}
