package io.effective.retrieval.core.runtime.review;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.review.CoverageRef;
import io.effective.retrieval.core.api.model.review.CoverageSection;
import io.effective.retrieval.core.api.model.review.ReviewControls;
import io.effective.retrieval.core.api.model.review.ReviewExecution;
import io.effective.retrieval.core.api.model.review.ReviewPacket;
import io.effective.retrieval.core.api.model.review.ReviewTarget;
import io.effective.retrieval.core.api.model.review.TargetKind;
import io.effective.retrieval.core.runtime.coverage.TestCoverageReadModel;
import io.effective.retrieval.core.runtime.structure.ArtifactStructureService;
import io.effective.retrieval.core.runtime.structure.StructureProviderRegistry;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Feature 334 US2 (FR-009..FR-012, FR-015) — the review packet's covering tests carry their evidence kind,
 * are ordered call-evidence first, and report the coverage view's true split.
 *
 * <p>The defect this pins: {@code ReviewContextAssembler.coverage} mapped already-ordered coverage entries
 * into {@code CoverageRef} — a record with NO evidence-kind field — and then re-sorted by
 * {@code confidenceRank → artifactId}, discarding the distinction the read model had established. Naming-only
 * entries are always {@code HEURISTIC} and call-evidence entries MAY be, so at equal confidence the
 * per-section cap could retain a name match over a test that actually calls the code, and the reviewer could
 * not tell them apart at all.
 *
 * <p><b>Fixture design, and why it can fail.</b> The naming-only test id sorts ALPHABETICALLY FIRST and both
 * entries are {@code HEURISTIC}, so the pre-334 {@code confidenceRank → artifactId} sort put the name match
 * ahead. Only the evidence-kind key produces the asserted order — an id ordering alone would have made these
 * tests pass before the change. The ordering and cap tests were observed RED against the unmodified tree.
 */
class ReviewCoverageTierTest {

    private static final String SUBJECT = "java.method:subject";
    /** Sorts first alphabetically; naming-only, so it must nonetheless rank LAST. */
    private static final String NAMING_TEST = "test.junit.method:AlphaNameTest#t";
    /** Sorts last alphabetically; call-evidence, so it must nonetheless rank FIRST. */
    private static final String CALL_TEST = "test.junit.method:ZuluCallTest#t";

    // ===== T020/T021: ordering and cap retention (RED-FIRST — compile against the unmodified tree) =====

    @Test
    void callEvidenceCoveringTestsAreOrderedAheadOfNameMatchesAtEqualConfidence() {
        CoverageSection cov = coverage(packet(mixedEvidenceGraph(), controls(25)));

        assertThat(cov.coveringTests()).extracting(CoverageRef::artifactId)
                .containsExactly(CALL_TEST, NAMING_TEST);
        // Both are HEURISTIC: confidence cannot be what produced this order.
        assertThat(cov.coveringTests()).extracting(CoverageRef::confidence)
                .containsExactly(Confidence.HEURISTIC, Confidence.HEURISTIC);
    }

    @Test
    void aPerSectionCapOfOneRetainsTheCallEvidenceTestNotTheNameMatch() {
        CoverageSection cov = coverage(packet(mixedEvidenceGraph(), controls(1)));

        assertThat(cov.coveringTests()).extracting(CoverageRef::artifactId).containsExactly(CALL_TEST);
        assertThat(cov.truncated()).isTrue();
        assertThat(cov.omittedCount()).isEqualTo(1);
    }

    // ===== T031: the labels and the counts =====

    @Test
    void eachCoveringTestCarriesItsEvidenceKindAndTheSectionCarriesTheSplit() {
        CoverageSection cov = coverage(packet(mixedEvidenceGraph(), controls(25)));

        assertThat(cov.coveringTests()).extracting(CoverageRef::evidenceKind)
                .containsExactly("call-evidence", "naming-only");
        assertThat(cov.callEvidenceCount()).isEqualTo(1);
        assertThat(cov.namingOnlyCount()).isEqualTo(1);
        assertThat(cov.coverageGap()).isFalse(); // one test DOES reach it.
    }

    // ===== T032: the counts come from the view's split, never from the retained list =====

    /**
     * FR-012 / TQ-011 — with the covering-test list trimmed to EMPTY, the counts must still report the
     * artifact's true coverage. A list-length implementation would report 0/0 here while
     * {@code coverageGap} still reported {@code true}: two fields of one object contradicting each other,
     * and a packet claiming "no coverage of any kind" about an artifact with three name matches.
     *
     * <p>Falsified during implementation by reimplementing the counts as {@code coveringTests().size()} and
     * observing this test go RED.
     */
    @Test
    void sectionCountsSurviveTrimmingToEmptyBecauseTheyComeFromTheCoverageView() {
        CoverageSection cov = coverage(packet(namingOnlyGraph(3), controls(0)));

        assertThat(cov.coveringTests()).isEmpty();
        assertThat(cov.callEvidenceCount()).isZero();
        assertThat(cov.namingOnlyCount()).isEqualTo(3);
        assertThat(cov.coverageGap()).isTrue();
        assertThat(cov.omittedCount()).isEqualTo(3);
    }

    /**
     * The SECOND count path, and it is a distinct one. The case above is trimmed by the per-section cap
     * inside the assembler; this one is trimmed by the TOTAL ITEM BUDGET, which rebuilds the section through
     * a different code path that must copy the counts through rather than recompute them from what it kept.
     * Falsifying only one of the two would leave the other free to report list lengths — the falsification
     * run found exactly that gap.
     */
    @Test
    void sectionCountsAlsoSurviveTheTotalItemBudgetRebuild() {
        ReviewControls budgetZero = new ReviewControls(List.of(), 1, Confidence.HEURISTIC, 0,
                ReviewControls.DEFAULT_MAX_RESPONSE_SIZE, ReviewControls.DEFAULT_PER_SECTION_CAP);
        CoverageSection cov = coverage(packet(namingOnlyGraph(3), budgetZero));

        assertThat(cov.coveringTests()).isEmpty();
        assertThat(cov.callEvidenceCount()).isZero();
        assertThat(cov.namingOnlyCount()).isEqualTo(3);
        assertThat(cov.coverageGap()).isTrue();
    }

    // ===== T023 (TQ-008): the gap indicator is untouched by this feature =====

    @Test
    void theGapIndicatorFiresForAllNamingOnlyCoverageAndSurvivesTrimming() {
        assertThat(coverage(packet(namingOnlyGraph(3), controls(25))).coverageGap()).isTrue();
        assertThat(coverage(packet(namingOnlyGraph(3), controls(0))).coverageGap()).isTrue();
    }

    @Test
    void theGapIndicatorStaysFalseWhenOneTestReachesTheSubjectByCallEvidence() {
        assertThat(coverage(packet(mixedEvidenceGraph(), controls(25))).coverageGap()).isFalse();
    }

    // ===== helpers =====

    private static ReviewControls controls(int perSectionCap) {
        // minConfidence=HEURISTIC so the HEURISTIC entries are not filtered before the ordering under test.
        return new ReviewControls(List.of(), 1, Confidence.HEURISTIC,
                ReviewControls.DEFAULT_MAX_CONTEXT_ITEMS, ReviewControls.DEFAULT_MAX_RESPONSE_SIZE,
                perSectionCap);
    }

    private static ReviewPacket packet(GraphSnapshot g, ReviewControls controls) {
        ReviewContextAssembler assembler = new ReviewContextAssembler(
                new ArtifactStructureService(new StructureProviderRegistry(List.of())),
                new TestCoverageReadModel(), new GraphTraversalService());
        return new AssembleReviewContextService(new TargetResolver(new ReviewTargetSearchStub()), assembler)
                .assembleFromSnapshot(g, "code-reviewer",
                        List.of(new ReviewTarget(SUBJECT, TargetKind.ARTIFACT_ID)), List.of(), controls,
                        ReviewExecution.defaults(), null);
    }

    private static CoverageSection coverage(ReviewPacket packet) {
        return packet.deterministic().targets().get(0).coverage();
    }

    /**
     * One call-evidence covering test and one naming-only covering test, BOTH {@code HEURISTIC}, with the
     * naming-only id sorting first.
     */
    private static GraphSnapshot mixedEvidenceGraph() {
        ReviewFixtures.Builder b = ReviewFixtures.builder();
        b.add(SUBJECT, "java.method", "subject", "Subject.java", 20, Confidence.EXACT);
        b.add(CALL_TEST, "test.junit.method", "zuluCall", "ZuluCallTest.java", 9, Confidence.EXACT);
        b.add(NAMING_TEST, "test.junit.method", "alphaName", "AlphaNameTest.java", 9, Confidence.EXACT);
        b.calls(CALL_TEST, SUBJECT, Confidence.HEURISTIC); // call evidence, deliberately HEURISTIC
        b.tests(NAMING_TEST, SUBJECT, Confidence.EXACT);   // naming-only entries are always HEURISTIC
        return b.build();
    }

    /** A subject covered ONLY by {@code count} name matches — no test reaches it. */
    private static GraphSnapshot namingOnlyGraph(int count) {
        ReviewFixtures.Builder b = ReviewFixtures.builder();
        b.add(SUBJECT, "java.method", "subject", "Subject.java", 20, Confidence.EXACT);
        for (int i = 0; i < count; i++) {
            String id = "test.junit.method:NameTest" + i + "#t";
            b.add(id, "test.junit.method", "name" + i, "NameTest" + i + ".java", 9, Confidence.EXACT);
            b.tests(id, SUBJECT, Confidence.EXACT);
        }
        return b.build();
    }
}
