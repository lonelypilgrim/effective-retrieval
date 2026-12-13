package io.effective.retrieval.core.runtime.index;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.plugin.IndexingAbort;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static io.effective.retrieval.core.runtime.index.GenerationFixture.A;
import static io.effective.retrieval.core.runtime.index.GenerationFixture.B;
import static org.assertj.core.api.Assertions.assertThat;

class IndexAttemptAbortTest {
    @TempDir
    Path root;

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void explicitAbortOnFirstIndexPublishesNoFacts(boolean fromArtifactExtractor) throws Exception {
        try (var fixture = new GenerationFixture(root)) {
            arm(fixture, fromArtifactExtractor);

            var attempt = fixture.service.indexProject(root);

            assertThat(attempt.freshness()).isEqualTo("FAILED");
            assertThat(attempt.diagnostics()).extracting(Diagnostic::code).contains("fixture.analysis_aborted");
            assertThat(fixture.search.currentGenerationId()).isEmpty();
            assertThat(IndexingCoordinator.manifestPath(root)).doesNotExist();
            assertThat(IndexingCoordinator.graphSnapshotPath(root)).doesNotExist();
            assertThat(FileFactCache.cachePath(fixture.workspace())).doesNotExist();
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void explicitAbortDuringRefreshLeavesAllPublishedStoresUntouched(boolean fromArtifactExtractor)
            throws Exception {
        try (var fixture = new GenerationFixture(root)) {
            String prior = fixture.coordinator.index(root).generationId();
            Path manifest = IndexingCoordinator.manifestPath(root);
            Path snapshot = IndexingCoordinator.graphSnapshotPath(root);
            Path cache = FileFactCache.cachePath(fixture.workspace());
            byte[] manifestBefore = Files.readAllBytes(manifest);
            byte[] snapshotBefore = Files.readAllBytes(snapshot);
            byte[] cacheBefore = Files.readAllBytes(cache);
            fixture.editAlpha("updatedAlpha");
            arm(fixture, fromArtifactExtractor);

            var attempt = fixture.service.indexProject(root);

            assertThat(attempt.freshness()).isEqualTo("FAILED");
            assertThat(attempt.diagnostics()).extracting(Diagnostic::code)
                    .contains("fixture.analysis_aborted").doesNotContain("index.extractor_failed");
            assertThat(fixture.search.currentGenerationId()).contains(prior);
            assertThat(fixture.search.getById(A).orElseThrow().summary()).contains("originalAlpha");
            assertThat(Files.readAllBytes(manifest)).isEqualTo(manifestBefore);
            assertThat(Files.readAllBytes(snapshot)).isEqualTo(snapshotBefore);
            assertThat(Files.readAllBytes(cache)).isEqualTo(cacheBefore);
            assertThat(fixture.graphIds()).containsExactlyInAnyOrder(A, B);
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void backgroundAbortUsesTheExistingFailureEnvelope(boolean fromArtifactExtractor) throws Exception {
        try (var fixture = new GenerationFixture(root);
                var jobs = new AsyncIndexingCoordinator(new AsyncIndexJobStore(), new IndexWriterLock(),
                        (project, force, owner) -> {
                            var manifest = fixture.coordinator.index(project, force, owner);
                            return new AsyncIndexingCoordinator.IndexResult(manifest.generationId(),
                                    manifest.generationId(), manifest.diagnostics(), null);
                        }, Clock.systemUTC(), 1, ManifestFreshnessProbe.NONE)) {
            arm(fixture, fromArtifactExtractor);

            var accepted = jobs.submit(root, false, 0);
            io.effective.retrieval.core.runtime.testsupport.AwaitUntil.awaitUntil(
                    () -> jobs.status(root).state() == AsyncIndexState.FAILED, Duration.ofSeconds(5));
            var failed = jobs.status(root);

            assertThat(failed.jobId()).isEqualTo(accepted.jobId());
            assertThat(failed.artifactGenerationId()).isNull();
            assertThat(failed.graphGenerationId()).isNull();
            assertThat(failed.diagnostics()).extracting(Diagnostic::code)
                    .contains("fixture.analysis_aborted").doesNotContain("index.job_failed");
            assertThat(IndexingCoordinator.manifestPath(root)).doesNotExist();
            assertThat(FileFactCache.cachePath(fixture.workspace())).doesNotExist();
        }
    }

    @Test
    void projectInputsLinkFailureCannotRepublishPriorLinksWithChangedArtifacts() throws Exception {
        try (var fixture = new GenerationFixture(root)) {
            fixture.projectInputs = true;
            String prior = fixture.coordinator.index(root).generationId();
            var snapshot = IndexingCoordinator.graphSnapshotPath(root);
            byte[] priorGraph = Files.readAllBytes(snapshot);
            fixture.editAlpha("changedAlpha");
            fixture.abortLinks = new IllegalStateException("Projection stopped");

            var attempt = fixture.service.indexProject(root);

            assertThat(attempt.freshness()).isEqualTo("FAILED");
            assertThat(attempt.artifactGenerationId()).isEqualTo(prior);
            assertThat(attempt.diagnostics()).extracting(Diagnostic::code)
                    .contains("index.link_extraction_refused").doesNotContain("index.extractor_failed");
            assertThat(fixture.search.getById(A).orElseThrow().summary()).contains("originalAlpha");
            assertThat(Files.readAllBytes(snapshot)).isEqualTo(priorGraph);
        }
    }

    @Test
    void ordinaryFirstExtractorFailureStillPublishesSurvivors() throws Exception {
        try (var fixture = new GenerationFixture(root)) {
            fixture.failAlpha = true;

            var manifest = fixture.coordinator.index(root);

            assertThat(manifest.diagnostics()).extracting(Diagnostic::code)
                    .contains("index.artifact_extraction_incomplete");
            assertThat(fixture.graphIds()).containsExactly(B);
            assertThat(fixture.search.getById(A)).isEmpty();
        }
    }

    @Test
    void ordinaryRefreshFailureStillPreservesServingFacts() throws Exception {
        try (var fixture = new GenerationFixture(root)) {
            var before = fixture.coordinator.index(root);
            fixture.editAlpha("updatedAlpha");
            fixture.failAlpha = true;

            var attempt = fixture.service.indexProject(root);

            assertThat(attempt.freshness()).isEqualTo("FAILED");
            assertThat(attempt.diagnostics()).extracting(Diagnostic::code)
                    .contains("index.artifact_extraction_refused");
            assertThat(fixture.search.currentGenerationId()).contains(before.generationId());
            assertThat(fixture.graphIds()).containsExactlyInAnyOrder(A, B);
        }
    }

    private void arm(GenerationFixture fixture, boolean artifacts) {
        var abort = new IndexingAbort(new Diagnostic("fixture.analysis_aborted", DiagnosticSeverity.ERROR,
                "Fixture stopped analysis.", List.of(A), GenerationFixture.ALPHA, List.of(),
                "Retry the fixture.", "fixture", GenerationFixture.PLUGIN, Map.of("reason", "cancelled")));
        if (artifacts) {
            fixture.abortArtifacts = abort;
        } else {
            fixture.abortLinks = abort;
        }
    }
}
