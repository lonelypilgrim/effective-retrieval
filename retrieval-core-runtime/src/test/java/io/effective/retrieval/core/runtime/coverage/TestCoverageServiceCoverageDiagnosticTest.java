package io.effective.retrieval.core.runtime.coverage;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.IndexDiagnosticCodes;
import io.effective.retrieval.core.api.model.TestCoverageDiagnosticCodes;
import io.effective.retrieval.core.runtime.index.CoverageFixtures;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 345 (T067/T070, FR-025) — the coverage surface repeats the index-state surface's explanation
 * for a zero-artifact generation instead of returning a bare not-indexed envelope.
 *
 * <p><b>Research D22's "no new plumbing" is refuted twice, and the second refutation is the one that
 * matters.</b> The obvious implementation — widen {@code TestCoverageService.recallSignals}' filter to
 * admit {@code index.coverage_violation} — cannot work, because that filter reads
 * {@code manifest.diagnostics()} and the four coverage codes are NEVER written there: under the
 * single-producer pin {@code CoverageVerdictEvaluator} builds them at SERVE time from the persisted
 * census and they are overlaid on the status, never persisted. A widened filter would have matched
 * nothing, compiled, passed review and shipped as dead code. The diagnostics must be produced here, by
 * the one producer allowed to build them.
 *
 * <p>The first refutation is the one T067 states: {@code isRecallIncompleteSignal} is a
 * {@code .recall_incomplete} suffix match the coverage code cannot satisfy, and the read model's
 * recall-signal parameter is a boolean latch rather than a carrier — so routing the coverage ERROR
 * through it would raise feature 259's unrelated caveat. Both cells below assert the caveat did NOT
 * fire, which is what makes "the diagnostic is present" a real assertion rather than a green light for
 * a fix that corrupts a neighbouring feature.
 */
class TestCoverageServiceCoverageDiagnosticTest {

    private static final String ALPHA = "coverage-alpha";

    /** A real index run of the headline fixture: matched files, zero artifacts, INVALID. */
    private static IndexingManifest indexWholeIndexZero(Path root) {
        CoverageFixtures.copyFixture("whole-index-zero", root);
        return CoverageFixtures.coordinator(
                        CoverageFixtures.readingFrom(ALPHA, List.of("*.java"), "src/main/java"))
                .index(root);
    }

    /** A real index run that publishes artifacts — the one-variable control. */
    private static IndexingManifest indexHealthy(Path root) {
        CoverageFixtures.copyFixture("whole-index-zero", root);
        // The ONLY change from the cell above: the extractor reads the directory the files are in.
        return CoverageFixtures.coordinator(
                        CoverageFixtures.readingFrom(ALPHA, List.of("*.java"), "app/domain"))
                .index(root);
    }

    private static TestCoverageView coverage(Path root) {
        return new TestCoverageService().coverage(root, "java.method:app.domain.Order#total()",
                new GraphSnapshotStore(), new IndexingManifestStore());
    }

    @Test
    void aZeroArtifactGenerationCarriesTheIndexStateExplanationAndIsIndexed(@TempDir Path root) {
        IndexingManifest manifest = indexWholeIndexZero(root);
        assertThat(manifest.artifactCount()).isZero();

        TestCoverageView view = coverage(root);

        // FR-024: indexed, not `test_coverage.not_indexed`.
        assertThat(view.status()).isEqualTo(TestCoverageView.STATUS_OK);
        // FR-025: the exact code the index-state surface publishes for the same generation.
        assertThat(view.diagnostics()).extracting(Diagnostic::code)
                .contains(IndexDiagnosticCodes.COVERAGE_VIOLATION,
                        TestCoverageDiagnosticCodes.GENERATION_EMPTY);
        // ...and feature 259's caveat did NOT fire. A widen that promoted the coverage ERROR into the
        // recall-signal latch would pass the assertion above and silently corrupt this one.
        assertThat(view.diagnostics()).extracting(Diagnostic::code)
                .doesNotContain(TestCoverageDiagnosticCodes.RECALL_LOWER_BOUND);
    }

    @Test
    void theViolationMessageCarriesTheCensusFigureItWasConstructedWith(@TempDir Path root) {
        indexWholeIndexZero(root);

        Diagnostic carried = coverage(root).diagnostics().stream()
                .filter(d -> IndexDiagnosticCodes.COVERAGE_VIOLATION.equals(d.code()))
                .findFirst().orElseThrow();

        // FR-033: the figure is in the message at CONSTRUCTION time and this surface copies rather than
        // rewrites, so an agent reading the coverage surface alone still learns how much was indexed.
        assertThat(carried.message()).contains("0 of 3 file(s)");
        assertThat(carried.details())
                .containsEntry(IndexDiagnosticCodes.COVERAGE_DETAIL_DENOMINATOR, 3)
                .containsEntry(IndexDiagnosticCodes.COVERAGE_DETAIL_NUMERATOR, 0);
    }

    @Test
    void aHealthyGenerationCarriesNoCoverageDiagnosticAtAll(@TempDir Path root) {
        // The one-variable control: identical fixture, identical plugin id and type domain; only the
        // extractor's read scope differs. Without it, the cells above prove only that SOMETHING is
        // appended to every view.
        IndexingManifest manifest = indexHealthy(root);
        assertThat(manifest.artifactCount()).isPositive();

        TestCoverageView view = coverage(root);

        assertThat(view.diagnostics()).extracting(Diagnostic::code)
                .doesNotContain(IndexDiagnosticCodes.COVERAGE_VIOLATION,
                        TestCoverageDiagnosticCodes.GENERATION_EMPTY,
                        TestCoverageDiagnosticCodes.RECALL_LOWER_BOUND);
    }

    @Test
    void anAbsentManifestYieldsNoAnswerRatherThanANotIndexedOne(@TempDir Path root) {
        // This cell asserted the OPPOSITE in its first draft — that an absent manifest is NOT_INDEXED,
        // because RetrievalService.status() reports NOT_INDEXED for a manifest-less project and FR-024
        // demands the two surfaces agree. It was green, and it was wrong: McpCliParityTest saves a graph
        // snapshot with no manifest at all and has always read `ok` with real coverage entries there.
        // The manifest is one of the things that can be bound, not the definition of bound, so its
        // absence is the absence of an ANSWER and the binding rule supplies one. Recorded as a cell
        // rather than a comment because a green assertion I wrote to match my own implementation is
        // exactly how the wrong rule survives review.
        indexWholeIndexZero(root);
        java.nio.file.Path manifestPath =
                io.effective.retrieval.core.runtime.index.IndexingCoordinator.manifestPath(root);
        assertThat(manifestPath.toFile().delete()).isTrue();

        assertThat(TestCoverageService.indexState(root, new IndexingManifestStore()))
                .isEqualTo(IndexStateSignal.UNKNOWN);
        // Bound by the snapshot, so still indexed — and with no manifest there is no explanation to give.
        assertThat(coverage(root).status()).isEqualTo(TestCoverageView.STATUS_OK);
        assertThat(coverage(root).diagnostics()).extracting(Diagnostic::code)
                .doesNotContain(IndexDiagnosticCodes.COVERAGE_VIOLATION);
    }

    @Test
    void anUnreadableManifestIsIncompatibleAndOverridesAReadableSnapshot(@TempDir Path root)
            throws java.io.IOException {
        // The one case where positive knowledge DOES override the binding: the on-disk index cannot be
        // read. One variable apart from the cell above — the manifest is corrupt rather than gone.
        indexWholeIndexZero(root);
        java.nio.file.Path manifestPath =
                io.effective.retrieval.core.runtime.index.IndexingCoordinator.manifestPath(root);
        java.nio.file.Files.writeString(manifestPath, "{ this is not a manifest");

        assertThat(TestCoverageService.indexState(root, new IndexingManifestStore()).aggregate())
                .isEqualTo("INCOMPATIBLE");
        assertThat(coverage(root).status()).isEqualTo(TestCoverageView.STATUS_NOT_INDEXED);
    }

    @Test
    void withoutManifestScopeTheSignalIsUnknownAndTheBindingDecides(@TempDir Path root) {
        // The three-argument service overload has no manifest store. FR-024 still has to be answered, and
        // the deliberate default is the BINDING: a snapshot that loaded and carries a generation id is a
        // bound generation. Pinned here because the alternative default ("not indexed") would silently
        // re-open the disagreement on every caller that omits the store.
        indexWholeIndexZero(root);

        assertThat(TestCoverageService.indexState(root, null)).isEqualTo(IndexStateSignal.UNKNOWN);
        assertThat(TestCoverageService.indexState(null, new IndexingManifestStore()))
                .isEqualTo(IndexStateSignal.UNKNOWN);

        TestCoverageView view = new TestCoverageService().coverage(root,
                "java.method:app.domain.Order#total()", new GraphSnapshotStore());

        // Indexed by the binding rule — but with no manifest in scope there is no diagnostic to repeat.
        assertThat(view.status()).isEqualTo(TestCoverageView.STATUS_OK);
        assertThat(view.diagnostics()).extracting(Diagnostic::code)
                .contains(TestCoverageDiagnosticCodes.GENERATION_EMPTY)
                .doesNotContain(IndexDiagnosticCodes.COVERAGE_VIOLATION);
    }
}
