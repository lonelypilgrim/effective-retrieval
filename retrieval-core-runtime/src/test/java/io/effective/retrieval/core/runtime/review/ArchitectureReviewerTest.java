package io.effective.retrieval.core.runtime.review;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.review.ArchitectureSection;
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
 * Feature 214 (RC2a): the architecture-reviewer role + per-target architecture facts, exercised through the
 * service facade (role token {@code architecture-reviewer}). Exact / explicit-tolerance assertions.
 */
class ArchitectureReviewerTest {

    private AssembleReviewContextService service() {
        ReviewContextAssembler assembler = new ReviewContextAssembler(
                new ArtifactStructureService(new StructureProviderRegistry(List.of())),
                new TestCoverageReadModel(),
                new GraphTraversalService());
        return new AssembleReviewContextService(new TargetResolver(new ReviewTargetSearchStub()), assembler);
    }

    private ReviewPacket review(GraphSnapshot snapshot, String artifactId, ReviewControls controls) {
        return service().assembleFromSnapshot(snapshot, "architecture-reviewer",
                List.of(new ReviewTarget(artifactId, TargetKind.ARTIFACT_ID)), List.of(), controls,
                ReviewExecution.defaults(), null);
    }

    private static ArchitectureSection arch(ReviewPacket packet) {
        return packet.deterministic().targets().get(0).architecture();
    }

    // ===== AC1 instability =====

    @Test
    void architectureInstabilityForTheTargetsModule() {
        ArchitectureSection a = arch(review(ReviewFixtures.architectureGraph(), ReviewFixtures.CLASS_IN_A,
                ReviewControls.defaults()));
        assertThat(a.module()).isEqualTo("modA");
        assertThat(a.instability().ce()).isEqualTo(1);
        assertThat(a.instability().ca()).isEqualTo(2);
        assertThat(a.instability().value()).isCloseTo(0.333, within(0.001));
    }

    @Test
    void instabilityNullWhenModuleUnknown() {
        ArchitectureSection a = arch(review(ReviewFixtures.architectureGraph(),
                ReviewFixtures.CLASS_NO_MODULE, ReviewControls.defaults()));
        assertThat(a.module()).isEqualTo("root");
        assertThat(a.instability()).isNull();
    }

    // ===== AC2 cycle =====

    @Test
    void cyclicTargetReportsExactCyclePath() {
        ArchitectureSection a = arch(review(ReviewFixtures.architectureGraph(), ReviewFixtures.CLASS_IN_A,
                ReviewControls.defaults()));
        assertThat(a.cyclic()).isTrue();
        assertThat(a.cyclePath()).containsExactly("modA", "modB", "modA");
    }

    @Test
    void cleanModuleTargetIsNotCyclic() {
        ArchitectureSection a = arch(review(ReviewFixtures.architectureGraph(), ReviewFixtures.CLASS_IN_C,
                ReviewControls.defaults()));
        assertThat(a.cyclic()).isFalse();
        assertThat(a.cyclePath()).isEmpty();
    }

    // ===== AC3 hub =====

    @Test
    void hubReportsExactDegrees() {
        ArchitectureSection a = arch(review(ReviewFixtures.architectureGraph(), ReviewFixtures.CLASS_IN_A,
                ReviewControls.defaults()));
        assertThat(a.hub().afferent()).isEqualTo(1);
        assertThat(a.hub().efferent()).isEqualTo(1);
        assertThat(a.hub().isHub()).isTrue();
    }

    @Test
    void architectureRoleFieldIsEmptyWhenTargetIsUnclassified() {
        // Fixture targets carry no architecturalRole field → the facts section reports an empty role string
        // (honest absence), not a fabricated classification.
        ArchitectureSection a = arch(review(ReviewFixtures.architectureGraph(), ReviewFixtures.CLASS_IN_C,
                ReviewControls.defaults()));
        assertThat(a.role()).isEmpty();
    }

    // ===== AC4 role routing =====

    @Test
    void architectureReviewerReturnsAPacketNotRoleNotAvailable() {
        ReviewPacket packet = review(ReviewFixtures.architectureGraph(), ReviewFixtures.CLASS_IN_A,
                ReviewControls.defaults());
        assertThat(packet.meta().diagnostics()).extracting(ReviewDiagnostic::code)
                .doesNotContain("role.not_available");
        assertThat(packet.meta().role()).isEqualTo("architecture-reviewer");
        assertThat(packet.deterministic().targets()).hasSize(1);
    }

    // ===== AC5 default sections =====

    @Test
    void defaultSectionsAreArchitectureStructureSmellsOnly() {
        TargetReview r = review(ReviewFixtures.architectureGraph(), ReviewFixtures.CLASS_IN_A,
                ReviewControls.defaults()).deterministic().targets().get(0);
        assertThat(r.architecture()).isNotNull();
        assertThat(r.structure()).isNotNull();
        assertThat(r.smells()).isNotNull();
        assertThat(r.neighborhood()).isNull();
        assertThat(r.impact()).isNull();
        assertThat(r.coverage()).isNull();
    }

    // ===== controls.include override =====

    @Test
    void controlsIncludeOverrideCanRequestOnlyArchitecture() {
        ReviewControls onlyArch = new ReviewControls(List.of("architecture"), 1, Confidence.INFERRED,
                50, 32768, 25);
        TargetReview r = review(ReviewFixtures.architectureGraph(), ReviewFixtures.CLASS_IN_A, onlyArch)
                .deterministic().targets().get(0);
        assertThat(r.architecture()).isNotNull();
        assertThat(r.structure()).isNull();
        assertThat(r.smells()).isNull();
    }

    // ===== cyclePath budget: top keep-priority — never trimmed before other lists =====

    @Test
    void cyclePathSurvivesAnExtremeTotalBudget() {
        // maxContextItems=1: cyclePath (3 entries) ranks FIRST in keep-priority, so it is kept and the
        // larger structure.members list is trimmed instead — the cycle evidence is never silently lost.
        ReviewControls tiny = new ReviewControls(List.of("architecture", "structure"), 1, Confidence.INFERRED,
                1, 32768, 25);
        ReviewPacket packet = review(ReviewFixtures.architectureGraph(), ReviewFixtures.CLASS_IN_A, tiny);
        ArchitectureSection a = arch(packet);
        // cyclePath has 3 entries (modA,modB,modA) > the budget of 1; as TOP keep-priority it gets the budget
        // first and is trimmed honestly (truncated flag), never silently dropped; meta.truncated flips.
        assertThat(a.cyclic()).isTrue();
        assertThat(a.cyclePath()).hasSize(1);
        assertThat(a.cyclePathTruncated()).isTrue();
        assertThat(packet.meta().truncated()).isTrue();
        assertThat(packet.meta().cursor()).isNotNull();
    }

    // ===== multi-target =====

    @Test
    void multiTargetArchitectureSectionsInInputOrder() {
        ReviewPacket packet = service().assembleFromSnapshot(ReviewFixtures.architectureGraph(),
                "architecture-reviewer",
                List.of(new ReviewTarget(ReviewFixtures.CLASS_IN_A, TargetKind.ARTIFACT_ID),
                        new ReviewTarget(ReviewFixtures.CLASS_IN_C, TargetKind.ARTIFACT_ID)),
                List.of(), ReviewControls.defaults(), ReviewExecution.defaults(), null);
        List<TargetReview> targets = packet.deterministic().targets();
        assertThat(targets).extracting(TargetReview::artifactId)
                .containsExactly(ReviewFixtures.CLASS_IN_A, ReviewFixtures.CLASS_IN_C);
        // first target (modA) is cyclic; second (modC) is clean — distinct per-target facts, order preserved.
        assertThat(targets.get(0).architecture().cyclic()).isTrue();
        assertThat(targets.get(0).architecture().module()).isEqualTo("modA");
        assertThat(targets.get(1).architecture().cyclic()).isFalse();
        assertThat(targets.get(1).architecture().module()).isEqualTo("modC");
    }

    // ===== wire shape =====

    @Test
    void architectureSectionSerializesAllFactsToTheWire() {
        Object det = ResponseJson.compact(ReviewPacketWire.toWire(
                review(ReviewFixtures.architectureGraph(), ReviewFixtures.CLASS_IN_A,
                        ReviewControls.defaults())).get("deterministic"));
        String json = det.toString();
        assertThat(json).contains("module=modA");
        assertThat(json).contains("instability");
        assertThat(json).contains("cyclic=true");
        assertThat(json).contains("cyclePath=[modA, modB, modA]");
        assertThat(json).contains("hub");
        // packet-only: no advisory key anywhere.
        assertThat(json).doesNotContain("advisory");
    }

    // ===== SC-006 determinism =====

    @Test
    void deterministicZoneIsByteIdenticalAcrossInsertionOrder() {
        Object canonical = ResponseJson.compact(ReviewPacketWire.toWire(
                review(ReviewFixtures.architectureGraph(), ReviewFixtures.CLASS_IN_A,
                        ReviewControls.defaults())).get("deterministic"));
        Object reversed = ResponseJson.compact(ReviewPacketWire.toWire(
                review(ReviewFixtures.architectureGraphReversed(), ReviewFixtures.CLASS_IN_A,
                        ReviewControls.defaults())).get("deterministic"));
        assertThat(reversed).isEqualTo(canonical);
    }
}
