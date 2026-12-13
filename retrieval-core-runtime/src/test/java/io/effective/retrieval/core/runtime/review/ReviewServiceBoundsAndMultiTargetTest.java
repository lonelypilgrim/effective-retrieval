package io.effective.retrieval.core.runtime.review;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.review.FollowUp;
import io.effective.retrieval.core.api.model.review.Neighbor;
import io.effective.retrieval.core.api.model.review.ReviewControls;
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
 * Feature 212 (RC1a) coverage uplift: DISTINCT service-level behaviors that the golden / matrix / wire tests
 * do not exercise — the {@code maxResponseSize} soft-floor clamp reflected in {@code meta.bounds}, the
 * null-controls-to-defaults path, the per-control bounds mirror, the SHARED-truncation-sink composite cursor
 * across a MULTI-target packet (truncating one target's section flips the whole-packet {@code truncated} +
 * sets the composite cursor while the OTHER target's body stays complete), the {@code followUp}
 * lexicographically-smallest-id rule across multiple targets, and the multi-target byte stamp identity. Every
 * assertion is on exact observable values.
 */
class ReviewServiceBoundsAndMultiTargetTest {

    private static final ObjectMapper JSON = new ObjectMapper();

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

    private ReviewPacket run(GraphSnapshot snapshot, List<ReviewTarget> targets, ReviewControls controls) {
        return service().assembleFromSnapshot(snapshot, "code-reviewer", targets, List.of(), controls,
                ReviewExecution.defaults(), null);
    }

    // ===== maxResponseSize soft-floor clamp (MIN_RESPONSE_FLOOR = 1024) =====

    @Test
    void belowFloorMaxResponseSizeIsClampedUpToOneThousandTwentyFourInBounds() {
        ReviewControls tiny = new ReviewControls(List.of(), 1, Confidence.INFERRED, 50, 16, 25);
        ReviewPacket packet = run(ReviewFixtures.codeReviewerGraph(),
                List.of(byId(ReviewFixtures.SUBJECT)), tiny);
        assertThat(packet.meta().bounds().maxResponseSize()).isEqualTo(1024);
    }

    @Test
    void atFloorMaxResponseSizeIsPassedThroughUnchanged() {
        ReviewControls atFloor = new ReviewControls(List.of(), 1, Confidence.INFERRED, 50, 1024, 25);
        ReviewPacket packet = run(ReviewFixtures.codeReviewerGraph(),
                List.of(byId(ReviewFixtures.SUBJECT)), atFloor);
        assertThat(packet.meta().bounds().maxResponseSize()).isEqualTo(1024);
    }

    @Test
    void aboveFloorMaxResponseSizeIsPassedThroughUnchanged() {
        ReviewControls big = new ReviewControls(List.of(), 1, Confidence.INFERRED, 50, 65536, 25);
        ReviewPacket packet = run(ReviewFixtures.codeReviewerGraph(),
                List.of(byId(ReviewFixtures.SUBJECT)), big);
        assertThat(packet.meta().bounds().maxResponseSize()).isEqualTo(65536);
    }

    @Test
    void nullControlsResolveToDocumentedDefaultsInBounds() {
        ReviewPacket packet = service().assembleFromSnapshot(ReviewFixtures.codeReviewerGraph(),
                "code-reviewer", List.of(byId(ReviewFixtures.SUBJECT)), List.of(), null,
                ReviewExecution.defaults(), null);
        assertThat(packet.meta().bounds().maxContextItems())
                .isEqualTo(ReviewControls.DEFAULT_MAX_CONTEXT_ITEMS);
        assertThat(packet.meta().bounds().perSectionCap())
                .isEqualTo(ReviewControls.DEFAULT_PER_SECTION_CAP);
        assertThat(packet.meta().bounds().maxResponseSize())
                .isEqualTo(ReviewControls.DEFAULT_MAX_RESPONSE_SIZE);
    }

    @Test
    void boundsMirrorTheSuppliedMaxContextItemsAndPerSectionCap() {
        ReviewControls custom = new ReviewControls(List.of(), 1, Confidence.INFERRED, 33, 32768, 7);
        ReviewPacket packet = run(ReviewFixtures.codeReviewerGraph(),
                List.of(byId(ReviewFixtures.SUBJECT)), custom);
        assertThat(packet.meta().bounds().maxContextItems()).isEqualTo(33);
        assertThat(packet.meta().bounds().perSectionCap()).isEqualTo(7);
    }

    // ===== shared truncation sink → composite cursor across a multi-target packet =====

    @Test
    void truncatingOneTargetsSectionFlipsWholePacketTruncatedWithCompositeCursor() {
        // canonical graph, perSectionCap=1: the SUBJECT has 2 callees → its callees truncate. CALLEE_EXACT is
        // a leaf (no neighbors) that does NOT truncate. The SHARED sink makes the WHOLE packet report
        // truncated + the composite "review:truncated" cursor on the strength of the SUBJECT body alone.
        ReviewControls capped = new ReviewControls(List.of(), 1, Confidence.HEURISTIC, 50, 32768, 1);
        ReviewPacket packet = run(ReviewFixtures.codeReviewerGraph(),
                List.of(byId(ReviewFixtures.CALLEE_EXACT), byId(ReviewFixtures.SUBJECT)), capped);
        assertThat(packet.meta().truncated()).isTrue();
        assertThat(packet.meta().cursor()).isEqualTo("review:truncated");
    }

    @Test
    void inAMultiTargetPacketTheNonTruncatedTargetBodyStaysComplete() {
        // multiTargetGraph: SUBJECT has 1 callee (calleeExact), SUBJECT_TWO has 1 callee (calleeOfTwo). With
        // perSectionCap=1 NEITHER neighborhood section truncates → packet is NOT truncated and both bodies
        // carry their single callee in full.
        ReviewControls cap1 = new ReviewControls(List.of(), 1, Confidence.HEURISTIC, 50, 32768, 1);
        ReviewPacket packet = run(ReviewFixtures.multiTargetGraph(),
                List.of(byId(ReviewFixtures.SUBJECT), byId(ReviewFixtures.SUBJECT_TWO)), cap1);
        assertThat(packet.meta().truncated()).isFalse();
        assertThat(packet.meta().cursor()).isNull();
        TargetReview second = packet.deterministic().targets().get(1);
        assertThat(second.neighborhood().callees().neighbors()).extracting(Neighbor::artifactId)
                .containsExactly(ReviewFixtures.CALLEE_OF_TWO);
        assertThat(second.neighborhood().callees().truncated()).isFalse();
    }

    // ===== followUp lexicographically-smallest resolved id across multiple targets =====

    @Test
    void followUpArgsUseTheLexicographicallySmallestResolvedArtifactIdRegardlessOfInputOrder() {
        // Input order is subjectTwo THEN subject, but "java.method:subject" < "java.method:subjectTwo"
        // lexicographically, so EVERY followUp arg must carry subject (the smallest), not subjectTwo.
        ReviewPacket packet = run(ReviewFixtures.multiTargetGraph(),
                List.of(byId(ReviewFixtures.SUBJECT_TWO), byId(ReviewFixtures.SUBJECT)),
                ReviewControls.defaults());
        List<FollowUp> followUp = packet.deterministic().followUp();
        assertThat(followUp).extracting(FollowUp::tool)
                .containsExactly("impact", "get_test_coverage", "describe_artifact_structure",
                        "assemble_fix_context");
        assertThat(followUp).allSatisfy(f ->
                assertThat(f.args()).containsEntry("artifactId", ReviewFixtures.SUBJECT));
    }

    // ===== minConfidence EXACT membership through the service path (not the assembler directly) =====

    @Test
    void minConfidenceExactThroughServiceKeepsOnlyTheExactCallee() {
        ReviewControls exactOnly = new ReviewControls(List.of(), 1, Confidence.EXACT, 50, 32768, 25);
        ReviewPacket packet = run(ReviewFixtures.calleesOnlyGraph(),
                List.of(byId(ReviewFixtures.SUBJECT)), exactOnly);
        assertThat(packet.deterministic().targets().get(0).neighborhood().callees().neighbors())
                .extracting(Neighbor::artifactId)
                .containsExactly(ReviewFixtures.CALLEE_EXACT);
    }

    @Test
    void minConfidenceHeuristicThroughServiceKeepsBothCallees() {
        ReviewControls keepAll = new ReviewControls(List.of(), 1, Confidence.HEURISTIC, 50, 32768, 25);
        ReviewPacket packet = run(ReviewFixtures.calleesOnlyGraph(),
                List.of(byId(ReviewFixtures.SUBJECT)), keepAll);
        assertThat(packet.deterministic().targets().get(0).neighborhood().callees().neighbors())
                .extracting(Neighbor::artifactId)
                .containsExactly(ReviewFixtures.CALLEE_EXACT, ReviewFixtures.CALLEE_HEUR);
    }

    // ===== multi-target byte stamp identity =====

    @Test
    void serializedByteSizeEqualsMeasuredWireBytesForTwoTargetPacket() {
        ReviewPacket packet = run(ReviewFixtures.multiTargetGraph(),
                List.of(byId(ReviewFixtures.SUBJECT), byId(ReviewFixtures.SUBJECT_TWO)),
                ReviewControls.defaults());
        int stamped = packet.meta().bounds().serializedByteSize();
        int measured = ReviewPacketWire.serializedWireSize(packet);
        assertThat(stamped).isEqualTo(measured).isPositive();
    }

    @Test
    void serializedByteSizeEqualsCompactWireBytesForTwoTargetPacket() throws Exception {
        ReviewPacket packet = run(ReviewFixtures.multiTargetGraph(),
                List.of(byId(ReviewFixtures.SUBJECT), byId(ReviewFixtures.SUBJECT_TWO)),
                ReviewControls.defaults());
        byte[] compact = JSON.writeValueAsBytes(ResponseJson.compact(ReviewPacketWire.toWire(packet)));
        assertThat(packet.meta().bounds().serializedByteSize()).isEqualTo(compact.length).isPositive();
    }

    @Test
    void twoTargetDeterministicZoneCarriesBothBodiesInInputOrder() {
        ReviewPacket packet = run(ReviewFixtures.multiTargetGraph(),
                List.of(byId(ReviewFixtures.SUBJECT_TWO), byId(ReviewFixtures.SUBJECT)),
                ReviewControls.defaults());
        // Bodies follow INPUT order (subjectTwo first here), even though followUp uses the smallest id.
        assertThat(packet.deterministic().targets()).extracting(TargetReview::artifactId)
                .containsExactly(ReviewFixtures.SUBJECT_TWO, ReviewFixtures.SUBJECT);
    }

    @Test
    void twoTargetPacketIsByteIdenticalAcrossAdversarialGraphInsertionOrderForFixedInputOrder() throws Exception {
        // For a FIXED input target order, the per-target bodies are byte-identical whether the underlying
        // graph was inserted forward or reversed — proving the within-body SORT (not graph insertion order)
        // drives the bytes. (Input-target order itself is preserved verbatim and is the caller's contract.)
        List<ReviewTarget> order = List.of(byId(ReviewFixtures.SUBJECT), byId(ReviewFixtures.SUBJECT_TWO));
        byte[] forward = detZoneBytes(ReviewFixtures.multiTargetGraph(), order);
        byte[] reversed = detZoneBytes(ReviewFixtures.multiTargetGraphReversed(), order);
        assertThat(reversed).isEqualTo(forward);
    }

    private byte[] detZoneBytes(GraphSnapshot snapshot, List<ReviewTarget> targets) throws Exception {
        ReviewPacket packet = run(snapshot, targets, ReviewControls.defaults());
        Object wire = ResponseJson.compact(ReviewPacketWire.toWire(packet).get("deterministic"));
        return JSON.writeValueAsBytes(wire);
    }

    // ===== rollup empty-resolved branch =====

    @Test
    void allTargetsUnresolvedYieldsInferredRollupEmptyFollowUpAndNoBodies() {
        // Two artifactId misses → zero resolved. The rollup's resolved.isEmpty() branch returns INFERRED.
        ReviewPacket packet = run(ReviewFixtures.codeReviewerGraph(),
                List.of(byId("java.method:ghostA"), byId("java.method:ghostB")), ReviewControls.defaults());
        assertThat(packet.meta().resolvedTargets()).isEmpty();
        assertThat(packet.meta().unresolvedTargets()).hasSize(2);
        assertThat(packet.meta().responseConfidence()).isEqualTo(Confidence.INFERRED);
        assertThat(packet.deterministic().followUp()).isEmpty();
        assertThat(packet.deterministic().targets()).isEmpty();
    }

    // ===== neighborhoodHops honored through the service path =====

    @Test
    void neighborhoodHopsTwoThroughServiceSurfacesTheTwoHopDependent() {
        // far → near → subject. hops=2 through the SERVICE (not the assembler directly) must include far.
        ReviewControls twoHops = new ReviewControls(List.of(), 2, Confidence.HEURISTIC, 50, 32768, 25);
        ReviewPacket packet = run(ReviewFixtures.twoHopImpactGraph(),
                List.of(byId(ReviewFixtures.SUBJECT)), twoHops);
        var refs = packet.deterministic().targets().get(0).impact().reverseImpact();
        assertThat(refs).extracting(r -> r.artifactId())
                .containsExactly("java.method:near", "java.method:far");
        assertThat(refs).extracting(r -> r.hops()).containsExactly(1, 2);
    }

    @Test
    void neighborhoodHopsOneThroughServiceExcludesTheTwoHopDependent() {
        ReviewControls oneHop = new ReviewControls(List.of(), 1, Confidence.HEURISTIC, 50, 32768, 25);
        ReviewPacket packet = run(ReviewFixtures.twoHopImpactGraph(),
                List.of(byId(ReviewFixtures.SUBJECT)), oneHop);
        assertThat(packet.deterministic().targets().get(0).impact().reverseImpact())
                .extracting(r -> r.artifactId()).containsExactly("java.method:near");
    }

    // ===== include subsetting through the service is reflected on the wire =====

    @Test
    void includeOnlyStructureThroughServiceEmitsOnlyStructureOnTheWire() {
        ReviewControls structureOnly = new ReviewControls(List.of("structure"), 1, Confidence.INFERRED,
                50, 32768, 25);
        ReviewPacket packet = run(ReviewFixtures.codeReviewerGraph(),
                List.of(byId(ReviewFixtures.SUBJECT)), structureOnly);
        @SuppressWarnings("unchecked")
        var det = (java.util.Map<String, Object>) ReviewPacketWire.toWire(packet).get("deterministic");
        @SuppressWarnings("unchecked")
        var targets = (List<java.util.Map<String, Object>>) det.get("targets");
        var body = targets.get(0);
        assertThat(body).containsKey("structure");
        assertThat(body).doesNotContainKeys("neighborhood", "impact", "coverage", "smells");
        // include omits "smells", so NO smells.detector_unavailable diagnostic is emitted.
        assertThat(packet.meta().diagnostics()).extracting(d -> d.code())
                .doesNotContain("smells.detector_unavailable");
    }

    @Test
    void minConfidenceInferredDefaultThroughServiceFiltersTheHeuristicCallee() {
        // Through the SERVICE with the documented default (INFERRED), the HEURISTIC callee is excluded.
        ReviewPacket packet = run(ReviewFixtures.calleesOnlyGraph(),
                List.of(byId(ReviewFixtures.SUBJECT)), ReviewControls.defaults());
        assertThat(packet.deterministic().targets().get(0).neighborhood().callees().neighbors())
                .extracting(Neighbor::artifactId).containsExactly(ReviewFixtures.CALLEE_EXACT);
    }

    @Test
    void advisoryModeKeepsTheBoundsStampAndBuildsTheBody() {
        ReviewExecution advisory = new ReviewExecution(ReviewExecution.MODE_ADVISORY, "local", List.of());
        ReviewPacket packet = service().assembleFromSnapshot(ReviewFixtures.codeReviewerGraph(),
                "code-reviewer", List.of(byId(ReviewFixtures.SUBJECT)), List.of(),
                ReviewControls.defaults(), advisory, null);
        // Degraded but still a real packet: the byte stamp is consistent with the measured wire size.
        assertThat(packet.meta().bounds().serializedByteSize())
                .isEqualTo(ReviewPacketWire.serializedWireSize(packet)).isPositive();
        assertThat(packet.deterministic().targets()).hasSize(1);
    }

    @Test
    void notIndexedEnvelopeStillAppliesTheMaxResponseSizeFloorInBounds() {
        // Even the NOT_INDEXED envelope clamps a below-floor maxResponseSize up to the 1024 soft floor.
        ReviewControls tiny = new ReviewControls(List.of(), 1, Confidence.INFERRED, 50, 16, 25);
        ReviewPacket packet = run(ReviewFixtures.builder().empty(),
                List.of(byId(ReviewFixtures.SUBJECT)), tiny);
        assertThat(packet.meta().freshness())
                .isEqualTo(io.effective.retrieval.core.api.model.GenerationFreshnessState.NOT_INDEXED);
        assertThat(packet.meta().bounds().maxResponseSize()).isEqualTo(1024);
    }

    @Test
    void singleAmbiguousOnlyTargetYieldsInferredRollupAndNoBody() {
        // One ambiguous name → zero resolved → INFERRED rollup, empty body, the candidate list on the verdict.
        ReviewTargetSearchStub stub = new ReviewTargetSearchStub()
                .onName("dup",
                        ReviewTargetSearchStub.candidate("java.method:a", "java.method", "com.x.a", "A.java", 1),
                        ReviewTargetSearchStub.candidate("java.method:b", "java.method", "com.x.b", "B.java", 2));
        ReviewContextAssembler assembler = new ReviewContextAssembler(
                new ArtifactStructureService(new StructureProviderRegistry(List.of())),
                new TestCoverageReadModel(), new GraphTraversalService());
        AssembleReviewContextService svc =
                new AssembleReviewContextService(new TargetResolver(stub), assembler);
        ReviewPacket packet = svc.assembleFromSnapshot(ReviewFixtures.codeReviewerGraph(), "code-reviewer",
                List.of(new ReviewTarget("dup", TargetKind.NAME)), List.of(), ReviewControls.defaults(),
                ReviewExecution.defaults(), null);
        assertThat(packet.meta().resolvedTargets()).isEmpty();
        assertThat(packet.meta().responseConfidence()).isEqualTo(Confidence.INFERRED);
        assertThat(packet.deterministic().targets()).isEmpty();
        assertThat(packet.meta().unresolvedTargets().get(0).candidatesTotal()).isEqualTo(2);
    }
}
