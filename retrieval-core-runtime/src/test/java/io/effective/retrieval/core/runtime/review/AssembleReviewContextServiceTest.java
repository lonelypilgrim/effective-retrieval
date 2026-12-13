package io.effective.retrieval.core.runtime.review;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.GenerationFreshnessState;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.review.ReviewControls;
import io.effective.retrieval.core.api.model.review.ReviewDiagnostic;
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
 * Feature 212 (RC1a, T017): role dispatch + degradation + unhappy paths of the service facade. Exact
 * diagnostics codes and empty-body assertions (SC-009/SC-010, US1#4/5/7).
 */
class AssembleReviewContextServiceTest {

    private AssembleReviewContextService service() {
        TargetResolver resolver = new TargetResolver(new ReviewTargetSearchStub());
        ReviewContextAssembler assembler = new ReviewContextAssembler(
                new ArtifactStructureService(new StructureProviderRegistry(List.of())),
                new TestCoverageReadModel(),
                new GraphTraversalService());
        return new AssembleReviewContextService(resolver, assembler);
    }

    private ReviewPacket run(GraphSnapshot snapshot, String role, ReviewExecution execution,
                             List<ReviewTarget> targets) {
        return service().assembleFromSnapshot(snapshot, role, targets, List.of(),
                ReviewControls.defaults(), execution, null);
    }

    private static List<String> codes(ReviewPacket packet) {
        return packet.meta().diagnostics().stream().map(ReviewDiagnostic::code).toList();
    }

    private static List<ReviewTarget> subject() {
        return List.of(new ReviewTarget(ReviewFixtures.SUBJECT, TargetKind.ARTIFACT_ID));
    }

    @Test
    void architectureReviewerIsImplementedAndReturnsAPacket() {
        // Feature 214 (RC2a): architecture-reviewer is now implemented — returns a packet, NOT role.not_available.
        // Facts behavior is covered by ArchitectureReviewerTest.
        ReviewPacket packet = run(ReviewFixtures.codeReviewerGraph(), "architecture-reviewer",
                ReviewExecution.defaults(), subject());
        assertThat(codes(packet)).doesNotContain("role.not_available");
        assertThat(packet.meta().role()).isEqualTo("architecture-reviewer");
        assertThat(packet.deterministic().targets()).hasSize(1);
    }

    @Test
    void unrecognizedRoleReturnsRoleNotAvailable() {
        ReviewPacket packet = run(ReviewFixtures.codeReviewerGraph(), "wizard-reviewer",
                ReviewExecution.defaults(), subject());
        assertThat(codes(packet)).contains("role.not_available");
        assertThat(packet.deterministic().targets()).isEmpty();
        // Resolution verdict still honest: the subject resolved EXACT.
        assertThat(packet.meta().resolvedTargets()).hasSize(1);
        ReviewDiagnostic role = packet.meta().diagnostics().stream()
                .filter(d -> d.code().equals("role.not_available")).findFirst().orElseThrow();
        assertThat(role.message()).contains("wizard-reviewer").contains("not a recognized reviewer role");
    }

    @Test
    void testReviewerIsImplementedAndReturnsAPacket() {
        // Feature 213 (RC1b): test-reviewer is now implemented — it returns a packet, NOT role.not_available
        // (regression guard against the RC1a short-circuit). Behavior detail is covered by ReviewTestReviewerTest.
        ReviewPacket packet = run(ReviewFixtures.codeReviewerGraph(), "test-reviewer",
                ReviewExecution.defaults(), subject());
        assertThat(codes(packet)).doesNotContain("role.not_available");
        assertThat(packet.meta().role()).isEqualTo("test-reviewer");
        assertThat(packet.deterministic().targets()).hasSize(1);
    }

    @Test
    void advisoryModeDegradesToPacketOnlyWithDiagnosticAndNoAdvisoryKey() {
        ReviewExecution advisory = new ReviewExecution(ReviewExecution.MODE_ADVISORY, "local", List.of());
        ReviewPacket packet = run(ReviewFixtures.codeReviewerGraph(), "code-reviewer", advisory, subject());
        assertThat(codes(packet)).contains("execution.degraded_packet_only");
        // The wire payload has NO advisory key (FR-011 / SC-010).
        assertThat(ReviewPacketWire.toWire(packet)).doesNotContainKey("advisory");
        // The body is still produced for the resolved target (advisory degrades, never fails).
        assertThat(packet.deterministic().targets()).hasSize(1);
    }

    @Test
    void emptyTargetsReturnsTargetsEmptyErrorWithNoBody() {
        ReviewPacket packet = run(ReviewFixtures.codeReviewerGraph(), "code-reviewer",
                ReviewExecution.defaults(), List.of());
        ReviewDiagnostic err = packet.meta().diagnostics().stream()
                .filter(d -> d.code().equals("targets.empty")).findFirst().orElseThrow();
        assertThat(err.severity()).isEqualTo(ReviewDiagnostic.ERROR);
        assertThat(packet.deterministic().targets()).isEmpty();
    }

    @Test
    void notIndexedSnapshotReturnsHonestEmptyEnvelope() {
        GraphSnapshot empty = ReviewFixtures.builder().empty();
        ReviewPacket packet = run(empty, "code-reviewer", ReviewExecution.defaults(), subject());
        assertThat(packet.meta().freshness()).isEqualTo(GenerationFreshnessState.NOT_INDEXED);
        assertThat(codes(packet)).contains("freshness.not_indexed");
        assertThat(packet.deterministic().targets()).isEmpty();
        // FR-022: bounds/cursor/responseConfidence are present even on the NOT_INDEXED envelope.
        assertThat(packet.meta().bounds()).isNotNull();
        assertThat(packet.meta().responseConfidence()).isNotNull();
    }

    @Test
    void codeReviewerRunsSmellDetectorAndBuildsBody() {
        // Feature 225 (AC6 re-baseline): the smell detector now runs for code-reviewer (the architecture facts
        // index is built for smells-including roles, critique C1), so smells.detector_unavailable is NOT
        // emitted. The subject (module=root, acyclic — no module node) is a degree-hub in this tiny graph
        // (afferent=5: callerOne, callerTwo, dependent, the test's calls + tests edges; efferent=2: the two
        // callees), so exactly one dependency.hub finding is produced. It is NOT in a cyclic module, so NO
        // dependency.cycle finding.
        ReviewPacket packet = run(ReviewFixtures.codeReviewerGraph(), "code-reviewer",
                ReviewExecution.defaults(), subject());
        assertThat(codes(packet)).doesNotContain("smells.detector_unavailable");
        assertThat(packet.deterministic().targets()).hasSize(1);
        var smells = packet.deterministic().targets().get(0).smells();
        assertThat(smells.detectorAvailable()).isTrue();
        assertThat(smells.findings()).hasSize(1);
        var hub = smells.findings().get(0);
        assertThat(hub.get("smellKind")).isEqualTo("dependency.hub");
        assertThat(hub.get("artifactId")).isEqualTo(ReviewFixtures.SUBJECT);
        assertThat(hub.get("smellId")).isEqualTo("dependency.hub:" + ReviewFixtures.SUBJECT);
        assertThat(hub.get("severity")).isEqualTo("info");
        @SuppressWarnings("unchecked")
        var metrics = (java.util.Map<String, Object>) hub.get("metrics");
        assertThat(metrics).containsExactly(java.util.Map.entry("afferent", 5),
                java.util.Map.entry("efferent", 2));
        assertThat(packet.meta().freshness()).isEqualTo(GenerationFreshnessState.CURRENT);
        // FollowUp handles point at the documented tools (FR-014).
        assertThat(packet.deterministic().followUp()).extracting(f -> f.tool())
                .contains("impact", "get_test_coverage", "describe_artifact_structure", "assemble_fix_context");
    }

    @Test
    void unresolvedTargetIsReportedAndDoesNotFailResolvableTargets() {
        ReviewPacket packet = service().assembleFromSnapshot(ReviewFixtures.codeReviewerGraph(),
                "code-reviewer",
                List.of(new ReviewTarget(ReviewFixtures.SUBJECT, TargetKind.ARTIFACT_ID),
                        new ReviewTarget("java.method:nope", TargetKind.ARTIFACT_ID)),
                List.of(), ReviewControls.defaults(), ReviewExecution.defaults(), null);
        assertThat(packet.meta().resolvedTargets()).hasSize(1);
        assertThat(packet.meta().unresolvedTargets()).hasSize(1);
        assertThat(codes(packet)).contains("target.unresolved");
        // The packet still returns a body for the resolvable target (non-fatal).
        assertThat(packet.deterministic().targets()).hasSize(1);
    }
}
