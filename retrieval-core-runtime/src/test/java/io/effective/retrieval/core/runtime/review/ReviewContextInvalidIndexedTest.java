package io.effective.retrieval.core.runtime.review;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.runtime.coverage.IndexStateSignal;
import io.effective.retrieval.core.runtime.coverage.TestCoverageReadModel;
import io.effective.retrieval.core.runtime.coverage.TestCoverageView;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Feature 345 (T066, **A6** half two) — {@code assemble_review_context} does not carry a second, private
 * answer to "is this generation indexed?".
 *
 * <p>Both of its coverage call sites ({@code ReviewContextAssembler.java:321} for the target and
 * {@code :362} for each examined callee) delegate through the TWO-argument
 * {@link TestCoverageReadModel#coverage(GraphSnapshot, String)} overload, and neither has a manifest in
 * scope. So FR-024 is answered here purely by the shared predicate's snapshot classification, and the
 * only way this tool can disagree with the index-state surface is by growing a boundness test of its
 * own. That is what the cells below make expensive.
 *
 * <p><b>What is deliberately NOT asserted:</b> FR-025's explanatory diagnostic. The assembler is handed
 * a {@code GraphSnapshot} and no {@code projectRoot} at either site, so there is no manifest to read the
 * diagnostic from — FR-025 binds the test-coverage surface, which does carry it
 * ({@code TestCoverageServiceCoverageDiagnosticTest}). Recorded here rather than left as a silent gap.
 */
class ReviewContextInvalidIndexedTest {

    private static final String SUBJECT = "java.method:subject";

    @Test
    void theOverloadBothReviewCallSitesUseReportsABoundZeroArtifactGenerationAsIndexed() {
        GraphSnapshot boundButEmpty = ReviewFixtures.builder().build();
        assertThat(boundButEmpty.artifactCount()).isZero();
        assertThat(boundButEmpty.graphGenerationId()).isNotBlank();

        TestCoverageView view = new TestCoverageReadModel().coverage(boundButEmpty, SUBJECT);

        // FR-024's falsifier for this surface. Before feature 345 this was `test_coverage.not_indexed`
        // while the index-state surface reported the same generation INVALID.
        assertThat(view.status()).isEqualTo(TestCoverageView.STATUS_OK);
        assertThat(view.indexed()).isTrue();
        assertThat(view.entries()).isEmpty();
    }

    @Test
    void anUnboundSnapshotIsStillNotIndexedAtTheSameSeam() {
        // The one-variable control. Without it the cell above establishes only that SOMETHING answers
        // "indexed", not that boundness is what decided it.
        assertThat(new TestCoverageReadModel().coverage(null, SUBJECT).status())
                .isEqualTo(TestCoverageView.STATUS_NOT_INDEXED);
        assertThat(IndexStateSignal.UNKNOWN.indexed(null)).isFalse();
    }

    @Test
    void thePopulatedGenerationPathIsByteIdenticalToBeforeTheChange() {
        // FR-029: this feature changes the answer for BOUND EMPTY generations only. A populated snapshot
        // with a resolvable subject and a real covering test must be untouched — same status, same
        // entries, same diagnostics — or US4 would have quietly rewritten every review packet.
        GraphSnapshot populated = populatedGraph();

        TestCoverageView view = new TestCoverageReadModel().coverage(populated, SUBJECT);

        assertThat(view.status()).isEqualTo(TestCoverageView.STATUS_OK);
        assertThat(view.entries()).extracting(TestCoverageView.CoverageEntry::targetId)
                .containsExactly("test.junit.method:CallTest#t");
        assertThat(view.diagnostics()).isEmpty();
    }

    @Test
    void anUnknownSubjectInAPopulatedGenerationIsStillNotIndexed() {
        // The branch must key on the GENERATION being empty, not on the subject failing to resolve. This
        // is the cell that fails if someone "simplifies" the new branch to `subject.isEmpty()`.
        assertThat(new TestCoverageReadModel().coverage(populatedGraph(), "java.method:absent").status())
                .isEqualTo(TestCoverageView.STATUS_NOT_INDEXED);
    }

    @Test
    void theAssemblerHoldsNoBoundnessVocabularyOfItsOwn() throws Exception {
        // The structural half of "one index state, one answer": the two call sites must keep delegating.
        // A re-derived `artifactCount() == 0` test inside the assembler would pass every behavioural cell
        // in this file and reintroduce the disagreement on the next refactor.
        String source = Files.readString(assemblerSource(), StandardCharsets.UTF_8);

        assertThat(source).doesNotContain("artifactCount() == 0");
        assertThat(source).doesNotContain("STATUS_NOT_INDEXED");
        // ...and both sites still go through the shared read model.
        assertThat(source).contains("coverageReadModel.coverage(snapshot, artifactId)");
        assertThat(source).contains("coverageReadModel.coverage(snapshot, calleeId)");
    }

    private static Path assemblerSource() {
        // Surefire runs with the MODULE directory as cwd; the second candidate covers consumption of this
        // module's test-jar from another module.
        return List.of(
                        Path.of("src/main/java/io/effective/retrieval/core/runtime/review/"
                                + "ReviewContextAssembler.java"),
                        Path.of("../retrieval-core-runtime/src/main/java/io/effective/retrieval/core/"
                                + "runtime/review/ReviewContextAssembler.java")).stream()
                .filter(Files::isRegularFile).findFirst()
                .orElseThrow(() -> new IllegalStateException(
                        "ReviewContextAssembler.java not found from " + Path.of("").toAbsolutePath()));
    }

    private static GraphSnapshot populatedGraph() {
        ReviewFixtures.Builder b = ReviewFixtures.builder();
        b.add(SUBJECT, "java.method", "subject", "Subject.java", 20, Confidence.EXACT);
        b.add("test.junit.method:CallTest#t", "test.junit.method", "t", "CallTest.java", 9,
                Confidence.EXACT);
        b.calls("test.junit.method:CallTest#t", SUBJECT, Confidence.EXACT);
        return b.build();
    }
}
