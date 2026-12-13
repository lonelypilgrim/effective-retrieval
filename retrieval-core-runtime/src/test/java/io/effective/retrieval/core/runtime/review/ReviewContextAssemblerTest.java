package io.effective.retrieval.core.runtime.review;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.review.CoverageRef;
import io.effective.retrieval.core.api.model.review.ImpactRef;
import io.effective.retrieval.core.api.model.review.MemberRef;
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
 * Feature 212 (RC1a, T015/T016): golden assembler tests for a {@code code-reviewer} packet on the synthetic
 * {@link ReviewFixtures} graph. Exact assertions on structure, neighborhood (confidence + file:line),
 * reverse-impact (file:line per ref), coverage, smells-empty, bounds/truncation, and minConfidence filtering.
 */
class ReviewContextAssemblerTest {

    private final ReviewContextAssembler assembler = new ReviewContextAssembler(
            new ArtifactStructureService(new StructureProviderRegistry(List.of())),
            new TestCoverageReadModel(),
            new GraphTraversalService());

    private TargetReview assembleSubject(ReviewControls controls) {
        GraphSnapshot snapshot = ReviewFixtures.codeReviewerGraph();
        return assembler.assemble(snapshot, ReviewFixtures.SUBJECT,
                ReviewContextAssembler.CODE_REVIEWER_INCLUDES, controls,
                new ReviewContextAssembler.TruncationSink());
    }

    @Test
    void structureProjectsTypeMembersSortedById() {
        // The type m.subject has no declares-children; use the containing type to assert member projection.
        GraphSnapshot snapshot = ReviewFixtures.codeReviewerGraph();
        TargetReview review = assembler.assemble(snapshot, ReviewFixtures.TYPE,
                ReviewContextAssembler.CODE_REVIEWER_INCLUDES, ReviewControls.defaults(),
                new ReviewContextAssembler.TruncationSink());

        StructureRef structure = review.structure();
        assertThat(structure.artifactId()).isEqualTo(ReviewFixtures.TYPE);
        assertThat(structure.kind()).isEqualTo("java.class");
        assertThat(structure.sourcePath()).isEqualTo("Subject.java");
        assertThat(structure.sourceLine()).isEqualTo(1);
        assertThat(structure.members()).extracting(MemberRef::artifactId)
                .containsExactly(ReviewFixtures.MEMBER_A, ReviewFixtures.MEMBER_B);
        assertThat(structure.members()).extracting(MemberRef::sourceLine).containsExactly(30, 40);
        assertThat(structure.truncated()).isFalse();
        assertThat(structure.omittedCount()).isZero();
    }

    @Test
    void neighborhoodCallersAndCalleesCarryConfidenceAndFileLine() {
        // HEURISTIC threshold so BOTH callees (incl. the HEURISTIC one) are present for the ordering check.
        ReviewControls controls = new ReviewControls(List.of(), 1, Confidence.HEURISTIC, 50, 32768, 25);
        TargetReview review = assembleSubject(controls);
        NeighborhoodSection n = review.neighborhood();

        // Callers (incoming `calls`): callerOne, callerTwo, dependent, and the test (it call-covers the
        // subject) — all EXACT, sorted by (rank, id).
        assertThat(n.callers().neighbors()).extracting(Neighbor::artifactId)
                .containsExactly(ReviewFixtures.CALLER_ONE, ReviewFixtures.CALLER_TWO,
                        ReviewFixtures.DEPENDENT, ReviewFixtures.TEST_COVER);
        assertThat(n.callers().neighbors()).extracting(Neighbor::confidence)
                .containsExactly(Confidence.EXACT, Confidence.EXACT, Confidence.EXACT, Confidence.EXACT);
        assertThat(n.callers().truncated()).isFalse();

        // Callees: calleeExact (EXACT, rank 0) before calleeHeur (HEURISTIC, rank 2).
        assertThat(n.callees().neighbors()).extracting(Neighbor::artifactId)
                .containsExactly(ReviewFixtures.CALLEE_EXACT, ReviewFixtures.CALLEE_HEUR);
        assertThat(n.callees().neighbors()).extracting(Neighbor::confidence)
                .containsExactly(Confidence.EXACT, Confidence.HEURISTIC);

        // file:line evidence on the first callee, taken from the calls-edge evidence (Link.java:7).
        List<Evidence> ev = n.callees().neighbors().get(0).evidence();
        assertThat(ev).hasSize(1);
        assertThat(ev.get(0).sourcePath()).isEqualTo("Link.java");
        assertThat(ev.get(0).lineStart()).isEqualTo(7);
    }

    @Test
    void reverseImpactRefsCarryFileLineFromArtifactLookup() {
        TargetReview review = assembleSubject(ReviewControls.defaults());
        List<ImpactRef> refs = review.impact().reverseImpact();
        // Reverse-impact = all incoming dependents at hop 1: the two callers, the dependent caller, AND the
        // covering test (an incoming `tests` edge is a dependent too). Sorted by (hops, artifactId).
        assertThat(refs).extracting(ImpactRef::artifactId)
                .containsExactly(ReviewFixtures.CALLER_ONE, ReviewFixtures.CALLER_TWO,
                        ReviewFixtures.DEPENDENT, ReviewFixtures.TEST_COVER);
        assertThat(refs).allSatisfy(r -> assertThat(r.hops()).isEqualTo(1));
        // dependent's evidence: file:line from its artifact (Dependent.java:5).
        ImpactRef dependent = refs.get(2);
        assertThat(dependent.evidence()).isNotEmpty();
        assertThat(dependent.evidence().get(0).sourcePath()).isEqualTo("Dependent.java");
        assertThat(dependent.evidence().get(0).lineStart()).isEqualTo(5);
    }

    @Test
    void coverageListsCoveringTestAndDirection() {
        TargetReview review = assembleSubject(ReviewControls.defaults());
        assertThat(review.coverage().direction()).isEqualTo("covered_by");
        assertThat(review.coverage().coveringTests()).extracting(CoverageRef::artifactId)
                .containsExactly(ReviewFixtures.TEST_COVER);
        assertThat(review.coverage().coveringTests().get(0).confidence()).isEqualTo(Confidence.EXACT);
        assertThat(review.coverage().coverageGap()).isFalse();
    }

    @Test
    void smellsSectionIsUnavailableWhenNoArchitectureIndexIsInjected() {
        // Feature 225 (AC8): the 5-arg assemble overload passes archIndex=null (facts genuinely unavailable),
        // so the smells section preserves the prior unavailable() contract — empty + detectorAvailable=false.
        TargetReview review = assembleSubject(ReviewControls.defaults());
        assertThat(review.smells().findings()).isEmpty();
        assertThat(review.smells().detectorAvailable()).isFalse();
    }

    @Test
    void smellsSectionRunsDetectorAndMarksAvailableWhenArchitectureIndexInjected() {
        // Feature 225 (AC6): when the architecture facts index IS injected (smells-including roles, critique
        // C1) the detector runs and the section is detectorAvailable=true. The subject is a degree-hub in this
        // tiny graph (acyclic module=root) → exactly one dependency.hub finding (afferent=5, efferent=2).
        GraphSnapshot snapshot = ReviewFixtures.codeReviewerGraph();
        TargetReview review = assembler.assemble(snapshot, ReviewFixtures.SUBJECT,
                ReviewContextAssembler.CODE_REVIEWER_INCLUDES, ReviewControls.defaults(),
                new ReviewContextAssembler.TruncationSink(), false,
                ArchitectureFactsIndex.of(snapshot));
        assertThat(review.smells().detectorAvailable()).isTrue();
        assertThat(review.smells().findings()).hasSize(1);
        assertThat(review.smells().findings().get(0).get("smellKind")).isEqualTo("dependency.hub");
        assertThat(review.smells().findings().get(0).get("artifactId")).isEqualTo(ReviewFixtures.SUBJECT);
    }

    @Test
    void perSectionCapTruncatesCalleesWithExactOmittedCountAndHandle() {
        ReviewContextAssembler.TruncationSink sink = new ReviewContextAssembler.TruncationSink();
        GraphSnapshot snapshot = ReviewFixtures.codeReviewerGraph();
        // cap=1: the subject has 2 callees, so 1 is omitted.
        ReviewControls controls = new ReviewControls(List.of(), 1, Confidence.HEURISTIC, 50, 32768, 1);
        TargetReview review = assembler.assemble(snapshot, ReviewFixtures.SUBJECT,
                ReviewContextAssembler.CODE_REVIEWER_INCLUDES, controls, sink);

        assertThat(review.neighborhood().callees().neighbors()).hasSize(1);
        assertThat(review.neighborhood().callees().truncated()).isTrue();
        assertThat(review.neighborhood().callees().omittedCount()).isEqualTo(1);
        assertThat(review.neighborhood().callees().followupHandle())
                .isEqualTo("callees@after=" + ReviewFixtures.CALLEE_EXACT);
        assertThat(sink.truncated()).isTrue();
    }

    @Test
    void minConfidenceInferredExcludesHeuristicCallee() {
        // Default minConfidence is INFERRED → the HEURISTIC callee is filtered out.
        TargetReview review = assembleSubject(ReviewControls.defaults());
        assertThat(review.neighborhood().callees().neighbors()).extracting(Neighbor::artifactId)
                .containsExactly(ReviewFixtures.CALLEE_EXACT);
    }

    @Test
    void minConfidenceHeuristicKeepsTheHeuristicCallee() {
        ReviewControls controls = new ReviewControls(List.of(), 1, Confidence.HEURISTIC, 50, 32768, 25);
        TargetReview review = assembleSubject(controls);
        assertThat(review.neighborhood().callees().neighbors()).extracting(Neighbor::artifactId)
                .contains(ReviewFixtures.CALLEE_HEUR);
    }

    @Test
    void structureMembersTruncateWithExactOmittedCount() {
        // cap=1 on the containing type (2 declared members) → 1 shown, 1 omitted.
        ReviewControls controls = new ReviewControls(List.of(), 1, Confidence.HEURISTIC, 50, 32768, 1);
        TargetReview review = assembler.assemble(ReviewFixtures.codeReviewerGraph(), ReviewFixtures.TYPE,
                ReviewContextAssembler.CODE_REVIEWER_INCLUDES, controls,
                new ReviewContextAssembler.TruncationSink());
        assertThat(review.structure().members()).extracting(MemberRef::artifactId)
                .containsExactly(ReviewFixtures.MEMBER_A);
        assertThat(review.structure().truncated()).isTrue();
        assertThat(review.structure().omittedCount()).isEqualTo(1);
    }

    @Test
    void reverseImpactTruncatesWithImpactFollowupHandle() {
        ReviewContextAssembler.TruncationSink sink = new ReviewContextAssembler.TruncationSink();
        ReviewControls controls = new ReviewControls(List.of(), 1, Confidence.HEURISTIC, 50, 32768, 2);
        TargetReview review = assembler.assemble(ReviewFixtures.codeReviewerGraph(), ReviewFixtures.SUBJECT,
                ReviewContextAssembler.CODE_REVIEWER_INCLUDES, controls, sink);
        // 4 reverse-impact dependents capped at 2 → 2 omitted, impact@after handle, sink truncated.
        assertThat(review.impact().reverseImpact()).hasSize(2);
        assertThat(review.impact().omittedCount()).isEqualTo(2);
        assertThat(review.impact().followupHandle()).startsWith("impact@after=");
        assertThat(sink.truncated()).isTrue();
    }

    @Test
    void calleeEnumerationHelperIsReusableAndConfidenceRanked() {
        // RC1b reuses enumerateNeighbors for uncoveredCallees — verify it returns ranked, deduped callees.
        ReviewControls controls = new ReviewControls(List.of(), 1, Confidence.HEURISTIC, 50, 32768, 25);
        var ranked = assembler.enumerateNeighbors(ReviewFixtures.codeReviewerGraph(),
                ReviewFixtures.SUBJECT, true, controls);
        assertThat(ranked).extracting(r -> r.neighbor().artifactId())
                .containsExactly(ReviewFixtures.CALLEE_EXACT, ReviewFixtures.CALLEE_HEUR);
    }

    @Test
    void uncoveredCalleesIsEmptyInRc1a() {
        TargetReview review = assembleSubject(ReviewControls.defaults());
        assertThat(review.coverage().uncoveredCallees()).isEmpty();
    }
}
