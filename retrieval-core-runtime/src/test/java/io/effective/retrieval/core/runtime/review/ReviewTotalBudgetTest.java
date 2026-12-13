package io.effective.retrieval.core.runtime.review;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.review.Neighbor;
import io.effective.retrieval.core.api.model.review.ReviewControls;
import io.effective.retrieval.core.api.model.review.ReviewExecution;
import io.effective.retrieval.core.api.model.review.ReviewPacket;
import io.effective.retrieval.core.api.model.review.ReviewTarget;
import io.effective.retrieval.core.api.model.review.TargetKind;
import io.effective.retrieval.core.api.model.review.TargetReview;
import io.effective.retrieval.core.runtime.coverage.TestCoverageReadModel;
import io.effective.retrieval.core.runtime.structure.ArtifactStructureService;
import io.effective.retrieval.core.runtime.structure.StructureProviderRegistry;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Feature 212 (RC1a, I1): {@code maxContextItems} is a TOTAL item budget across the deterministic zone, on
 * top of the per-section caps (FR-013). These tests pin the EXACT behavior of
 * {@link ReviewContextAssembler#enforceTotalBudget}: when the per-section-capped sections sum to more than
 * {@code maxContextItems}, items are dropped lowest-keep-priority-first
 * (coverage.coveringTests &gt; callees &gt; callers &gt; impact &gt; members &gt; spine), the trimmed sections
 * carry honest {@code truncated}/{@code omittedCount}/{@code followupHandle}, and the whole packet reports
 * {@code meta.truncated=true} with a non-null {@code meta.cursor}. A control case (total &le; budget) trims
 * nothing.
 *
 * <p>The canonical SUBJECT body (minConfidence=HEURISTIC, perSectionCap=25) carries: coveringTests=1,
 * callees=2 (calleeExact, calleeHeur), callers=4 (callerOne, callerTwo, dependent, coversSubject — every
 * incoming {@code calls} edge), reverseImpact=4 (the same four incoming dependents at hop 1), members=0,
 * spine=0 → 11 items total.
 */
class ReviewTotalBudgetTest {

    private AssembleReviewContextService service() {
        ReviewContextAssembler assembler = new ReviewContextAssembler(
                new ArtifactStructureService(new StructureProviderRegistry(List.of())),
                new TestCoverageReadModel(),
                new GraphTraversalService());
        return new AssembleReviewContextService(new TargetResolver(new ReviewTargetSearchStub()), assembler);
    }

    private static ReviewTarget byId(String id) {
        return new ReviewTarget(id, TargetKind.ARTIFACT_ID);
    }

    private ReviewPacket run(GraphSnapshot snapshot, ReviewControls controls) {
        return service().assembleFromSnapshot(snapshot, "code-reviewer",
                List.of(byId(ReviewFixtures.SUBJECT)), List.of(), controls, ReviewExecution.defaults(), null);
    }

    private static int itemTotal(TargetReview r) {
        return r.coverage().coveringTests().size()
                + r.coverage().uncoveredCallees().size()
                + r.neighborhood().callees().neighbors().size()
                + r.neighborhood().callers().neighbors().size()
                + r.impact().reverseImpact().size()
                + r.structure().members().size()
                + r.neighborhood().spine().size();
    }

    // ===== over-budget: keep-priority trim =====

    @Test
    void totalBudgetTrimsLowestPrioritySectionsFirstWithHonestTruncation() {
        // perSectionCap=25 (no per-section trim), minConfidence HEURISTIC (keep both callees), budget=4.
        // Total is 11 → keep highest-priority first:
        //   coveringTests(1) kept, callees(2) kept, callers(4)->keep 1 drop 3, impact(4)->drop 4, total=4.
        ReviewControls budget4 = new ReviewControls(List.of(), 1, Confidence.HEURISTIC, 4, 32768, 25);
        ReviewPacket packet = run(ReviewFixtures.codeReviewerGraph(), budget4);
        TargetReview body = packet.deterministic().targets().get(0);

        assertThat(itemTotal(body)).isEqualTo(4);

        // Highest-priority sections survive intact.
        assertThat(body.coverage().coveringTests()).hasSize(1);
        assertThat(body.coverage().truncated()).isFalse();
        assertThat(body.neighborhood().callees().neighbors()).extracting(Neighbor::artifactId)
                .containsExactly(ReviewFixtures.CALLEE_EXACT, ReviewFixtures.CALLEE_HEUR);
        assertThat(body.neighborhood().callees().truncated()).isFalse();

        // callers: partially trimmed (keep 1 of 4, drop 3) → honest truncation + handle. Callers are sorted
        // by (confidence-rank, artifactId); all EXACT, so callerOne (smallest id) is the single survivor.
        assertThat(body.neighborhood().callers().neighbors()).extracting(Neighbor::artifactId)
                .containsExactly(ReviewFixtures.CALLER_ONE);
        assertThat(body.neighborhood().callers().truncated()).isTrue();
        assertThat(body.neighborhood().callers().omittedCount()).isEqualTo(3);
        assertThat(body.neighborhood().callers().followupHandle())
                .isEqualTo("callers@after=" + ReviewFixtures.CALLER_ONE);

        // impact: fully trimmed (drop 4) → empty list, truncated, omittedCount=4, handle present (empty id).
        assertThat(body.impact().reverseImpact()).isEmpty();
        assertThat(body.impact().truncated()).isTrue();
        assertThat(body.impact().omittedCount()).isEqualTo(4);
        assertThat(body.impact().followupHandle()).isEqualTo("impact@after=");

        // Packet-level truncation + non-null cursor.
        assertThat(packet.meta().truncated()).isTrue();
        assertThat(packet.meta().cursor()).isNotNull();
    }

    @Test
    void totalBudgetExactlyAtTotalTrimsNothing() {
        // budget=11 == total → nothing trimmed.
        ReviewControls budget11 = new ReviewControls(List.of(), 1, Confidence.HEURISTIC, 11, 32768, 25);
        ReviewPacket packet = run(ReviewFixtures.codeReviewerGraph(), budget11);
        TargetReview body = packet.deterministic().targets().get(0);
        assertThat(itemTotal(body)).isEqualTo(11);
        assertThat(body.neighborhood().callers().truncated()).isFalse();
        assertThat(body.impact().truncated()).isFalse();
        assertThat(packet.meta().truncated()).isFalse();
        assertThat(packet.meta().cursor()).isNull();
    }

    // ===== control: under budget, nothing trimmed =====

    @Test
    void totalBudgetUnderBudgetLeavesEverySectionIntactAndPacketNotTruncated() {
        ReviewControls budget50 = new ReviewControls(List.of(), 1, Confidence.HEURISTIC, 50, 32768, 25);
        ReviewPacket packet = run(ReviewFixtures.codeReviewerGraph(), budget50);
        TargetReview body = packet.deterministic().targets().get(0);
        assertThat(itemTotal(body)).isEqualTo(11);
        assertThat(body.coverage().truncated()).isFalse();
        assertThat(body.neighborhood().callees().truncated()).isFalse();
        assertThat(body.neighborhood().callers().truncated()).isFalse();
        assertThat(body.impact().truncated()).isFalse();
        assertThat(packet.meta().truncated()).isFalse();
        assertThat(packet.meta().cursor()).isNull();
    }

    // ===== budget interacts with the per-section cap: per-section drops are reported once =====

    @Test
    void perSectionCapAndTotalBudgetCombineWithoutDoubleCountingOmissions() {
        // perSectionCap=1 trims callees(2->1), callers(4->1), impact(4->1) during assembly. Total after
        // per-section caps = coveringTests1 + callees1 + callers1 + impact1 = 4. budget=3 drops the 1
        // lowest-priority kept item (impact) → impact emptied; its omittedCount accrues BOTH the per-section
        // drop (3) and the global drop (1) = all 4 originals omitted.
        ReviewControls tight = new ReviewControls(List.of(), 1, Confidence.HEURISTIC, 3, 32768, 1);
        ReviewPacket packet = run(ReviewFixtures.codeReviewerGraph(), tight);
        TargetReview body = packet.deterministic().targets().get(0);
        assertThat(itemTotal(body)).isEqualTo(3);
        assertThat(body.impact().reverseImpact()).isEmpty();
        assertThat(body.impact().truncated()).isTrue();
        assertThat(body.impact().omittedCount()).isEqualTo(4);
        assertThat(packet.meta().truncated()).isTrue();
        assertThat(packet.meta().cursor()).isNotNull();
    }

    // ===== multi-target: budget spans targets; within a priority tier targets are visited in input order =====

    private ReviewPacket runMulti(GraphSnapshot snapshot, ReviewControls controls) {
        return service().assembleFromSnapshot(snapshot, "code-reviewer",
                List.of(byId(ReviewFixtures.SUBJECT), byId(ReviewFixtures.SUBJECT_TWO)), List.of(), controls,
                ReviewExecution.defaults(), null);
    }

    @Test
    void totalBudgetSpansAllTargetsTrimmingLowestPriorityAcrossThePacket() {
        // multiTargetGraph: SUBJECT and SUBJECT_TWO each have callees=1, callers=1, reverseImpact=1,
        // coveringTests=0 → 3 items each, 6 total. budget=4 keeps (per keep-priority across BOTH targets):
        //   callees: subject1 + two1 (rem 2); callers: subject1 + two1 (rem 0); impact: BOTH dropped.
        ReviewControls budget4 = new ReviewControls(List.of(), 1, Confidence.HEURISTIC, 4, 32768, 25);
        ReviewPacket packet = runMulti(ReviewFixtures.multiTargetGraph(), budget4);
        TargetReview first = packet.deterministic().targets().get(0);
        TargetReview second = packet.deterministic().targets().get(1);

        assertThat(itemTotal(first) + itemTotal(second)).isEqualTo(4);
        // Both targets keep their single callee and single caller (higher priority than impact).
        assertThat(first.neighborhood().callees().neighbors()).hasSize(1);
        assertThat(first.neighborhood().callers().neighbors()).hasSize(1);
        assertThat(second.neighborhood().callees().neighbors()).hasSize(1);
        assertThat(second.neighborhood().callers().neighbors()).hasSize(1);
        // Both targets' impact (lowest non-empty priority here) is fully dropped by the shared budget.
        assertThat(first.impact().reverseImpact()).isEmpty();
        assertThat(first.impact().truncated()).isTrue();
        assertThat(first.impact().omittedCount()).isEqualTo(1);
        assertThat(second.impact().reverseImpact()).isEmpty();
        assertThat(second.impact().truncated()).isTrue();
        assertThat(second.impact().omittedCount()).isEqualTo(1);
        assertThat(packet.meta().truncated()).isTrue();
        assertThat(packet.meta().cursor()).isNotNull();
    }

    @Test
    void totalBudgetGivesTheFirstInputTargetPriorityWithinAtieredCut() {
        // budget=5 of 6 total → exactly ONE item must drop, from the lowest priority tier (impact). Within
        // the impact tier targets are visited in INPUT order, so the FIRST target keeps its impact and the
        // SECOND target's impact is the one dropped.
        ReviewControls budget5 = new ReviewControls(List.of(), 1, Confidence.HEURISTIC, 5, 32768, 25);
        ReviewPacket packet = runMulti(ReviewFixtures.multiTargetGraph(), budget5);
        TargetReview first = packet.deterministic().targets().get(0);
        TargetReview second = packet.deterministic().targets().get(1);
        assertThat(itemTotal(first) + itemTotal(second)).isEqualTo(5);
        assertThat(first.impact().reverseImpact()).hasSize(1);
        assertThat(first.impact().truncated()).isFalse();
        assertThat(second.impact().reverseImpact()).isEmpty();
        assertThat(second.impact().truncated()).isTrue();
        assertThat(second.impact().omittedCount()).isEqualTo(1);
    }

    @Test
    void totalBudgetOfOneKeepsOnlyTheSingleHighestPriorityItem() {
        // budget=1 against the canonical body (11 items) keeps ONLY the single coveringTest (top priority);
        // every other section is emptied and reports truncation.
        ReviewControls budget1 = new ReviewControls(List.of(), 1, Confidence.HEURISTIC, 1, 32768, 25);
        ReviewPacket packet = run(ReviewFixtures.codeReviewerGraph(), budget1);
        TargetReview body = packet.deterministic().targets().get(0);
        assertThat(itemTotal(body)).isEqualTo(1);
        assertThat(body.coverage().coveringTests()).hasSize(1);
        assertThat(body.coverage().truncated()).isFalse();
        assertThat(body.neighborhood().callees().neighbors()).isEmpty();
        assertThat(body.neighborhood().callees().truncated()).isTrue();
        assertThat(body.neighborhood().callers().neighbors()).isEmpty();
        assertThat(body.neighborhood().callers().truncated()).isTrue();
        assertThat(body.impact().reverseImpact()).isEmpty();
        assertThat(body.impact().truncated()).isTrue();
        assertThat(packet.meta().truncated()).isTrue();
        assertThat(packet.meta().cursor()).isNotNull();
    }

    @Test
    void fullyTrimmedCallersSectionEmitsHandleWithEmptyAfterId() {
        // budget=1 empties callers entirely; the followupHandle still reuses the per-section format with an
        // empty after-id (the kept list is empty), and omittedCount accounts for ALL original callers.
        ReviewControls budget1 = new ReviewControls(List.of(), 1, Confidence.HEURISTIC, 1, 32768, 25);
        ReviewPacket packet = run(ReviewFixtures.codeReviewerGraph(), budget1);
        TargetReview body = packet.deterministic().targets().get(0);
        assertThat(body.neighborhood().callers().neighbors()).isEmpty();
        assertThat(body.neighborhood().callers().followupHandle()).isEqualTo("callers@after=");
        assertThat(body.neighborhood().callers().omittedCount()).isEqualTo(4);
    }

    @Test
    void totalBudgetTrimDoesNotReorderSurvivingItems() {
        // The two callees are sorted (calleeExact, calleeHeur). With budget=3 callees survive intact and
        // keep that exact order — the budget trim never reorders survivors.
        ReviewControls budget3 = new ReviewControls(List.of(), 1, Confidence.HEURISTIC, 3, 32768, 25);
        ReviewPacket packet = run(ReviewFixtures.codeReviewerGraph(), budget3);
        TargetReview body = packet.deterministic().targets().get(0);
        assertThat(body.neighborhood().callees().neighbors()).extracting(Neighbor::artifactId)
                .containsExactly(ReviewFixtures.CALLEE_EXACT, ReviewFixtures.CALLEE_HEUR);
    }
}
