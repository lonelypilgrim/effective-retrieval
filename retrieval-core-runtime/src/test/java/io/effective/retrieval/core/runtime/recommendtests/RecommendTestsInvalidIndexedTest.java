package io.effective.retrieval.core.runtime.recommendtests;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.IndexDiagnosticCodes;
import io.effective.retrieval.core.runtime.coverage.IndexStateSignal;
import io.effective.retrieval.core.runtime.coverage.TestCoverageService;
import io.effective.retrieval.core.runtime.coverage.TestCoverageView;
import io.effective.retrieval.core.runtime.index.CoverageFixtures;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 345 (T065, **A6** half one) — {@code recommend_tests} treats a bound zero-artifact
 * {@code INVALID} generation as INDEXED, and repeats the index-state surface's explanation for it.
 *
 * <p>Research D22's note applies literally here: three of the four call sites
 * ({@code RecommendTestsReadModel} {@code :166}, {@code :175}, {@code :640}) delegate through the
 * TWO-argument coverage overload, which carries no signals and no manifest. FR-024 is what makes those
 * agree — the two-argument overload's deliberate default is snapshot classification, so a snapshot that
 * loaded and carries a generation id is bound whatever its artifact count. The FR-025 diagnostic rides
 * only the manifest-scoped seam ({@code RecommendTestsService}), and both halves are asserted below
 * rather than assumed from one.
 */
class RecommendTestsInvalidIndexedTest {

    private static final String ALPHA = "coverage-alpha";
    private static final String SUBJECT = "java.method:app.domain.Order#total()";

    private static IndexingManifest indexWholeIndexZero(Path root) {
        CoverageFixtures.copyFixture("whole-index-zero", root);
        return CoverageFixtures.coordinator(
                        CoverageFixtures.readingFrom(ALPHA, List.of("*.java"), "src/main/java"))
                .index(root);
    }

    @Test
    void theTwoArgumentOverloadTheReadModelDelegatesThroughReportsIndexed(@TempDir Path root) {
        // The call-site shape at RecommendTestsReadModel :166 / :175 / :640 — snapshot + id, nothing else.
        indexWholeIndexZero(root);
        var snapshot = new GraphSnapshotStore()
                .load(io.effective.retrieval.core.runtime.index.IndexingCoordinator.graphSnapshotPath(root));
        assertThat(snapshot.artifactCount()).isZero();

        TestCoverageView view =
                new io.effective.retrieval.core.runtime.coverage.TestCoverageReadModel()
                        .coverage(snapshot, SUBJECT);

        // FR-024's falsifier: `not_indexed` against a generation the index-state surface calls INVALID.
        assertThat(view.status()).isNotEqualTo(TestCoverageView.STATUS_NOT_INDEXED);
        assertThat(view.indexed()).isTrue();
    }

    @Test
    void theManifestScopedSeamAgreesAndDoesNotMislabelTheViolationAsARecallCaveat(@TempDir Path root) {
        // RecommendTestsService :70 — the ONE seam in this tool with the manifest in scope, and where
        // T065's "coverage diagnostic present" half was REFUTED: the only diagnostic carrier on
        // RecommendTestsResult is `recallDiagnostics`, rendered under that literal key on the MCP wire
        // (RecommendTestsTool.java:127). An index-coverage ERROR published there would tell an agent that
        // test RECALL is incomplete — a different claim about a different subsystem. This cell pins the
        // refutation so a later reader does not "fix" it by filling that field.
        indexWholeIndexZero(root);

        RecommendTestsResult result = new RecommendTestsService().recommend(root, List.of(SUBJECT), true,
                0, new GraphSnapshotStore(), new IndexingManifestStore());

        assertThat(result.ok()).isTrue();
        assertThat(result.recallDiagnostics()).extracting(Diagnostic::code)
                .doesNotContain(IndexDiagnosticCodes.COVERAGE_VIOLATION);
        // FR-025's obligation is discharged on the TEST-COVERAGE surface for the same generation.
        assertThat(new io.effective.retrieval.core.runtime.coverage.TestCoverageService()
                .coverage(root, SUBJECT, new GraphSnapshotStore(), new IndexingManifestStore())
                .diagnostics()).extracting(Diagnostic::code)
                .contains(IndexDiagnosticCodes.COVERAGE_VIOLATION);
    }

    @Test
    void aHealthyGenerationIsIndexedAndCarriesNoCoverageDiagnosticAnywhere(@TempDir Path root) {
        // The one-variable control: same fixture, same plugin, same declared type domain — only the
        // extractor's read scope changes, so the run publishes artifacts and nothing is demoted.
        CoverageFixtures.copyFixture("whole-index-zero", root);
        CoverageFixtures.coordinator(
                CoverageFixtures.readingFrom(ALPHA, List.of("*.java"), "app/domain")).index(root);

        RecommendTestsResult result = new RecommendTestsService().recommend(root, List.of(SUBJECT), true,
                0, new GraphSnapshotStore(), new IndexingManifestStore());

        assertThat(result.ok()).isTrue();
        assertThat(result.recallDiagnostics()).extracting(Diagnostic::code)
                .doesNotContain(IndexDiagnosticCodes.COVERAGE_VIOLATION);
        assertThat(new io.effective.retrieval.core.runtime.coverage.TestCoverageService()
                .coverage(root, SUBJECT, new GraphSnapshotStore(), new IndexingManifestStore())
                .diagnostics()).extracting(Diagnostic::code)
                .doesNotContain(IndexDiagnosticCodes.COVERAGE_VIOLATION);
    }

    @Test
    void withoutAManifestStoreTheToolStillAgreesOnIndexedButHasNothingToExplainWith(@TempDir Path root) {
        // The five-argument overload (no manifest store) is the pre-259 call shape and is still live.
        // Agreement on FR-024 must not depend on the caller opting in; the FR-025 diagnostic legitimately
        // does, because there is no manifest to read it from.
        indexWholeIndexZero(root);

        assertThat(TestCoverageService.indexState(root, null)).isEqualTo(IndexStateSignal.UNKNOWN);

        RecommendTestsResult result = new RecommendTestsService()
                .recommend(root, List.of(SUBJECT), true, 0, new GraphSnapshotStore());

        assertThat(result.ok()).isTrue();
        assertThat(result.recallDiagnostics()).extracting(Diagnostic::code)
                .doesNotContain(IndexDiagnosticCodes.COVERAGE_VIOLATION);
    }
}
