package io.effective.retrieval.core.runtime.review;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.review.AdvisoryComment;
import io.effective.retrieval.core.api.model.review.AdvisoryZone;
import io.effective.retrieval.core.api.model.review.GroundingStatus;
import io.effective.retrieval.core.api.model.review.ReviewControls;
import io.effective.retrieval.core.api.model.review.ReviewDiagnostic;
import io.effective.retrieval.core.api.model.review.ReviewExecution;
import io.effective.retrieval.core.api.model.review.ReviewExecutor;
import io.effective.retrieval.core.api.model.review.ReviewExecutorConfig;
import io.effective.retrieval.core.api.model.review.ReviewPacket;
import io.effective.retrieval.core.api.model.review.ReviewRole;
import io.effective.retrieval.core.api.model.review.ReviewTarget;
import io.effective.retrieval.core.api.model.review.TargetKind;
import io.effective.retrieval.core.api.model.review.VerifierReport;
import io.effective.retrieval.core.runtime.coverage.TestCoverageReadModel;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import io.effective.retrieval.core.runtime.structure.ArtifactStructureService;
import io.effective.retrieval.core.runtime.structure.StructureProviderRegistry;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Feature 216 (RC3): advisory execution through the service — default-off byte-parity, advisory append +
 * NON-MUTATION of the deterministic zone, cited-ID grounding, and failure degrade. No network (stub executor).
 */
class AdvisoryExecutionTest {

    private AssembleReviewContextService service(ReviewExecutor executor, ReviewExecutorConfig config) {
        ReviewContextAssembler assembler = new ReviewContextAssembler(
                new ArtifactStructureService(new StructureProviderRegistry(List.of())),
                new TestCoverageReadModel(), new GraphTraversalService());
        return new AssembleReviewContextService(new TargetResolver(new ReviewTargetSearchStub()), assembler,
                executor, config);
    }

    private static ReviewExecutorConfig enabled() {
        return new ReviewExecutorConfig(true, "http://127.0.0.1:8182/", "m", 0.0, 60, List.of());
    }

    private ReviewPacket run(AssembleReviewContextService svc, ReviewExecution execution) {
        return svc.assembleFromSnapshot(ReviewFixtures.architectureGraph(), "code-reviewer",
                List.of(new ReviewTarget(ReviewFixtures.CLASS_IN_A, TargetKind.ARTIFACT_ID)),
                List.of(), ReviewControls.defaults(), execution, null);
    }

    private static String deterministicBytes(ReviewPacket p) {
        return ResponseJson.compact(ReviewPacketWire.toWire(p).get("deterministic")).toString();
    }

    private static List<String> codes(ReviewPacket p) {
        return p.meta().diagnostics().stream().map(ReviewDiagnostic::code).toList();
    }

    // ===== SC-001 default-off parity =====

    @Test
    void packetOnlyHasNoAdvisoryKeyAndDeterministicParity() {
        ReviewPacket noop = run(service(NoopReviewExecutor.INSTANCE, ReviewExecutorConfig.disabled()),
                ReviewExecution.defaults());
        assertThat(noop.advisory()).isNull();
        assertThat(ReviewPacketWire.toWire(noop)).doesNotContainKey("advisory");
    }

    @Test
    void advisoryModeWithDisabledConfigDegradesToPacketOnly() {
        ReviewPacket p = run(service(StubReviewExecutor.returning(), ReviewExecutorConfig.disabled()),
                new ReviewExecution(ReviewExecution.MODE_ADVISORY, "local", List.of()));
        assertThat(p.advisory()).isNull();
        assertThat(codes(p)).contains("execution.degraded_packet_only");
    }

    @Test
    void advisoryModeWithNoopExecutorDegradesEvenIfEnabled() {
        ReviewPacket p = run(service(NoopReviewExecutor.INSTANCE, enabled()),
                new ReviewExecution(ReviewExecution.MODE_ADVISORY, "local", List.of()));
        assertThat(p.advisory()).isNull();
        assertThat(codes(p)).contains("execution.degraded_packet_only");
    }

    // ===== SC-002 advisory append + non-mutation =====

    @Test
    void advisoryAppendedWithoutMutatingDeterministicZone() {
        ReviewExecution advisory = new ReviewExecution(ReviewExecution.MODE_ADVISORY, "local", List.of());
        AssembleReviewContextService stubSvc = service(
                StubReviewExecutor.returning(new AdvisoryComment("correctness", "info", "looks ok",
                        List.of(ReviewFixtures.CLASS_IN_A))), enabled());
        ReviewPacket withAdvisory = run(stubSvc, advisory);
        ReviewPacket packetOnly = run(service(NoopReviewExecutor.INSTANCE, ReviewExecutorConfig.disabled()),
                ReviewExecution.defaults());

        assertThat(withAdvisory.advisory()).isNotNull();
        assertThat(withAdvisory.advisory().provenance()).isEqualTo(AdvisoryZone.PROVENANCE);
        assertThat(withAdvisory.advisory().producedBy()).isNotBlank();
        // NON-MUTATION: the deterministic zone bytes are identical with vs without the executor.
        assertThat(deterministicBytes(withAdvisory)).isEqualTo(deterministicBytes(packetOnly));
        // the cited (real) ID grounds VERIFIED.
        assertThat(withAdvisory.advisory().comments().get(0).grounding()).isEqualTo(GroundingStatus.VERIFIED);
        // wire emits the advisory key now.
        assertThat(ReviewPacketWire.toWire(withAdvisory)).containsKey("advisory");
    }

    @Test
    void serializedByteSizeCountsTheAdvisoryZone() {
        ReviewPacket p = run(service(StubReviewExecutor.returning(
                        new AdvisoryComment("c", "info", "m", List.of(ReviewFixtures.CLASS_IN_A))), enabled()),
                new ReviewExecution(ReviewExecution.MODE_ADVISORY, "local", List.of()));
        int stamped = p.meta().bounds().serializedByteSize();
        int measured = ReviewPacketWire.serializedWireSize(p);
        assertThat(stamped).isEqualTo(measured).isPositive();
    }

    // ===== SC-005 failure degrade =====

    @Test
    void executorThrowingDegradesToPacketOnly() {
        ReviewPacket p = run(service(StubReviewExecutor.throwing(), enabled()),
                new ReviewExecution(ReviewExecution.MODE_ADVISORY, "local", List.of()));
        assertThat(p.advisory()).isNull();
        assertThat(codes(p)).contains("execution.executor_unavailable");
    }

    @Test
    void executorReturningNullDegradesToPacketOnly() {
        ReviewPacket p = run(service(StubReviewExecutor.returningNull(), enabled()),
                new ReviewExecution(ReviewExecution.MODE_ADVISORY, "local", List.of()));
        assertThat(p.advisory()).isNull();
        assertThat(codes(p)).contains("execution.degraded_packet_only");
    }

    @Test
    void ranButEmptyAdvisoryIsPresentWithEmptyComments() {
        ReviewPacket p = run(service(StubReviewExecutor.returning(), enabled()),
                new ReviewExecution(ReviewExecution.MODE_ADVISORY, "local", List.of()));
        assertThat(p.advisory()).isNotNull(); // ran ⇒ present (distinguishable from did-not-run)
        assertThat(p.advisory().comments()).isEmpty();
        assertThat(p.advisory().verifierReport().totalComments()).isZero();
    }

    @Test
    void advisoryCommentWithNoCitedIdsIsUnresolvedThroughTheService() {
        // Feature 240: this test verifies the UNRESOLVED grounding CLASSIFICATION, which requires keep+flag,
        // so it uses the explicit annotate-and-downgrade opt-in (the default is now reject, which would drop it).
        ReviewPacket p = run(service(StubReviewExecutor.returning(
                new AdvisoryComment("c", "info", "uncited claim", List.of())), enabled()),
                new ReviewExecution(ReviewExecution.MODE_ADVISORY, "local", List.of(),
                        VerifierReport.POLICY_ANNOTATE));
        assertThat(p.advisory().comments().get(0).grounding()).isEqualTo(GroundingStatus.UNRESOLVED);
        assertThat(p.advisory().verifierReport().fullyGrounded()).isZero();
        assertThat(p.advisory().verifierReport().withUnresolvedIds()).isEqualTo(1);
    }

    @Test
    void advisoryPacketSerializedByteSizeIsReproducibleAcrossRuns() {
        AssembleReviewContextService stub = service(StubReviewExecutor.returning(
                new AdvisoryComment("c", "info", "m", List.of(ReviewFixtures.CLASS_IN_A))), enabled());
        ReviewExecution advisory = new ReviewExecution(ReviewExecution.MODE_ADVISORY, "local", List.of());
        int a = run(stub, advisory).meta().bounds().serializedByteSize();
        int b = run(stub, advisory).meta().bounds().serializedByteSize();
        assertThat(a).isEqualTo(b).isPositive();
    }

    @Test
    void verifierReStampsRawCommentsThatCameInUnresolved() {
        // The executor produces comments with the default UNRESOLVED stamp; the verifier RE-STAMPS them by
        // validating the cited IDs (here a real ID → VERIFIED).
        AdvisoryComment rawComment = new AdvisoryComment("c", "info", "m",
                List.of(ReviewFixtures.CLASS_IN_A)); // 4-arg ⇒ grounding defaults UNRESOLVED
        assertThat(rawComment.grounding()).isEqualTo(GroundingStatus.UNRESOLVED);
        ReviewPacket p = run(service(StubReviewExecutor.returning(rawComment), enabled()),
                new ReviewExecution(ReviewExecution.MODE_ADVISORY, "local", List.of()));
        assertThat(p.advisory().comments().get(0).grounding()).isEqualTo(GroundingStatus.VERIFIED);
    }

    @Test
    void advisoryPreservesExecutorProducedByAndDisclaimer() {
        ReviewPacket p = run(service(StubReviewExecutor.returning(
                new AdvisoryComment("c", "info", "m", List.of(ReviewFixtures.CLASS_IN_A))), enabled()),
                new ReviewExecution(ReviewExecution.MODE_ADVISORY, "local", List.of()));
        assertThat(p.advisory().producedBy()).isEqualTo("model=stub;deterministic=false");
        assertThat(p.advisory().disclaimer()).isEqualTo(AdvisoryZone.DISCLAIMER);
        assertThat(p.advisory().verifierReport()).isNotNull();
    }

    @Test
    void multipleVerifiedCommentsSurviveThroughTheService() {
        ReviewPacket p = run(service(StubReviewExecutor.returning(
                new AdvisoryComment("a", "info", "m1", List.of(ReviewFixtures.CLASS_IN_A)),
                new AdvisoryComment("b", "warning", "m2", List.of(ReviewFixtures.CLASS_IN_C))), enabled()),
                new ReviewExecution(ReviewExecution.MODE_ADVISORY, "local", List.of()));
        assertThat(p.advisory().comments()).extracting(c -> c.dimension()).containsExactly("a", "b");
        assertThat(p.advisory().comments()).allMatch(c -> c.grounding() == GroundingStatus.VERIFIED);
        assertThat(p.advisory().verifierReport().totalComments()).isEqualTo(2);
        assertThat(p.advisory().verifierReport().fullyGrounded()).isEqualTo(2);
    }

    @Test
    void mixedGroundingThroughServiceReportsExactCounts() {
        ReviewPacket p = run(service(StubReviewExecutor.returning(
                new AdvisoryComment("c", "info", "real", List.of(ReviewFixtures.CLASS_IN_A)),     // VERIFIED
                new AdvisoryComment("c", "info", "mixed", List.of(ReviewFixtures.CLASS_IN_A, "java.class:ghost")),
                new AdvisoryComment("c", "info", "fake", List.of("java.class:ghost"))), enabled()),
                new ReviewExecution(ReviewExecution.MODE_ADVISORY, "local", List.of(),
                        VerifierReport.POLICY_ANNOTATE)); // feature 240: classification test → keep+flag opt-in
        var r = p.advisory().verifierReport();
        assertThat(r.totalComments()).isEqualTo(3);
        assertThat(r.fullyGrounded()).isEqualTo(1);
        assertThat(r.withUnresolvedIds()).isEqualTo(2);
        assertThat(p.advisory().comments()).extracting(c -> c.grounding().name())
                .containsExactly("VERIFIED", "PARTIAL", "UNRESOLVED");
    }

    @Test
    void advisoryRunsForTestReviewerRoleToo() {
        ReviewPacket p = service(StubReviewExecutor.returning(
                new AdvisoryComment("tests", "info", "m", List.of(ReviewFixtures.CLASS_IN_A))), enabled())
                .assembleFromSnapshot(ReviewFixtures.architectureGraph(), "test-reviewer",
                        List.of(new ReviewTarget(ReviewFixtures.CLASS_IN_A, TargetKind.ARTIFACT_ID)),
                        List.of(), ReviewControls.defaults(),
                        new ReviewExecution(ReviewExecution.MODE_ADVISORY, "local", List.of()), null);
        assertThat(p.advisory()).isNotNull();
        assertThat(p.advisory().comments()).hasSize(1);
    }

    @Test
    void packetOnlyModeWithEnabledExecutorStillOmitsAdvisory() {
        // mode=packet-only (the default) never runs the executor even when one is enabled.
        ReviewPacket p = run(service(StubReviewExecutor.returning(
                new AdvisoryComment("c", "info", "m", List.of(ReviewFixtures.CLASS_IN_A))), enabled()),
                ReviewExecution.defaults());
        assertThat(p.advisory()).isNull();
        assertThat(codes(p)).doesNotContain("execution.degraded_packet_only");
    }

    @Test
    void advisoryDeterministicZoneByteIdenticalAcrossInsertionOrder() {
        AssembleReviewContextService stub = service(StubReviewExecutor.returning(
                new AdvisoryComment("c", "info", "m", List.of(ReviewFixtures.CLASS_IN_A))), enabled());
        ReviewExecution advisory = new ReviewExecution(ReviewExecution.MODE_ADVISORY, "local", List.of());
        ReviewPacket canonical = stub.assembleFromSnapshot(ReviewFixtures.architectureGraph(), "code-reviewer",
                List.of(new ReviewTarget(ReviewFixtures.CLASS_IN_A, TargetKind.ARTIFACT_ID)),
                List.of(), ReviewControls.defaults(), advisory, null);
        ReviewPacket reversed = stub.assembleFromSnapshot(ReviewFixtures.architectureGraphReversed(),
                "code-reviewer", List.of(new ReviewTarget(ReviewFixtures.CLASS_IN_A, TargetKind.ARTIFACT_ID)),
                List.of(), ReviewControls.defaults(), advisory, null);
        // The deterministic zone is byte-identical regardless of graph insertion order (advisory is additive).
        assertThat(deterministicBytes(reversed)).isEqualTo(deterministicBytes(canonical));
    }

    @Test
    void advisoryCoexistsWithArchitectureClaimChecks() {
        ReviewExecution advisory = new ReviewExecution(ReviewExecution.MODE_ADVISORY, "local", List.of());
        ReviewPacket p = service(StubReviewExecutor.returning(
                new AdvisoryComment("arch", "info", "m", List.of(ReviewFixtures.CLASS_IN_A))), enabled())
                .assembleFromSnapshot(ReviewFixtures.architectureGraph(), "architecture-reviewer",
                        List.of(new ReviewTarget(ReviewFixtures.CLASS_IN_A, TargetKind.ARTIFACT_ID)),
                        List.of(), ReviewControls.defaults(), advisory, null);
        assertThat(p.deterministic().targets().get(0).architecture()).isNotNull(); // RC2a facts
        assertThat(p.advisory()).isNotNull();                                       // RC3 advisory
        assertThat(p.advisory().comments().get(0).grounding()).isEqualTo(GroundingStatus.VERIFIED);
    }

    @Test
    void advisoryWireShapeCarriesProvenanceCommentsAndVerifierReport() {
        ReviewPacket p = run(service(StubReviewExecutor.returning(
                new AdvisoryComment("correctness", "warning", "check null",
                        List.of(ReviewFixtures.CLASS_IN_A))), enabled()),
                new ReviewExecution(ReviewExecution.MODE_ADVISORY, "local", List.of()));
        String json = ReviewPacketWire.toWire(p).get("advisory").toString();
        assertThat(json).contains("provenance=llm-advisory")
                .contains("grounding=VERIFIED")
                .contains("verifierReport")
                .contains("disclaimer");
    }

    @Test
    void rejectPolicyDropsHallucinatedCommentsThroughTheService() {
        ReviewExecution reject = new ReviewExecution(ReviewExecution.MODE_ADVISORY, "local", List.of(),
                VerifierReport.POLICY_REJECT);
        ReviewPacket p = run(service(StubReviewExecutor.returning(
                new AdvisoryComment("c", "info", "real", List.of(ReviewFixtures.CLASS_IN_A)),
                new AdvisoryComment("c", "info", "fake", List.of("java.class:ghost"))), enabled()), reject);
        assertThat(p.advisory().comments()).hasSize(1);
        assertThat(p.advisory().verifierReport().rejected()).isEqualTo(1);
        assertThat(p.advisory().verifierReport().policy()).isEqualTo(VerifierReport.POLICY_REJECT);
    }

    // ===== Feature 240: reject is the DEFAULT + ungrounded_rejected diagnostic =====

    @Test
    void defaultPolicyNowRejectsUngroundedAndEmitsDiagnostic() {
        // 3-arg ReviewExecution → no explicit policy → feature-240 reject default.
        ReviewExecution defaultPolicy = new ReviewExecution(ReviewExecution.MODE_ADVISORY, "local", List.of());
        ReviewPacket p = run(service(StubReviewExecutor.returning(
                new AdvisoryComment("c", "info", "real", List.of(ReviewFixtures.CLASS_IN_A)),
                new AdvisoryComment("c", "info", "fake", List.of("java.class:ghost"))), enabled()), defaultPolicy);
        assertThat(p.advisory().comments()).hasSize(1);                       // ungrounded dropped by default
        assertThat(p.advisory().verifierReport().policy()).isEqualTo(VerifierReport.POLICY_REJECT);
        assertThat(codes(p)).contains("execution.ungrounded_rejected");        // dropped-count diagnostic
    }

    @Test
    void noUngroundedRejectedDiagnosticWhenNothingDropped() {
        ReviewExecution defaultPolicy = new ReviewExecution(ReviewExecution.MODE_ADVISORY, "local", List.of());
        ReviewPacket p = run(service(StubReviewExecutor.returning(
                new AdvisoryComment("c", "info", "real", List.of(ReviewFixtures.CLASS_IN_A))), enabled()),
                defaultPolicy);
        assertThat(p.advisory().comments()).hasSize(1);
        assertThat(codes(p)).doesNotContain("execution.ungrounded_rejected");
    }

    @Test
    void annotateOptInKeepsUngroundedAndEmitsNoRejectedDiagnostic() {
        ReviewExecution annotate = new ReviewExecution(ReviewExecution.MODE_ADVISORY, "local", List.of(),
                VerifierReport.POLICY_ANNOTATE);
        ReviewPacket p = run(service(StubReviewExecutor.returning(
                new AdvisoryComment("c", "info", "real", List.of(ReviewFixtures.CLASS_IN_A)),
                new AdvisoryComment("c", "info", "fake", List.of("java.class:ghost"))), enabled()), annotate);
        assertThat(p.advisory().comments()).hasSize(2);                       // both kept (flagged)
        assertThat(p.advisory().verifierReport().rejected()).isEqualTo(0);
        assertThat(codes(p)).doesNotContain("execution.ungrounded_rejected");
    }

    // ===== Feature 217 (F3): per-call execution.dimensions forwarded to the executor =====

    private static ReviewExecutorConfig enabledWithProfileDimensions() {
        return new ReviewExecutorConfig(true, "http://127.0.0.1:8182/", "m", 0.0, 60, List.of("profileDim"));
    }

    @Test
    void nonEmptyExecutionDimensionsOverrideTheProfileConfig() {
        List<ReviewExecutorConfig> seen = new ArrayList<>();
        ReviewExecution exec = new ReviewExecution(ReviewExecution.MODE_ADVISORY, "local",
                List.of("security", "performance"));
        run(service(StubReviewExecutor.capturing(seen), enabledWithProfileDimensions()), exec);
        assertThat(seen).hasSize(1);
        assertThat(seen.get(0).dimensions()).containsExactly("security", "performance");
    }

    @Test
    void emptyExecutionDimensionsLeaveTheProfileConfigUntouched() {
        List<ReviewExecutorConfig> seen = new ArrayList<>();
        ReviewExecution exec = new ReviewExecution(ReviewExecution.MODE_ADVISORY, "local", List.of());
        run(service(StubReviewExecutor.capturing(seen), enabledWithProfileDimensions()), exec);
        assertThat(seen).hasSize(1);
        assertThat(seen.get(0).dimensions()).containsExactly("profileDim");
    }

    // ===== Feature 221 (F4): role-aware advisory default dimensions forwarded to the executor =====

    /** Enabled config with NO profile dimensions, so the F4 role-default tier applies. */
    private static ReviewExecutorConfig enabledNoDimensions() {
        return new ReviewExecutorConfig(true, "http://127.0.0.1:8182/", "m", 0.0, 60, List.of());
    }

    private List<ReviewExecutorConfig> runRoleCapturing(String role, ReviewExecutorConfig config,
                                                        ReviewExecution exec) {
        List<ReviewExecutorConfig> seen = new ArrayList<>();
        service(StubReviewExecutor.capturing(seen), config).assembleFromSnapshot(
                ReviewFixtures.architectureGraph(), role,
                List.of(new ReviewTarget(ReviewFixtures.CLASS_IN_A, TargetKind.ARTIFACT_ID)),
                List.of(), ReviewControls.defaults(), exec, null);
        return seen;
    }

    private static ReviewExecution advisoryNoDims() {
        return new ReviewExecution(ReviewExecution.MODE_ADVISORY, "local", List.of());
    }

    @Test
    void codeReviewerWithNoExplicitDimensionsForwardsItsRoleDefault() {
        List<ReviewExecutorConfig> seen =
                runRoleCapturing("code-reviewer", enabledNoDimensions(), advisoryNoDims());
        assertThat(seen).hasSize(1);
        assertThat(seen.get(0).dimensions()).containsExactly("correctness", "maintainability", "smells");
    }

    @Test
    void testReviewerWithNoExplicitDimensionsForwardsItsRoleDefault() {
        List<ReviewExecutorConfig> seen =
                runRoleCapturing("test-reviewer", enabledNoDimensions(), advisoryNoDims());
        assertThat(seen).hasSize(1);
        assertThat(seen.get(0).dimensions()).containsExactly("coverage", "testability", "uncovered-callees");
    }

    @Test
    void architectureReviewerWithNoExplicitDimensionsForwardsItsRoleDefault() {
        List<ReviewExecutorConfig> seen =
                runRoleCapturing("architecture-reviewer", enabledNoDimensions(), advisoryNoDims());
        assertThat(seen).hasSize(1);
        assertThat(seen.get(0).dimensions()).containsExactly("coupling", "layering", "cycles");
    }

    @Test
    void perCallDimensionsBeatTheRoleDefault() {
        ReviewExecution exec = new ReviewExecution(ReviewExecution.MODE_ADVISORY, "local",
                List.of("security", "performance"));
        // No profile dimensions, so without the per-call list the role-default would apply.
        List<ReviewExecutorConfig> seen = runRoleCapturing("code-reviewer", enabledNoDimensions(), exec);
        assertThat(seen).hasSize(1);
        assertThat(seen.get(0).dimensions()).containsExactly("security", "performance");
    }

    @Test
    void profileDimensionsBeatTheRoleDefault() {
        // No per-call list; a non-empty profile list wins over the role-default (and is forwarded unchanged).
        List<ReviewExecutorConfig> seen =
                runRoleCapturing("architecture-reviewer", enabledWithProfileDimensions(), advisoryNoDims());
        assertThat(seen).hasSize(1);
        assertThat(seen.get(0).dimensions()).containsExactly("profileDim");
    }

    @Test
    void roleDefaultDimensionsResolverIsRoleSpecificAndGenericForUnknown() {
        assertThat(AssembleReviewContextService.roleDefaultDimensions(ReviewRole.CODE_REVIEWER))
                .containsExactly("correctness", "maintainability", "smells");
        assertThat(AssembleReviewContextService.roleDefaultDimensions(ReviewRole.TEST_REVIEWER))
                .containsExactly("coverage", "testability", "uncovered-callees");
        assertThat(AssembleReviewContextService.roleDefaultDimensions(ReviewRole.ARCHITECTURE_REVIEWER))
                .containsExactly("coupling", "layering", "cycles");
        // Unknown / blank role (null) → the generic fallback (resolver-function guarantee; unreachable live).
        assertThat(AssembleReviewContextService.roleDefaultDimensions(null))
                .containsExactly("correctness", "maintainability");
    }

    // ===== Feature 238: profile roleDimensions override rung (between global and role-default) =====

    private static ReviewExecutorConfig enabledWithRoleDimensions(String role, List<String> dims) {
        return new ReviewExecutorConfig(true, "http://127.0.0.1:8182/", "m", 0.0, 60, List.of(),
                ReviewExecutorConfig.DEFAULT_CONTEXT_TOKENS, java.util.Map.of(),
                java.util.Map.of(role, dims));
    }

    @Test
    void profileRoleDimensionsBeatTheRoleDefault() {
        // No per-call, no global → the profile per-role override wins over the 221 role default.
        List<ReviewExecutorConfig> seen = runRoleCapturing("architecture-reviewer",
                enabledWithRoleDimensions("architecture-reviewer", List.of("archProfileDim")), advisoryNoDims());
        assertThat(seen).hasSize(1);
        assertThat(seen.get(0).dimensions()).containsExactly("archProfileDim");
    }

    @Test
    void globalDimensionsBeatProfileRoleDimensions() {
        // Both global dimensions AND a per-role override set → global wins (precedence preserved).
        ReviewExecutorConfig cfg = new ReviewExecutorConfig(true, "http://127.0.0.1:8182/", "m", 0.0, 60,
                List.of("globalDim"), ReviewExecutorConfig.DEFAULT_CONTEXT_TOKENS, java.util.Map.of(),
                java.util.Map.of("code-reviewer", List.of("roleDim")));
        List<ReviewExecutorConfig> seen = runRoleCapturing("code-reviewer", cfg, advisoryNoDims());
        assertThat(seen).hasSize(1);
        assertThat(seen.get(0).dimensions()).containsExactly("globalDim");
    }

    @Test
    void perCallDimensionsBeatProfileRoleDimensions() {
        ReviewExecution exec = new ReviewExecution(ReviewExecution.MODE_ADVISORY, "local", List.of("callDim"));
        List<ReviewExecutorConfig> seen = runRoleCapturing("test-reviewer",
                enabledWithRoleDimensions("test-reviewer", List.of("roleDim")), exec);
        assertThat(seen).hasSize(1);
        assertThat(seen.get(0).dimensions()).containsExactly("callDim");
    }

    @Test
    void roleDimensionsForADifferentRoleDoNotLeakAndTheDefaultApplies() {
        // Override is for test-reviewer; resolving code-reviewer falls through to its 221 default.
        List<ReviewExecutorConfig> seen = runRoleCapturing("code-reviewer",
                enabledWithRoleDimensions("test-reviewer", List.of("roleDim")), advisoryNoDims());
        assertThat(seen).hasSize(1);
        assertThat(seen.get(0).dimensions()).containsExactly("correctness", "maintainability", "smells");
    }
}
