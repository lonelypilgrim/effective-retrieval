package io.effective.retrieval.core.runtime.review;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.review.CoverageRef;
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
 * Feature 334 US2 (FR-013/FR-014) — the packet's total-item budget stops spending its scarcest slot on a
 * mirage.
 *
 * <p>Covering tests are deliberately the LAST list dropped under budget pressure (features 212/213): they
 * are the reviewer's most valuable evidence. That valuation is true of a test that reaches the code and
 * false of a name match, so 334 splits the slot — call-evidence covering tests keep the top rank; naming-only
 * covering tests rank below the change's own structural facts (callers, callees, reverse impact) and above
 * generic structure and path listings.
 *
 * <p>Both differential tests were observed RED against the unmodified tree.
 */
class ReviewCoverageBudgetPriorityTest {

    private static final String SUBJECT = "java.method:subject";
    private static final String CALLER = "java.method:caller";
    private static final String CALLEE = "java.method:callee";
    private static final String NAMING_TEST = "test.junit.method:NameTest#t";
    private static final String CALL_TEST = "test.junit.method:CallTest#t";
    // Ids chosen so the two call-evidence entries sort A then B, and the name matches sort BETWEEN them
    // alphabetically — only the evidence-kind key can produce the asserted prefix.
    private static final String CALL_TEST_A = "test.junit.method:ACallTest#t";
    private static final String CALL_TEST_B = "test.junit.method:ZCallTest#t";

    /**
     * FR-013 — with room for exactly ONE item, a naming-only covering test must NOT be what the packet
     * keeps. Pre-334 the single slot went to the name match and the reviewer saw nothing about the change
     * itself; now it goes to the change's own callees.
     */
    @Test
    void aNamingOnlyCoveringTestDoesNotOutrankTheChangesOwnCallees() {
        TargetReview r = target(packet(namingOnlyCoverage(), budget(1)));

        assertThat(r.coverage().coveringTests()).isEmpty();
        assertThat(r.neighborhood().callees().neighbors()).hasSize(1);
        assertThat(r.neighborhood().callers().neighbors()).isEmpty();
        assertThat(r.impact().reverseImpact()).isEmpty();
    }

    /**
     * FR-013 — the naming-only slot is below reverse impact but ABOVE nothing at all: with room for three
     * items the callees, callers and reverse impact are satisfied first, and the name match is still dropped.
     */
    @Test
    void aNamingOnlyCoveringTestIsRetainedOnlyAfterTheStructuralListsAreSatisfied() {
        TargetReview r = target(packet(namingOnlyCoverage(), budget(3)));

        assertThat(r.neighborhood().callees().neighbors()).hasSize(1);
        assertThat(r.neighborhood().callers().neighbors()).hasSize(1);
        assertThat(r.impact().reverseImpact()).hasSize(1);
        assertThat(r.coverage().coveringTests()).isEmpty();
    }

    /**
     * FR-014 — the unchanged case: when the covering test REACHES the subject, it keeps the top rank it has
     * always held and the single budget slot goes to it, exactly as before 334.
     */
    @Test
    void aCallEvidenceCoveringTestStillOutranksEveryOtherList() {
        TargetReview r = target(packet(callEvidenceCoverage(), budget(1)));

        assertThat(r.coverage().coveringTests()).hasSize(1);
        assertThat(r.coverage().coveringTests().get(0).artifactId()).isEqualTo(CALL_TEST);
        assertThat(r.neighborhood().callees().neighbors()).isEmpty();
        assertThat(r.neighborhood().callers().neighbors()).isEmpty();
    }

    /**
     * TQ-013 (folded from the final review) — the case where the two keep-priority slots are summed as
     * ARITHMETIC rather than one of them being zero: a subject with BOTH kinds, where the budget splits the
     * call-evidence group itself. `keep[CALL]` must be a partial prefix (1 of 2) and `keep[NAMING]` must be
     * 0, so the retained list is the first call-evidence entry alone.
     *
     * <p>Without this, a swapped or mis-added `keep[...]` term in `applyKeep` would still pass the whole
     * suite — every other budget case has one of the two slots at zero.
     */
    @Test
    void aBudgetThatSplitsTheCallEvidenceGroupKeepsItsPrefixAndNoNameMatches() {
        TargetReview r = target(packet(mixedCoverage(), budget(1)));

        assertThat(r.coverage().coveringTests()).extracting(CoverageRef::artifactId)
                .containsExactly(CALL_TEST_A);
        assertThat(r.coverage().coveringTests()).extracting(CoverageRef::evidenceKind)
                .containsExactly(CoverageRef.CALL_EVIDENCE);
        assertThat(r.coverage().truncated()).isTrue();
        // Counts still describe the SUBJECT, not the retained list (FR-012).
        assertThat(r.coverage().callEvidenceCount()).isEqualTo(2);
        assertThat(r.coverage().namingOnlyCount()).isEqualTo(2);
        assertThat(r.neighborhood().callees().neighbors()).isEmpty();
    }

    /** With room for all four call-evidence + structural items, the name matches are still dropped last. */
    @Test
    void aBudgetThatCoversBothCallEvidenceEntriesStillDropsTheNameMatchesFirst() {
        TargetReview r = target(packet(mixedCoverage(), budget(2)));

        assertThat(r.coverage().coveringTests()).extracting(CoverageRef::artifactId)
                .containsExactly(CALL_TEST_A, CALL_TEST_B);
        assertThat(r.neighborhood().callees().neighbors()).isEmpty();
    }

    // ===== helpers =====

    private static ReviewControls budget(int maxContextItems) {
        return new ReviewControls(List.of(), 1, Confidence.HEURISTIC, maxContextItems,
                ReviewControls.DEFAULT_MAX_RESPONSE_SIZE, ReviewControls.DEFAULT_PER_SECTION_CAP);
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

    private static TargetReview target(ReviewPacket packet) {
        return packet.deterministic().targets().get(0);
    }

    /** A subject with one caller, one callee, and coverage that is ONLY a name match. */
    private static GraphSnapshot namingOnlyCoverage() {
        ReviewFixtures.Builder b = neighborhood();
        b.add(NAMING_TEST, "test.junit.method", "nameTest", "NameTest.java", 9, Confidence.EXACT);
        b.tests(NAMING_TEST, SUBJECT, Confidence.EXACT);
        return b.build();
    }

    /** The same shape, but the covering test actually calls the subject. */
    private static GraphSnapshot callEvidenceCoverage() {
        ReviewFixtures.Builder b = neighborhood();
        b.add(CALL_TEST, "test.junit.method", "callTest", "CallTest.java", 9, Confidence.EXACT);
        b.calls(CALL_TEST, SUBJECT, Confidence.EXACT);
        return b.build();
    }

    /** Two call-evidence covering tests AND two name matches, plus the caller/callee neighbourhood. */
    private static GraphSnapshot mixedCoverage() {
        ReviewFixtures.Builder b = neighborhood();
        b.add(CALL_TEST_A, "test.junit.method", "aCall", "ACallTest.java", 9, Confidence.EXACT);
        b.add(CALL_TEST_B, "test.junit.method", "zCall", "ZCallTest.java", 9, Confidence.EXACT);
        b.calls(CALL_TEST_A, SUBJECT, Confidence.EXACT);
        b.calls(CALL_TEST_B, SUBJECT, Confidence.EXACT);
        for (int i = 0; i < 2; i++) {
            String id = "test.junit.method:MNameTest" + i + "#t";
            b.add(id, "test.junit.method", "m" + i, "MNameTest" + i + ".java", 9, Confidence.EXACT);
            b.tests(id, SUBJECT, Confidence.EXACT);
        }
        return b.build();
    }

    private static ReviewFixtures.Builder neighborhood() {
        ReviewFixtures.Builder b = ReviewFixtures.builder();
        b.add(SUBJECT, "java.method", "subject", "Subject.java", 20, Confidence.EXACT);
        b.add(CALLER, "java.method", "caller", "Caller.java", 11, Confidence.EXACT);
        b.add(CALLEE, "java.method", "callee", "Callee.java", 13, Confidence.EXACT);
        b.calls(CALLER, SUBJECT, Confidence.EXACT);
        b.calls(SUBJECT, CALLEE, Confidence.EXACT);
        return b;
    }
}
