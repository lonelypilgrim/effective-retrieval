package io.effective.retrieval.core.runtime.review;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.GenerationFreshnessState;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.review.Candidate;
import io.effective.retrieval.core.api.model.review.FollowUp;
import io.effective.retrieval.core.api.model.review.Resolution;
import io.effective.retrieval.core.api.model.review.ResolvedTarget;
import io.effective.retrieval.core.api.model.review.ReviewControls;
import io.effective.retrieval.core.api.model.review.ReviewDiagnostic;
import io.effective.retrieval.core.api.model.review.ReviewExecution;
import io.effective.retrieval.core.api.model.review.ReviewFragment;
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
 * Feature 212 (RC1a) coverage uplift: DISTINCT service-facade behaviors the golden
 * {@link AssembleReviewContextServiceTest} does not cover — the multi-target body (deterministic target order),
 * the mixed-resolution single call (EXACT + AMBIGUOUS + UNRESOLVED), the responseConfidence rollup rule, the
 * exact followUp arg contents, the cursor presence/absence under truncation, fragment carry (no crash, not
 * reflected in RC1a), and the exact diagnostic message text for ambiguity/unresolved.
 */
class AssembleReviewContextServiceMatrixTest {

    private AssembleReviewContextService service(ReviewTargetSearchStub stub) {
        ReviewContextAssembler assembler = new ReviewContextAssembler(
                new ArtifactStructureService(new StructureProviderRegistry(List.of())),
                new TestCoverageReadModel(),
                new GraphTraversalService());
        return new AssembleReviewContextService(new TargetResolver(stub), assembler);
    }

    private AssembleReviewContextService service() {
        return service(new ReviewTargetSearchStub());
    }

    private static List<String> codes(ReviewPacket packet) {
        return packet.meta().diagnostics().stream().map(ReviewDiagnostic::code).toList();
    }

    private static ReviewTarget byId(String id) {
        return new ReviewTarget(id, TargetKind.ARTIFACT_ID);
    }

    private ReviewPacket assemble(AssembleReviewContextService svc, GraphSnapshot snapshot,
                                  List<ReviewTarget> targets, ReviewControls controls) {
        return svc.assembleFromSnapshot(snapshot, "code-reviewer", targets, List.of(), controls,
                ReviewExecution.defaults(), null);
    }

    // ===== multi-target packet =====

    @Test
    void twoResolvedTargetsBuildTwoBodiesInInputOrder() {
        ReviewPacket packet = assemble(service(), ReviewFixtures.multiTargetGraph(),
                List.of(byId(ReviewFixtures.SUBJECT), byId(ReviewFixtures.SUBJECT_TWO)),
                ReviewControls.defaults());
        assertThat(packet.meta().resolvedTargets()).hasSize(2);
        assertThat(packet.deterministic().targets()).extracting(TargetReview::artifactId)
                .containsExactly(ReviewFixtures.SUBJECT, ReviewFixtures.SUBJECT_TWO);
    }

    @Test
    void multiTargetEachBodyHasItsOwnDistinctNeighborhood() {
        ReviewPacket packet = assemble(service(), ReviewFixtures.multiTargetGraph(),
                List.of(byId(ReviewFixtures.SUBJECT), byId(ReviewFixtures.SUBJECT_TWO)),
                ReviewControls.defaults());
        TargetReview first = packet.deterministic().targets().get(0);
        TargetReview second = packet.deterministic().targets().get(1);
        assertThat(first.neighborhood().callees().neighbors())
                .extracting(io.effective.retrieval.core.api.model.review.Neighbor::artifactId)
                .containsExactly(ReviewFixtures.CALLEE_EXACT);
        assertThat(second.neighborhood().callees().neighbors())
                .extracting(io.effective.retrieval.core.api.model.review.Neighbor::artifactId)
                .containsExactly(ReviewFixtures.CALLEE_OF_TWO);
        assertThat(first.neighborhood().callers().neighbors())
                .extracting(io.effective.retrieval.core.api.model.review.Neighbor::artifactId)
                .containsExactly(ReviewFixtures.CALLER_ONE);
        assertThat(second.neighborhood().callers().neighbors())
                .extracting(io.effective.retrieval.core.api.model.review.Neighbor::artifactId)
                .containsExactly(ReviewFixtures.CALLER_OF_TWO);
    }

    // ===== mixed-resolution single call =====

    @Test
    void mixedTargetsSplitAcrossResolvedAndUnresolvedWithBodyForResolvedOnly() {
        // name "dup" → two candidates → AMBIGUOUS; "java.method:ghost" → UNRESOLVED; SUBJECT → EXACT.
        ReviewTargetSearchStub stub = new ReviewTargetSearchStub()
                .onName("dup",
                        ReviewTargetSearchStub.candidate("java.method:a", "java.method", "com.x.a",
                                "A.java", 1),
                        ReviewTargetSearchStub.candidate("java.method:b", "java.method", "com.x.b",
                                "B.java", 2));
        List<ReviewTarget> targets = List.of(
                byId(ReviewFixtures.SUBJECT),
                new ReviewTarget("dup", TargetKind.NAME),
                byId("java.method:ghost"));
        ReviewPacket packet = service(stub).assembleFromSnapshot(ReviewFixtures.codeReviewerGraph(),
                "code-reviewer", targets, List.of(), ReviewControls.defaults(),
                ReviewExecution.defaults(), null);

        assertThat(packet.meta().resolvedTargets()).extracting(ResolvedTarget::artifactId)
                .containsExactly(ReviewFixtures.SUBJECT);
        assertThat(packet.meta().unresolvedTargets()).extracting(ResolvedTarget::resolution)
                .containsExactlyInAnyOrder(Resolution.AMBIGUOUS, Resolution.UNRESOLVED);
        assertThat(codes(packet)).contains("target.ambiguous", "target.unresolved");
        // Only the EXACT-resolved subject gets a body.
        assertThat(packet.deterministic().targets()).extracting(TargetReview::artifactId)
                .containsExactly(ReviewFixtures.SUBJECT);
    }

    @Test
    void ambiguousDiagnosticMessageNamesRefAndCandidateCount() {
        ReviewTargetSearchStub stub = new ReviewTargetSearchStub()
                .onName("dup",
                        ReviewTargetSearchStub.candidate("java.method:a", "java.method", "com.x.a",
                                "A.java", 1),
                        ReviewTargetSearchStub.candidate("java.method:b", "java.method", "com.x.b",
                                "B.java", 2),
                        ReviewTargetSearchStub.candidate("java.method:c", "java.method", "com.x.c",
                                "C.java", 3));
        ReviewPacket packet = service(stub).assembleFromSnapshot(ReviewFixtures.codeReviewerGraph(),
                "code-reviewer", List.of(new ReviewTarget("dup", TargetKind.NAME)), List.of(),
                ReviewControls.defaults(), ReviewExecution.defaults(), null);
        ReviewDiagnostic amb = packet.meta().diagnostics().stream()
                .filter(d -> d.code().equals("target.ambiguous")).findFirst().orElseThrow();
        assertThat(amb.severity()).isEqualTo(ReviewDiagnostic.WARNING);
        assertThat(amb.message()).contains("dup").contains("3 artifacts");
        // The candidate list rides on the unresolved target verdict.
        ResolvedTarget verdict = packet.meta().unresolvedTargets().get(0);
        assertThat(verdict.candidatesTotal()).isEqualTo(3);
        assertThat(verdict.candidates()).extracting(Candidate::artifactId)
                .containsExactly("java.method:a", "java.method:b", "java.method:c");
    }

    @Test
    void unresolvedDiagnosticMessageNamesTheMissingRef() {
        ReviewPacket packet = assemble(service(), ReviewFixtures.codeReviewerGraph(),
                List.of(byId("java.method:ghost")), ReviewControls.defaults());
        ReviewDiagnostic un = packet.meta().diagnostics().stream()
                .filter(d -> d.code().equals("target.unresolved")).findFirst().orElseThrow();
        assertThat(un.message()).contains("java.method:ghost").contains("matched no artifact");
    }

    // ===== responseConfidence rollup =====

    @Test
    void rollupAllExactTargetsYieldsExactResponseConfidence() {
        ReviewPacket packet = assemble(service(), ReviewFixtures.multiTargetGraph(),
                List.of(byId(ReviewFixtures.SUBJECT), byId(ReviewFixtures.SUBJECT_TWO)),
                ReviewControls.defaults());
        assertThat(packet.meta().responseConfidence()).isEqualTo(Confidence.EXACT);
    }

    @Test
    void rollupWithAnInferredResolvedTargetLowersResponseConfidenceToInferred() {
        // A simple-name single hit resolves INFERRED (not exact-FQN), which lowers the rollup.
        ReviewTargetSearchStub stub = new ReviewTargetSearchStub()
                .onName("simpleOnly",
                        ReviewTargetSearchStub.candidate(ReviewFixtures.SUBJECT, "java.method",
                                "com.x.subject", "Subject.java", 20));
        ReviewPacket packet = service(stub).assembleFromSnapshot(ReviewFixtures.codeReviewerGraph(),
                "code-reviewer", List.of(new ReviewTarget("simpleOnly", TargetKind.NAME)), List.of(),
                ReviewControls.defaults(), ReviewExecution.defaults(), null);
        assertThat(packet.meta().resolvedTargets().get(0).resolution()).isEqualTo(Resolution.INFERRED);
        assertThat(packet.meta().responseConfidence()).isEqualTo(Confidence.INFERRED);
    }

    @Test
    void rollupWithAnUnresolvedTargetLowersResponseConfidenceEvenIfOneResolvesExact() {
        ReviewPacket packet = assemble(service(), ReviewFixtures.codeReviewerGraph(),
                List.of(byId(ReviewFixtures.SUBJECT), byId("java.method:ghost")), ReviewControls.defaults());
        assertThat(packet.meta().responseConfidence()).isEqualTo(Confidence.INFERRED);
    }

    // ===== followUp args =====

    @Test
    void followUpHandlesCarryExactToolNamesAndArtifactIdArg() {
        ReviewPacket packet = assemble(service(), ReviewFixtures.codeReviewerGraph(),
                List.of(byId(ReviewFixtures.SUBJECT)), ReviewControls.defaults());
        List<FollowUp> followUp = packet.deterministic().followUp();
        assertThat(followUp).extracting(FollowUp::tool)
                .containsExactly("impact", "get_test_coverage", "describe_artifact_structure",
                        "assemble_fix_context");
        assertThat(followUp).allSatisfy(f ->
                assertThat(f.args()).containsEntry("artifactId", ReviewFixtures.SUBJECT));
    }

    @Test
    void followUpIsEmptyWhenNoTargetResolves() {
        ReviewPacket packet = assemble(service(), ReviewFixtures.codeReviewerGraph(),
                List.of(byId("java.method:ghost")), ReviewControls.defaults());
        assertThat(packet.deterministic().followUp()).isEmpty();
    }

    // ===== cursor presence under truncation =====

    @Test
    void cursorIsSetExactlyWhenASectionTruncates() {
        // cap=1 forces the canonical subject's 2 callees to truncate → cursor "review:truncated".
        ReviewControls capped = new ReviewControls(List.of(), 1, Confidence.HEURISTIC, 50, 32768, 1);
        ReviewPacket packet = assemble(service(), ReviewFixtures.codeReviewerGraph(),
                List.of(byId(ReviewFixtures.SUBJECT)), capped);
        assertThat(packet.meta().truncated()).isTrue();
        assertThat(packet.meta().cursor()).isEqualTo("review:truncated");
    }

    @Test
    void cursorIsNullWhenNothingTruncates() {
        ReviewPacket packet = assemble(service(), ReviewFixtures.codeReviewerGraph(),
                List.of(byId(ReviewFixtures.SUBJECT)), ReviewControls.defaults());
        assertThat(packet.meta().truncated()).isFalse();
        assertThat(packet.meta().cursor()).isNull();
    }

    // ===== fragment carry =====

    @Test
    void suppliedFragmentsDoNotCrashAndAreNotReflectedInTheWireInRc1a() {
        ReviewFragment fragment = new ReviewFragment("f1", "source", ReviewFixtures.SUBJECT,
                "Subject.java", "20-30", "java", "void subject() {}");
        ReviewPacket packet = service().assembleFromSnapshot(ReviewFixtures.codeReviewerGraph(),
                "code-reviewer", List.of(byId(ReviewFixtures.SUBJECT)), List.of(fragment),
                ReviewControls.defaults(), ReviewExecution.defaults(), null);
        // The packet still builds normally.
        assertThat(packet.deterministic().targets()).hasSize(1);
        // RC1a does NOT surface fragment bodies on the wire (no reasoning).
        assertThat(ReviewPacketWire.toWire(packet)).containsOnlyKeys("meta", "deterministic");
        assertThat(ReviewPacketWire.toWire(packet)).doesNotContainKey("fragments");
    }

    // ===== NOT_INDEXED determinism =====

    @Test
    void notIndexedEnvelopeHasEmptyTargetsAndCurrentBoundsButNotIndexedFreshness() {
        ReviewPacket packet = assemble(service(), ReviewFixtures.builder().empty(),
                List.of(byId(ReviewFixtures.SUBJECT)), ReviewControls.defaults());
        assertThat(packet.meta().freshness()).isEqualTo(GenerationFreshnessState.NOT_INDEXED);
        assertThat(packet.meta().resolvedTargets()).isEmpty();
        assertThat(packet.meta().unresolvedTargets()).isEmpty();
        assertThat(packet.deterministic().targets()).isEmpty();
        assertThat(packet.deterministic().followUp()).isEmpty();
        assertThat(codes(packet)).containsExactly("freshness.not_indexed");
    }

    @Test
    void unknownRoleTokenYieldsRoleNotAvailableNamingTheToken() {
        ReviewPacket packet = service().assembleFromSnapshot(ReviewFixtures.codeReviewerGraph(),
                "wizard-reviewer", List.of(byId(ReviewFixtures.SUBJECT)), List.of(),
                ReviewControls.defaults(), ReviewExecution.defaults(), null);
        ReviewDiagnostic role = packet.meta().diagnostics().stream()
                .filter(d -> d.code().equals("role.not_available")).findFirst().orElseThrow();
        assertThat(role.message()).contains("wizard-reviewer").contains("not a recognized reviewer role");
        assertThat(packet.deterministic().targets()).isEmpty();
    }
}
