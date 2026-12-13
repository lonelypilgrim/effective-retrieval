package io.effective.retrieval.core.runtime.review;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.review.ReviewControls;
import io.effective.retrieval.core.api.model.review.ReviewExecution;
import io.effective.retrieval.core.api.model.review.ReviewPacket;
import io.effective.retrieval.core.api.model.review.ReviewTarget;
import io.effective.retrieval.core.api.model.review.TargetKind;
import io.effective.retrieval.core.runtime.coverage.TestCoverageReadModel;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import io.effective.retrieval.core.runtime.structure.ArtifactStructureService;
import io.effective.retrieval.core.runtime.structure.StructureProviderRegistry;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 212 (RC1a) coverage uplift: DISTINCT byte/serialization tests for {@link ReviewPacketWire} driven
 * through REAL service packets (not hand-built maps). Asserts: NO {@code advisory} key at the JSON STRING level
 * for every role/mode; the {@code serializedByteSize} fixed-point converges to the measured compact bytes for a
 * fully-populated multi-section packet; absent optional sections are OMITTED (no null keys); the deterministic
 * zone is byte-identical across adversarial orderings with ALL sections populated; meta required fields are
 * present even on the NOT_INDEXED envelope.
 */
class ReviewPacketWireSerializationTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    private AssembleReviewContextService service() {
        ReviewContextAssembler assembler = new ReviewContextAssembler(
                new ArtifactStructureService(new StructureProviderRegistry(List.of())),
                new TestCoverageReadModel(),
                new GraphTraversalService());
        return new AssembleReviewContextService(new TargetResolver(new ReviewTargetSearchStub()), assembler);
    }

    private ReviewPacket packet(GraphSnapshot snapshot, String role, ReviewExecution execution) {
        return service().assembleFromSnapshot(snapshot, role,
                List.of(new ReviewTarget(ReviewFixtures.SUBJECT, TargetKind.ARTIFACT_ID)),
                List.of(), ReviewControls.defaults(), execution, null);
    }

    private static String jsonOf(ReviewPacket packet) throws Exception {
        return JSON.writeValueAsString(ReviewPacketWire.toWire(packet));
    }

    // ===== no advisory key, every role/mode =====

    @Test
    void noAdvisoryKeyForCodeReviewerPacketOnly() throws Exception {
        assertThat(jsonOf(packet(ReviewFixtures.codeReviewerGraph(), "code-reviewer",
                ReviewExecution.defaults()))).doesNotContain("\"advisory\"");
    }

    @Test
    void noAdvisoryKeyForCodeReviewerAdvisoryMode() throws Exception {
        ReviewExecution advisory = new ReviewExecution(ReviewExecution.MODE_ADVISORY, "local", List.of());
        assertThat(jsonOf(packet(ReviewFixtures.codeReviewerGraph(), "code-reviewer", advisory)))
                .doesNotContain("\"advisory\"");
    }

    @Test
    void noAdvisoryKeyForUnsupportedTestReviewerRole() throws Exception {
        assertThat(jsonOf(packet(ReviewFixtures.codeReviewerGraph(), "test-reviewer",
                ReviewExecution.defaults()))).doesNotContain("\"advisory\"");
    }

    @Test
    void noAdvisoryKeyForArchitectureReviewerRole() throws Exception {
        assertThat(jsonOf(packet(ReviewFixtures.codeReviewerGraph(), "architecture-reviewer",
                ReviewExecution.defaults()))).doesNotContain("\"advisory\"");
    }

    @Test
    void noAdvisoryKeyOnNotIndexedEnvelope() throws Exception {
        assertThat(jsonOf(packet(ReviewFixtures.builder().empty(), "code-reviewer",
                ReviewExecution.defaults()))).doesNotContain("\"advisory\"");
    }

    // ===== byte-size fixed point =====

    @Test
    void serializedByteSizeEqualsCompactWireBytesForFullyPopulatedPacket() throws Exception {
        ReviewPacket packet = packet(ReviewFixtures.codeReviewerGraph(), "code-reviewer",
                ReviewExecution.defaults());
        int stamped = packet.meta().bounds().serializedByteSize();
        byte[] compact = JSON.writeValueAsBytes(ResponseJson.compact(ReviewPacketWire.toWire(packet)));
        assertThat(stamped).isEqualTo(compact.length).isPositive();
    }

    @Test
    void serializedByteSizeIsStampedEvenOnNotIndexedEnvelope() {
        ReviewPacket packet = packet(ReviewFixtures.builder().empty(), "code-reviewer",
                ReviewExecution.defaults());
        assertThat(packet.meta().bounds().serializedByteSize())
                .isEqualTo(ReviewPacketWire.serializedWireSize(packet)).isPositive();
    }

    // ===== null omission =====

    @Test
    void absentSectionsAreOmittedNotEmittedAsNullKeys() {
        // include only coverage → the target body must carry coverage but NOT structure/neighborhood/impact.
        ReviewPacket packet = service().assembleFromSnapshot(ReviewFixtures.codeReviewerGraph(),
                "code-reviewer", List.of(new ReviewTarget(ReviewFixtures.SUBJECT, TargetKind.ARTIFACT_ID)),
                List.of(), new ReviewControls(List.of("coverage"), 1,
                        io.effective.retrieval.core.api.model.Confidence.INFERRED, 50, 32768, 25),
                ReviewExecution.defaults(), null);
        @SuppressWarnings("unchecked")
        Map<String, Object> det =
                (Map<String, Object>) ReviewPacketWire.toWire(packet).get("deterministic");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> targets = (List<Map<String, Object>>) det.get("targets");
        Map<String, Object> body = targets.get(0);
        assertThat(body).containsKey("coverage");
        assertThat(body).doesNotContainKeys("structure", "neighborhood", "impact", "smells");
    }

    // ===== meta required fields always present =====

    @Test
    void metaRequiredFieldsPresentOnNotIndexedEnvelope() {
        ReviewPacket packet = packet(ReviewFixtures.builder().empty(), "code-reviewer",
                ReviewExecution.defaults());
        @SuppressWarnings("unchecked")
        Map<String, Object> meta = (Map<String, Object>) ReviewPacketWire.toWire(packet).get("meta");
        assertThat(meta).containsKeys("tool", "role", "generation", "freshness", "resolvedTargets",
                "unresolvedTargets", "bounds", "truncated", "cursor", "responseConfidence", "diagnostics");
        // generation is the null-generation shape (both ids null) on NOT_INDEXED.
        @SuppressWarnings("unchecked")
        Map<String, Object> generation = (Map<String, Object>) meta.get("generation");
        assertThat(generation.get("artifactGenerationId")).isNull();
        assertThat(generation.get("graphGenerationId")).isNull();
    }

    // ===== adversarial-order byte identity, all sections populated =====

    @Test
    void deterministicZoneByteIdenticalAcrossAdversarialOrderWithAllSections() throws Exception {
        byte[] canonical = detBytes(ReviewFixtures.codeReviewerGraph());
        byte[] adversarial = detBytes(ReviewFixtures.adversarial());
        assertThat(adversarial).isEqualTo(canonical);
    }

    private byte[] detBytes(GraphSnapshot snapshot) throws Exception {
        ReviewPacket packet = service().assembleFromSnapshot(snapshot, "code-reviewer",
                List.of(new ReviewTarget(ReviewFixtures.SUBJECT, TargetKind.ARTIFACT_ID)),
                List.of(), new ReviewControls(List.of(), 1,
                        io.effective.retrieval.core.api.model.Confidence.HEURISTIC, 50, 32768, 25),
                ReviewExecution.defaults(), null);
        Object wire = ResponseJson.compact(ReviewPacketWire.toWire(packet).get("deterministic"));
        return JSON.writeValueAsBytes(wire);
    }
}
