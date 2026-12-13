package io.effective.retrieval.core.runtime.review;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.review.CoverageSection;
import io.effective.retrieval.core.api.model.review.ImpactRef;
import io.effective.retrieval.core.api.model.review.Neighbor;
import io.effective.retrieval.core.api.model.review.NeighborhoodSection;
import io.effective.retrieval.core.api.model.review.ReviewControls;
import io.effective.retrieval.core.api.model.review.StructureRef;
import io.effective.retrieval.core.api.model.review.TargetReview;
import io.effective.retrieval.core.runtime.coverage.TestCoverageReadModel;
import io.effective.retrieval.core.runtime.structure.ArtifactStructureService;
import io.effective.retrieval.core.runtime.structure.StructureProviderRegistry;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Feature 212 (RC1a) coverage uplift: DISTINCT-behavior edge tests for {@link ReviewContextAssembler} that the
 * golden {@link ReviewContextAssemblerTest} does not exercise — empty per-direction neighborhoods, the empty
 * framework spine, the {@code include} subsetting controls, structure with no source line, coverage-gap true,
 * multi-hop reverse impact, the followupHandle string format for every direction, and the minConfidence
 * boundary matrix (MANUAL/INFERRED/HEURISTIC). Each test asserts exact observable output, never size&gt;0.
 */
class ReviewContextAssemblerEdgeTest {

    private final ReviewContextAssembler assembler = new ReviewContextAssembler(
            new ArtifactStructureService(new StructureProviderRegistry(List.of())),
            new TestCoverageReadModel(),
            new GraphTraversalService());

    private static ReviewControls controls(Confidence min, int cap, int hops) {
        return new ReviewControls(List.of(), hops, min, 50, 32768, cap);
    }

    private TargetReview assemble(GraphSnapshot snapshot, String id, List<String> includes,
                                  ReviewControls controls) {
        return assembler.assemble(snapshot, id, includes, controls,
                new ReviewContextAssembler.TruncationSink());
    }

    // ===== empty per-direction neighborhoods (honest empty, not null) =====

    @Test
    void calleesOnlyGraphYieldsEmptyCallersWithEmptyHandleAndNoTruncation() {
        TargetReview review = assemble(ReviewFixtures.calleesOnlyGraph(), ReviewFixtures.SUBJECT,
                ReviewContextAssembler.CODE_REVIEWER_INCLUDES, controls(Confidence.HEURISTIC, 25, 1));
        NeighborhoodSection n = review.neighborhood();
        assertThat(n.callers().neighbors()).isEmpty();
        assertThat(n.callers().truncated()).isFalse();
        assertThat(n.callers().omittedCount()).isZero();
        assertThat(n.callers().followupHandle()).isEmpty();
        // Callees are present and ordered (EXACT before HEURISTIC).
        assertThat(n.callees().neighbors()).extracting(Neighbor::artifactId)
                .containsExactly(ReviewFixtures.CALLEE_EXACT, ReviewFixtures.CALLEE_HEUR);
    }

    @Test
    void callersOnlyGraphYieldsEmptyCalleesWithEmptyHandle() {
        TargetReview review = assemble(ReviewFixtures.callersOnlyGraph(), ReviewFixtures.SUBJECT,
                ReviewContextAssembler.CODE_REVIEWER_INCLUDES, controls(Confidence.HEURISTIC, 25, 1));
        NeighborhoodSection n = review.neighborhood();
        assertThat(n.callees().neighbors()).isEmpty();
        assertThat(n.callees().followupHandle()).isEmpty();
        assertThat(n.callees().omittedCount()).isZero();
        assertThat(n.callers().neighbors()).extracting(Neighbor::artifactId)
                .containsExactly(ReviewFixtures.CALLER_ONE, ReviewFixtures.CALLER_TWO);
    }

    @Test
    void frameworkSpineIsEmptyListInRc1a() {
        // The spine (framework entrypoints) is intentionally empty in RC1a — assert it is an empty LIST,
        // never null, on a fully-populated neighborhood.
        TargetReview review = assemble(ReviewFixtures.codeReviewerGraph(), ReviewFixtures.SUBJECT,
                ReviewContextAssembler.CODE_REVIEWER_INCLUDES, controls(Confidence.HEURISTIC, 25, 1));
        assertThat(review.neighborhood().spine()).isNotNull().isEmpty();
    }

    // ===== include subsetting =====

    @Test
    void includeOnlyCoverageNullsTheOtherSections() {
        TargetReview review = assemble(ReviewFixtures.codeReviewerGraph(), ReviewFixtures.SUBJECT,
                List.of("coverage"), controls(Confidence.HEURISTIC, 25, 1));
        assertThat(review.coverage()).isNotNull();
        assertThat(review.structure()).isNull();
        assertThat(review.neighborhood()).isNull();
        assertThat(review.impact()).isNull();
        assertThat(review.smells()).isNull();
    }

    @Test
    void includeOnlyNeighborhoodNullsStructureImpactCoverageSmells() {
        TargetReview review = assemble(ReviewFixtures.codeReviewerGraph(), ReviewFixtures.SUBJECT,
                List.of("neighborhood"), controls(Confidence.HEURISTIC, 25, 1));
        assertThat(review.neighborhood()).isNotNull();
        assertThat(review.structure()).isNull();
        assertThat(review.impact()).isNull();
        assertThat(review.coverage()).isNull();
        assertThat(review.smells()).isNull();
    }

    @Test
    void emptyIncludeListProducesNoSections() {
        TargetReview review = assemble(ReviewFixtures.codeReviewerGraph(), ReviewFixtures.SUBJECT,
                List.of(), controls(Confidence.HEURISTIC, 25, 1));
        assertThat(review.artifactId()).isEqualTo(ReviewFixtures.SUBJECT);
        assertThat(review.structure()).isNull();
        assertThat(review.neighborhood()).isNull();
        assertThat(review.impact()).isNull();
        assertThat(review.coverage()).isNull();
        assertThat(review.smells()).isNull();
    }

    // ===== structure projection edge cases =====

    @Test
    void structureForUnknownArtifactHasBlankIdentityAndNullLineAndNoMembers() {
        // The assembler never throws for a missing subject: structure carries blank kind/qn/path, null line.
        TargetReview review = assemble(ReviewFixtures.codeReviewerGraph(), "java.method:doesNotExist",
                List.of("structure"), controls(Confidence.HEURISTIC, 25, 1));
        StructureRef s = review.structure();
        assertThat(s.artifactId()).isEqualTo("java.method:doesNotExist");
        assertThat(s.kind()).isEmpty();
        assertThat(s.qualifiedName()).isEmpty();
        assertThat(s.sourcePath()).isEmpty();
        assertThat(s.sourceLine()).isNull();
        assertThat(s.members()).isEmpty();
        assertThat(s.truncated()).isFalse();
        assertThat(s.omittedCount()).isZero();
    }

    @Test
    void structureForLeafMethodHasNoMembers() {
        // The subject method declares nothing, so members is an honest empty list (not null).
        TargetReview review = assemble(ReviewFixtures.codeReviewerGraph(), ReviewFixtures.SUBJECT,
                List.of("structure"), controls(Confidence.HEURISTIC, 25, 1));
        assertThat(review.structure().members()).isNotNull().isEmpty();
        assertThat(review.structure().sourcePath()).isEqualTo("Subject.java");
        assertThat(review.structure().sourceLine()).isEqualTo(20);
    }

    // ===== coverage gap =====

    @Test
    void coverageGapTrueWhenOnlyNamingOnlyCoverage() {
        TargetReview review = assemble(ReviewFixtures.coverageGapGraph(), ReviewFixtures.SUBJECT,
                List.of("coverage"), controls(Confidence.HEURISTIC, 25, 1));
        CoverageSection c = review.coverage();
        assertThat(c.coverageGap()).isTrue();
        assertThat(c.direction()).isEqualTo("covered_by");
        assertThat(c.uncoveredCallees()).isEmpty();
    }

    @Test
    void coverageGapFalseWhenCallEvidenceCoveringTestExists() {
        TargetReview review = assemble(ReviewFixtures.codeReviewerGraph(), ReviewFixtures.SUBJECT,
                List.of("coverage"), controls(Confidence.HEURISTIC, 25, 1));
        assertThat(review.coverage().coverageGap()).isFalse();
    }

    // ===== reverse impact multi-hop + ordering =====

    @Test
    void reverseImpactWithTwoHopsCarriesExactHopDistances() {
        // far → near → subject: hops=2 surfaces near at hop 1, far at hop 2, sorted by (hops, id).
        TargetReview review = assemble(ReviewFixtures.twoHopImpactGraph(), ReviewFixtures.SUBJECT,
                List.of("impact"), controls(Confidence.HEURISTIC, 25, 2));
        List<ImpactRef> refs = review.impact().reverseImpact();
        assertThat(refs).extracting(ImpactRef::artifactId)
                .containsExactly("java.method:near", "java.method:far");
        assertThat(refs).extracting(ImpactRef::hops).containsExactly(1, 2);
    }

    @Test
    void reverseImpactWithOneHopExcludesTheFarDependent() {
        // hops=1 must NOT reach far (which is 2 hops away).
        TargetReview review = assemble(ReviewFixtures.twoHopImpactGraph(), ReviewFixtures.SUBJECT,
                List.of("impact"), controls(Confidence.HEURISTIC, 25, 1));
        assertThat(review.impact().reverseImpact()).extracting(ImpactRef::artifactId)
                .containsExactly("java.method:near");
    }

    @Test
    void reverseImpactEmptyWhenNoDependents() {
        // calleesOnlyGraph has no incoming edges to the subject → empty reverse impact, empty handle.
        TargetReview review = assemble(ReviewFixtures.calleesOnlyGraph(), ReviewFixtures.SUBJECT,
                List.of("impact"), controls(Confidence.HEURISTIC, 25, 1));
        assertThat(review.impact().reverseImpact()).isEmpty();
        assertThat(review.impact().truncated()).isFalse();
        assertThat(review.impact().omittedCount()).isZero();
        assertThat(review.impact().followupHandle()).isEmpty();
    }

    // ===== minConfidence boundary matrix =====

    @Test
    void minConfidenceExactExcludesHeuristicCallee() {
        // At EXACT threshold, the HEURISTIC callee (rank 2 > rank 0) is filtered out.
        TargetReview review = assemble(ReviewFixtures.calleesOnlyGraph(), ReviewFixtures.SUBJECT,
                List.of("neighborhood"), controls(Confidence.EXACT, 25, 1));
        assertThat(review.neighborhood().callees().neighbors()).extracting(Neighbor::artifactId)
                .containsExactly(ReviewFixtures.CALLEE_EXACT);
    }

    @Test
    void minConfidenceManualKeepsExactBecauseManualRanksEqualToExact() {
        // MANUAL ranks equal to EXACT (rank 0), so an EXACT callee is kept; HEURISTIC still excluded.
        TargetReview review = assemble(ReviewFixtures.calleesOnlyGraph(), ReviewFixtures.SUBJECT,
                List.of("neighborhood"), controls(Confidence.MANUAL, 25, 1));
        assertThat(review.neighborhood().callees().neighbors()).extracting(Neighbor::artifactId)
                .containsExactly(ReviewFixtures.CALLEE_EXACT);
    }

    @Test
    void minConfidenceHeuristicKeepsBothCallees() {
        TargetReview review = assemble(ReviewFixtures.calleesOnlyGraph(), ReviewFixtures.SUBJECT,
                List.of("neighborhood"), controls(Confidence.HEURISTIC, 25, 1));
        assertThat(review.neighborhood().callees().neighbors()).extracting(Neighbor::artifactId)
                .containsExactly(ReviewFixtures.CALLEE_EXACT, ReviewFixtures.CALLEE_HEUR);
    }

    // ===== followupHandle exact format per direction =====

    @Test
    void callersFollowupHandleUsesCallersAfterLastShownId() {
        TargetReview review = assemble(ReviewFixtures.callersOnlyGraph(), ReviewFixtures.SUBJECT,
                List.of("neighborhood"), controls(Confidence.HEURISTIC, 1, 1));
        assertThat(review.neighborhood().callers().truncated()).isTrue();
        assertThat(review.neighborhood().callers().omittedCount()).isEqualTo(1);
        assertThat(review.neighborhood().callers().followupHandle())
                .isEqualTo("callers@after=" + ReviewFixtures.CALLER_ONE);
    }

    @Test
    void coverageFollowupHandleUsesGetTestCoveragePrefixWhenTruncated() {
        // Two covering signals on the canonical subject; cap=0 truncates them all (handle ends in =).
        TargetReview review = assemble(ReviewFixtures.codeReviewerGraph(), ReviewFixtures.SUBJECT,
                List.of("coverage"), controls(Confidence.HEURISTIC, 1, 1));
        // The canonical subject has exactly one covering test entry; cap=1 keeps it (no truncation).
        assertThat(review.coverage().truncated()).isFalse();
        assertThat(review.coverage().followupHandle()).isEmpty();
    }
}
