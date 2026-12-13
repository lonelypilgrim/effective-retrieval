package io.effective.retrieval.core.runtime.review;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.review.ClaimCheck;
import io.effective.retrieval.core.api.model.review.ClaimInput;
import io.effective.retrieval.core.api.model.review.ClaimType;
import io.effective.retrieval.core.api.model.review.ClaimVerdict;
import io.effective.retrieval.core.api.model.review.ReviewControls;
import io.effective.retrieval.core.api.model.review.ReviewExecution;
import io.effective.retrieval.core.api.model.review.ReviewFragment;
import io.effective.retrieval.core.api.model.review.ReviewPacket;
import io.effective.retrieval.core.api.model.review.ReviewTarget;
import io.effective.retrieval.core.api.model.review.TargetKind;
import io.effective.retrieval.core.runtime.coverage.TestCoverageReadModel;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import io.effective.retrieval.core.runtime.structure.ArtifactStructureService;
import io.effective.retrieval.core.runtime.structure.StructureProviderRegistry;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Feature 215 (RC2b): claimChecks through the service facade (structured + designDoc, ordering, role-gated). */
class ClaimChecksReviewerTest {

    private AssembleReviewContextService service() {
        ReviewContextAssembler assembler = new ReviewContextAssembler(
                new ArtifactStructureService(new StructureProviderRegistry(List.of())),
                new TestCoverageReadModel(),
                new GraphTraversalService());
        return new AssembleReviewContextService(new TargetResolver(new ReviewTargetSearchStub()), assembler);
    }

    private ReviewPacket arch(GraphSnapshot g, List<ClaimInput> claims, List<ReviewFragment> fragments) {
        return service().assembleFromSnapshot(g, "architecture-reviewer",
                List.of(new ReviewTarget(ReviewFixtures.CLASS_IN_A, TargetKind.ARTIFACT_ID)),
                fragments, ReviewControls.defaults(), ReviewExecution.defaults(), null, claims);
    }

    private static ClaimInput claim(ClaimType type, String subjectId, String value) {
        return new ClaimInput(type, new ReviewTarget(subjectId, TargetKind.ARTIFACT_ID), value);
    }

    @Test
    void structuredClaimsAreEvaluatedIntoTheDeterministicZone() {
        ReviewPacket p = arch(ReviewFixtures.architectureGraph(),
                List.of(claim(ClaimType.NO_CYCLE, ReviewFixtures.CLASS_IN_A, "")), List.of());
        List<ClaimCheck> checks = p.deterministic().claimChecks();
        assertThat(checks).hasSize(1);
        assertThat(checks.get(0).verdict()).isEqualTo(ClaimVerdict.REFUTED);
        assertThat(checks.get(0).evidence()).containsExactly("modA", "modB", "modA");
    }

    @Test
    void dependsOnlyOnOverACallEdgeViaTheService() {
        // CLASS_IN_A calls CLASS_IN_C (qualifiedName com.example.InC). allowed=com.example → confirmed.
        ReviewPacket confirmed = arch(ReviewFixtures.architectureGraph(),
                List.of(claim(ClaimType.DEPENDS_ONLY_ON, ReviewFixtures.CLASS_IN_A, "com.example")), List.of());
        assertThat(confirmed.deterministic().claimChecks().get(0).verdict()).isEqualTo(ClaimVerdict.CONFIRMED);
        ReviewPacket refuted = arch(ReviewFixtures.architectureGraph(),
                List.of(claim(ClaimType.DEPENDS_ONLY_ON, ReviewFixtures.CLASS_IN_A, "api")), List.of());
        ClaimCheck c = refuted.deterministic().claimChecks().get(0);
        assertThat(c.verdict()).isEqualTo(ClaimVerdict.REFUTED);
        assertThat(c.evidence()).containsExactly("com.example.InC");
    }

    @Test
    void structuredClaimsPrecedeDesignDocParsedClaimsInOrder() {
        List<ClaimInput> structured = List.of(claim(ClaimType.NO_CYCLE, ReviewFixtures.CLASS_IN_A, ""));
        List<ReviewFragment> fragments = List.of(new ReviewFragment("f", "designDoc",
                ReviewFixtures.CLASS_IN_A, null, null, null, "lives in layer modA"));
        ReviewPacket p = arch(ReviewFixtures.architectureGraph(), structured, fragments);
        List<ClaimCheck> checks = p.deterministic().claimChecks();
        assertThat(checks).extracting(ClaimCheck::type)
                .containsExactly("no-cycle", "lives-in-layer"); // structured first, then designDoc
        assertThat(checks.get(1).verdict()).isEqualTo(ClaimVerdict.CONFIRMED); // module modA
    }

    @Test
    void nonArchitectureRolesDoNotEmitClaimChecks() {
        ReviewPacket p = service().assembleFromSnapshot(ReviewFixtures.architectureGraph(), "code-reviewer",
                List.of(new ReviewTarget(ReviewFixtures.CLASS_IN_A, TargetKind.ARTIFACT_ID)),
                List.of(), ReviewControls.defaults(), ReviewExecution.defaults(), null,
                List.of(claim(ClaimType.NO_CYCLE, ReviewFixtures.CLASS_IN_A, "")));
        assertThat(p.deterministic().claimChecks()).isEmpty();
    }

    @Test
    void claimChecksDeterministicZoneIsByteIdenticalAcrossInsertionOrder() {
        List<ClaimInput> claims = List.of(claim(ClaimType.NO_CYCLE, ReviewFixtures.CLASS_IN_A, ""),
                claim(ClaimType.DEPENDS_ONLY_ON, ReviewFixtures.CLASS_IN_A, "com.example"));
        Object canonical = ResponseJson.compact(ReviewPacketWire.toWire(
                arch(ReviewFixtures.architectureGraph(), claims, List.of())).get("deterministic"));
        Object reversed = ResponseJson.compact(ReviewPacketWire.toWire(
                arch(ReviewFixtures.architectureGraphReversed(), claims, List.of())).get("deterministic"));
        assertThat(reversed).isEqualTo(canonical);
    }

    @Test
    void claimChecksTruncatedAtCapWithDiagnosticAndMetaTruncated() {
        java.util.List<ClaimInput> many = new java.util.ArrayList<>();
        for (int i = 0; i < 60; i++) { // > CLAIM_CAP (50)
            many.add(claim(ClaimType.NO_CYCLE, ReviewFixtures.CLASS_IN_A, ""));
        }
        ReviewPacket p = arch(ReviewFixtures.architectureGraph(), many, List.of());
        assertThat(p.deterministic().claimChecks()).hasSize(LegacyClaimCheckAdapter.CLAIM_CAP);
        assertThat(p.meta().truncated()).isTrue();
        assertThat(p.meta().diagnostics()).extracting(d -> d.code()).contains("claimchecks.truncated");
    }

    @Test
    void designDocOnlyClaimsAreEvaluatedWithoutStructuredInput() {
        ReviewPacket p = arch(ReviewFixtures.architectureGraph(), List.of(),
                List.of(new ReviewFragment("f", "designDoc", ReviewFixtures.CLASS_IN_A, null, null, null,
                        "introduces no cycle")));
        List<ClaimCheck> checks = p.deterministic().claimChecks();
        assertThat(checks).hasSize(1);
        assertThat(checks.get(0).type()).isEqualTo("no-cycle");
        assertThat(checks.get(0).verdict()).isEqualTo(ClaimVerdict.REFUTED); // modA is cyclic
    }

    @Test
    void multipleClaimsYieldMultipleVerdictsInOnePacket() {
        List<ClaimInput> claims = List.of(
                claim(ClaimType.NO_CYCLE, ReviewFixtures.CLASS_IN_A, ""),            // REFUTED (cyclic)
                claim(ClaimType.NO_CYCLE, ReviewFixtures.CLASS_IN_C, ""),            // CONFIRMED (clean)
                claim(ClaimType.NO_CYCLE, "java.class:does.NotExist", ""));          // UNVERIFIABLE
        List<ClaimCheck> checks = arch(ReviewFixtures.architectureGraph(), claims, List.of())
                .deterministic().claimChecks();
        assertThat(checks).extracting(ClaimCheck::verdict).containsExactly(
                ClaimVerdict.REFUTED, ClaimVerdict.CONFIRMED, ClaimVerdict.UNVERIFIABLE);
    }

    @Test
    void claimChecksSerializeToTheWireWithAllFields() {
        Object det = ResponseJson.compact(ReviewPacketWire.toWire(arch(ReviewFixtures.architectureGraph(),
                List.of(claim(ClaimType.NO_CYCLE, ReviewFixtures.CLASS_IN_A, "")), List.of()))
                .get("deterministic"));
        String json = det.toString();
        assertThat(json).contains("claimChecks");
        assertThat(json).contains("type=no-cycle");
        assertThat(json).contains("verdict=REFUTED");
        assertThat(json).contains("subject=" + ReviewFixtures.CLASS_IN_A);
    }

    @Test
    void architectureReviewerWithNoClaimsOrDesignDocEmitsEmptyClaimChecks() {
        ReviewPacket p = arch(ReviewFixtures.architectureGraph(), List.of(), List.of());
        assertThat(p.deterministic().claimChecks()).isEmpty();
    }

    @Test
    void claimSubjectResolvedByNameKind() {
        // A name-kind subject is resolved through the resolver (stub maps the simple name to CLASS_IN_A).
        ReviewTargetSearchStub stub = new ReviewTargetSearchStub();
        stub.onName("InA", new io.effective.retrieval.core.api.model.review.Candidate(
                ReviewFixtures.CLASS_IN_A, "java.class", "com.example.InA", "a/InA.java", 5));
        ReviewContextAssembler assembler = new ReviewContextAssembler(
                new ArtifactStructureService(new StructureProviderRegistry(List.of())),
                new TestCoverageReadModel(), new GraphTraversalService());
        AssembleReviewContextService svc = new AssembleReviewContextService(new TargetResolver(stub), assembler);
        ClaimInput nameClaim = new ClaimInput(ClaimType.NO_CYCLE,
                new ReviewTarget("InA", TargetKind.NAME), "");
        ReviewPacket p = svc.assembleFromSnapshot(ReviewFixtures.architectureGraph(), "architecture-reviewer",
                List.of(new ReviewTarget(ReviewFixtures.CLASS_IN_A, TargetKind.ARTIFACT_ID)),
                List.of(), ReviewControls.defaults(), ReviewExecution.defaults(), null, List.of(nameClaim));
        ClaimCheck c = p.deterministic().claimChecks().get(0);
        assertThat(c.subject()).isEqualTo(ReviewFixtures.CLASS_IN_A); // resolved from the name
        assertThat(c.verdict()).isEqualTo(ClaimVerdict.REFUTED);
    }

    @Test
    void livesInLayerViaServiceConfirmsOnModule() {
        // CLASS_IN_A is in module modA → "lives in layer modA" confirms via the module dimension.
        ReviewPacket p = arch(ReviewFixtures.architectureGraph(),
                List.of(claim(ClaimType.LIVES_IN_LAYER, ReviewFixtures.CLASS_IN_A, "modA")), List.of());
        ClaimCheck c = p.deterministic().claimChecks().get(0);
        assertThat(c.verdict()).isEqualTo(ClaimVerdict.CONFIRMED);
        assertThat(c.evidence()).containsExactly("modA");
    }

    @Test
    void designDocDependsOnlyOnEvaluatedEndToEnd() {
        // CLASS_IN_A calls CLASS_IN_C (com.example.InC); a designDoc claim "depends only on com.example" confirms.
        ReviewPacket p = arch(ReviewFixtures.architectureGraph(), List.of(),
                List.of(new ReviewFragment("f", "designDoc", ReviewFixtures.CLASS_IN_A, null, null, null,
                        "InA depends only on com.example")));
        ClaimCheck c = p.deterministic().claimChecks().get(0);
        assertThat(c.type()).isEqualTo("depends-only-on");
        assertThat(c.value()).isEqualTo("com.example");
        assertThat(c.verdict()).isEqualTo(ClaimVerdict.CONFIRMED);
    }

    @Test
    void structuredAndDesignDocClaimsAboutDifferentSubjectsCoexist() {
        List<ClaimInput> structured = List.of(claim(ClaimType.NO_CYCLE, ReviewFixtures.CLASS_IN_C, ""));
        List<ReviewFragment> fragments = List.of(new ReviewFragment("f", "designDoc",
                ReviewFixtures.CLASS_IN_A, null, null, null, "introduces no cycle"));
        List<ClaimCheck> checks = arch(ReviewFixtures.architectureGraph(), structured, fragments)
                .deterministic().claimChecks();
        assertThat(checks).hasSize(2);
        assertThat(checks.get(0).subject()).isEqualTo(ReviewFixtures.CLASS_IN_C); // structured first
        assertThat(checks.get(0).verdict()).isEqualTo(ClaimVerdict.CONFIRMED); // modC clean
        assertThat(checks.get(1).subject()).isEqualTo(ReviewFixtures.CLASS_IN_A); // designDoc
        assertThat(checks.get(1).verdict()).isEqualTo(ClaimVerdict.REFUTED); // modA cyclic
    }

    @Test
    void advisoryModeStillDegradesToPacketOnlyWithClaimChecksPresent() {
        // execution.mode=advisory on architecture-reviewer: claimChecks (Zone-1) still produced; advisory zone
        // remains absent (packet-only parity) and the degrade diagnostic is emitted.
        ReviewExecution advisory = new ReviewExecution(ReviewExecution.MODE_ADVISORY, "local", List.of());
        ReviewPacket p = service().assembleFromSnapshot(ReviewFixtures.architectureGraph(),
                "architecture-reviewer",
                List.of(new ReviewTarget(ReviewFixtures.CLASS_IN_A, TargetKind.ARTIFACT_ID)),
                List.of(), ReviewControls.defaults(), advisory, null,
                List.of(claim(ClaimType.NO_CYCLE, ReviewFixtures.CLASS_IN_A, "")));
        assertThat(p.deterministic().claimChecks()).hasSize(1);
        assertThat(p.meta().diagnostics()).extracting(d -> d.code())
                .contains("execution.degraded_packet_only");
        assertThat(ReviewPacketWire.toWire(p).toString()).doesNotContain("advisory\"");
    }

    @Test
    void architectureFactsSectionsAndClaimChecksCoexistInOnePacket() {
        ReviewPacket p = arch(ReviewFixtures.architectureGraph(),
                List.of(claim(ClaimType.NO_CYCLE, ReviewFixtures.CLASS_IN_A, "")), List.of());
        assertThat(p.deterministic().targets().get(0).architecture()).isNotNull(); // RC2a facts
        assertThat(p.deterministic().claimChecks()).hasSize(1); // RC2b claimChecks
    }

    @Test
    void unresolvedClaimSubjectIsUnverifiable() {
        ReviewPacket p = arch(ReviewFixtures.architectureGraph(),
                List.of(claim(ClaimType.NO_CYCLE, "java.class:does.NotExist", "")), List.of());
        ClaimCheck c = p.deterministic().claimChecks().get(0);
        assertThat(c.verdict()).isEqualTo(ClaimVerdict.UNVERIFIABLE);
    }
}
