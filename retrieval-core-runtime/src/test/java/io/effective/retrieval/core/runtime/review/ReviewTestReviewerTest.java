package io.effective.retrieval.core.runtime.review;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.review.CalleeRef;
import io.effective.retrieval.core.api.model.review.CoverageRef;
import io.effective.retrieval.core.api.model.review.CoverageSection;
import io.effective.retrieval.core.api.model.review.ReviewControls;
import io.effective.retrieval.core.api.model.review.ReviewDiagnostic;
import io.effective.retrieval.core.api.model.review.ReviewExecution;
import io.effective.retrieval.core.api.model.review.ReviewPacket;
import io.effective.retrieval.core.api.model.review.ReviewTarget;
import io.effective.retrieval.core.api.model.review.TargetKind;
import io.effective.retrieval.core.api.model.review.TargetReview;
import io.effective.retrieval.core.runtime.coverage.TestCoverageReadModel;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import io.effective.retrieval.core.runtime.structure.ArtifactStructureService;
import io.effective.retrieval.core.runtime.structure.StructureProviderRegistry;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Feature 213 (RC1b): the {@code test-reviewer} role + the net-new {@code uncoveredCallees} derivation. Each
 * test asserts a DISTINCT observable behavior with exact assertions (no size&gt;0). Exercised through the
 * service facade (role token {@code test-reviewer}) — the realistic path that also proves role routing.
 */
class ReviewTestReviewerTest {

    private AssembleReviewContextService service() {
        ReviewContextAssembler assembler = new ReviewContextAssembler(
                new ArtifactStructureService(new StructureProviderRegistry(List.of())),
                new TestCoverageReadModel(),
                new GraphTraversalService());
        return new AssembleReviewContextService(new TargetResolver(new ReviewTargetSearchStub()), assembler);
    }

    private ReviewPacket testReviewer(GraphSnapshot snapshot, String artifactId, ReviewControls controls) {
        return service().assembleFromSnapshot(snapshot, "test-reviewer",
                List.of(new ReviewTarget(artifactId, TargetKind.ARTIFACT_ID)), List.of(), controls,
                ReviewExecution.defaults(), null);
    }

    private static CoverageSection coverage(ReviewPacket packet) {
        return packet.deterministic().targets().get(0).coverage();
    }

    // ===== AC2: uncoveredCallees is exactly the callees with no call-evidence test =====

    @Test
    void uncoveredCalleesAreExactlyTheUncoveredOnesNamingOnlyIncluded() {
        ReviewPacket packet = testReviewer(ReviewFixtures.testReviewerGraph(), ReviewFixtures.TR_SUBJECT,
                ReviewControls.defaults());
        CoverageSection cov = coverage(packet);
        // trNamingOnly (naming-only edge → uncovered per FR-007) sorts before trUncovered (both EXACT).
        assertThat(cov.uncoveredCallees()).extracting(CalleeRef::artifactId)
                .containsExactly(ReviewFixtures.TR_NAMING_ONLY, ReviewFixtures.TR_UNCOVERED);
        // the two covered callees (call-evidence tests) are excluded.
        assertThat(cov.uncoveredCallees()).extracting(CalleeRef::artifactId)
                .doesNotContain(ReviewFixtures.TR_COVERED_ONE, ReviewFixtures.TR_COVERED_TWO);
    }

    @Test
    void uncoveredCalleesCarryKindAndFileLineEvidence() {
        ReviewPacket packet = testReviewer(ReviewFixtures.testReviewerGraph(), ReviewFixtures.TR_SUBJECT,
                ReviewControls.defaults());
        CalleeRef uncovered = coverage(packet).uncoveredCallees().get(1); // trUncovered
        assertThat(uncovered.artifactId()).isEqualTo(ReviewFixtures.TR_UNCOVERED);
        assertThat(uncovered.kind()).isEqualTo("java.method");
        assertThat(uncovered.evidence()).isNotEmpty();
        Evidence ev = uncovered.evidence().get(0);
        assertThat(ev.sourcePath()).isEqualTo("TrUncovered.java");
        assertThat(ev.lineStart()).isEqualTo(15);
    }

    // ===== AC1: member-union covering tests =====

    @Test
    void coveringTestsAreTheMemberUnionForAClass() {
        ReviewPacket packet = testReviewer(ReviewFixtures.testReviewerClassGraph(), ReviewFixtures.TR_CLASS,
                ReviewControls.defaults());
        CoverageSection cov = coverage(packet);
        assertThat(cov.direction()).isEqualTo("covered_by");
        assertThat(cov.coveringTests()).extracting(CoverageRef::artifactId)
                .containsExactly(ReviewFixtures.TR_MEMBER_ONE_TEST, ReviewFixtures.TR_MEMBER_TWO_TEST);
        // the class declares no outgoing calls → no uncovered callees.
        assertThat(cov.uncoveredCallees()).isEmpty();
    }

    @Test
    void coveringTestEvidenceCarriesFileLine() {
        ReviewPacket packet = testReviewer(ReviewFixtures.testReviewerClassGraph(), ReviewFixtures.TR_CLASS,
                ReviewControls.defaults());
        CoverageRef first = coverage(packet).coveringTests().get(0);
        assertThat(first.evidence()).isNotEmpty();
        assertThat(first.evidence().get(0).sourcePath()).isEqualTo("TrClassTest.java");
    }

    // ===== AC3: default sections [structure, coverage, smells] =====

    @Test
    void testReviewerDefaultSectionsAreStructureCoverageSmellsOnly() {
        TargetReview review = testReviewer(ReviewFixtures.testReviewerGraph(), ReviewFixtures.TR_SUBJECT,
                ReviewControls.defaults()).deterministic().targets().get(0);
        assertThat(review.structure()).isNotNull();
        assertThat(review.coverage()).isNotNull();
        assertThat(review.smells()).isNotNull();
        assertThat(review.neighborhood()).isNull();
        assertThat(review.impact()).isNull();
    }

    // ===== edge: a target with no callees yields an empty (not null) uncoveredCallees =====

    @Test
    void noCalleesYieldsEmptyUncoveredCallees() {
        ReviewPacket packet = testReviewer(ReviewFixtures.coverageGapGraph(), ReviewFixtures.SUBJECT,
                ReviewControls.defaults());
        CoverageSection cov = coverage(packet);
        assertThat(cov.uncoveredCallees()).isEmpty();
        // naming-only covering edge → no call-evidence test → coverageGap.
        assertThat(cov.coverageGap()).isTrue();
    }

    // ===== AC4: role routing (regression + architecture still blocked) =====

    @Test
    void testReviewerReturnsAPacketNotRoleNotAvailable() {
        ReviewPacket packet = testReviewer(ReviewFixtures.testReviewerGraph(), ReviewFixtures.TR_SUBJECT,
                ReviewControls.defaults());
        assertThat(packet.meta().diagnostics()).extracting(ReviewDiagnostic::code)
                .doesNotContain("role.not_available");
        assertThat(packet.meta().role()).isEqualTo("test-reviewer");
        assertThat(packet.deterministic().targets()).hasSize(1);
    }

    @Test
    void unrecognizedRoleReturnsRoleNotAvailable() {
        // Feature 214 (RC2a): architecture-reviewer is now implemented; only an UNRECOGNIZED role token blocks.
        ReviewPacket packet = service().assembleFromSnapshot(ReviewFixtures.testReviewerGraph(),
                "wizard-reviewer",
                List.of(new ReviewTarget(ReviewFixtures.TR_SUBJECT, TargetKind.ARTIFACT_ID)),
                List.of(), ReviewControls.defaults(), ReviewExecution.defaults(), null);
        ReviewDiagnostic role = packet.meta().diagnostics().stream()
                .filter(d -> d.code().equals("role.not_available")).findFirst().orElseThrow();
        assertThat(role.message()).contains("wizard-reviewer").contains("not a recognized reviewer role");
        assertThat(packet.deterministic().targets()).isEmpty();
    }

    // ===== AC5: bounds + keep-priority drop order (coveringTests retained over uncoveredCallees) =====

    @Test
    void uncoveredCalleesAreCappedByPerSectionCapWithHonestTruncation() {
        // minConfidence=HEURISTIC so ALL 4 callees enumerate; perSectionCap=1 → only 1 examined, 3 reported
        // omitted (no silent drop). The single examined callee (trCoveredOne, EXACT, sorts first) IS covered,
        // so uncovered is empty — but truncation is honest about the 3 un-examined callees.
        ReviewControls controls = new ReviewControls(List.of(), 1, Confidence.HEURISTIC, 50, 32768, 1);
        CoverageSection cov = coverage(testReviewer(ReviewFixtures.testReviewerGraph(),
                ReviewFixtures.TR_SUBJECT, controls));
        assertThat(cov.truncated()).isTrue();
        assertThat(cov.omittedCount()).isEqualTo(3);
        // I1 fix: the resume marker points at the last EXAMINED callee (trCoveredOne, sorts first), NOT the
        // subject and NOT a kept-uncovered id (here uncovered is empty since the one examined callee is covered).
        assertThat(cov.followupHandle()).isEqualTo("get_test_coverage@after=" + ReviewFixtures.TR_COVERED_ONE);
    }

    @Test
    void perSectionCapTruncatesBothCoveringTestsAndUncoveredCalleesHonestly() {
        // I2 lock: a subject with 2 covering tests AND 2 uncovered callees; cap=1 truncates BOTH lists. The
        // single shared truncation triple reports the COMBINED omittedCount (1 covering + 1 callee = 2) and,
        // since covering tests truncated, the handle points at the last shown covering test.
        ReviewControls controls = new ReviewControls(List.of(), 1, Confidence.HEURISTIC, 50, 32768, 1);
        CoverageSection cov = coverage(testReviewer(ReviewFixtures.testReviewerDualGraph(),
                ReviewFixtures.DUAL_SUBJECT, controls));
        assertThat(cov.coveringTests()).extracting(CoverageRef::artifactId)
                .containsExactly(ReviewFixtures.DUAL_TEST_ONE);
        assertThat(cov.uncoveredCallees()).extracting(CalleeRef::artifactId)
                .containsExactly(ReviewFixtures.DUAL_UNCOVERED_A);
        assertThat(cov.truncated()).isTrue();
        assertThat(cov.omittedCount()).isEqualTo(2);
        assertThat(cov.followupHandle()).isEqualTo("get_test_coverage@after=" + ReviewFixtures.DUAL_TEST_ONE);
    }

    @Test
    void totalBudgetRetainsCoveringTestsOverUncoveredCallees() {
        // maxContextItems total budget = 1, applied AFTER per-section caps. coveringTests (priority 1) is kept;
        // uncoveredCallees (priority 2) is dropped to 0; meta.truncated + cursor set.
        ReviewControls controls = new ReviewControls(List.of(), 25, Confidence.INFERRED,
                1, 32768, 25);
        ReviewPacket packet = testReviewer(ReviewFixtures.testReviewerGraph(), ReviewFixtures.TR_SUBJECT,
                controls);
        CoverageSection cov = coverage(packet);
        assertThat(cov.coveringTests()).hasSize(1); // the subject's single covering test survives the budget
        assertThat(cov.uncoveredCallees()).isEmpty(); // dropped first (lower keep-priority)
        assertThat(packet.meta().truncated()).isTrue();
        assertThat(packet.meta().cursor()).isNotNull();
    }

    // ===== SC-006: deterministic, byte-reproducible zone for test-reviewer =====

    @Test
    void deterministicZoneIsByteIdenticalAcrossInsertionOrder() {
        Object canonical = ResponseJson.compact(ReviewPacketWire.toWire(
                testReviewer(ReviewFixtures.testReviewerGraph(), ReviewFixtures.TR_SUBJECT,
                        ReviewControls.defaults())).get("deterministic"));
        Object reversed = ResponseJson.compact(ReviewPacketWire.toWire(
                testReviewer(ReviewFixtures.testReviewerGraphReversed(), ReviewFixtures.TR_SUBJECT,
                        ReviewControls.defaults())).get("deterministic"));
        assertThat(reversed).isEqualTo(canonical);
    }

    @Test
    void noAdvisoryKeyForTestReviewerPacketOnly() {
        Object wire = ReviewPacketWire.toWire(testReviewer(ReviewFixtures.testReviewerGraph(),
                ReviewFixtures.TR_SUBJECT, ReviewControls.defaults()));
        assertThat(wire.toString()).doesNotContain("advisory");
    }
}
