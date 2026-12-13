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
import org.junit.jupiter.api.Test;

/**
 * Feature 212 (RC1a, T018): the deterministic zone of a {@code code-reviewer} packet is byte-identical across
 * repeated calls AND across an adversarial (reversed) insertion-order graph for a fixed generation — proving
 * the assembler's SORTING (not insertion order or HashMap iteration) drives the wire bytes.
 */
class ReviewContextDeterminismTest {

    private final ObjectMapper json = new ObjectMapper();

    private AssembleReviewContextService service() {
        ReviewTargetSearchStub search = new ReviewTargetSearchStub();
        TargetResolver resolver = new TargetResolver(search);
        ReviewContextAssembler assembler = new ReviewContextAssembler(
                new ArtifactStructureService(new StructureProviderRegistry(List.of())),
                new TestCoverageReadModel(),
                new GraphTraversalService());
        return new AssembleReviewContextService(resolver, assembler);
    }

    private byte[] deterministicBytes(GraphSnapshot snapshot) throws Exception {
        ReviewPacket packet = service().assembleFromSnapshot(snapshot, "code-reviewer",
                List.of(new ReviewTarget(ReviewFixtures.SUBJECT, TargetKind.ARTIFACT_ID)),
                List.of(), ReviewControls.defaults(), ReviewExecution.defaults(), null);
        Object wire = ResponseJson.compact(ReviewPacketWire.toWire(packet).get("deterministic"));
        return json.writeValueAsBytes(wire);
    }

    @Test
    void deterministicZoneIsByteIdenticalAcrossRepeatedCalls() throws Exception {
        GraphSnapshot snapshot = ReviewFixtures.codeReviewerGraph();
        assertThat(deterministicBytes(snapshot)).isEqualTo(deterministicBytes(snapshot));
    }

    @Test
    void deterministicZoneIsByteIdenticalAcrossAdversarialInsertionOrder() throws Exception {
        byte[] canonical = deterministicBytes(ReviewFixtures.codeReviewerGraph());
        byte[] adversarial = deterministicBytes(ReviewFixtures.adversarial());
        assertThat(adversarial).isEqualTo(canonical);
    }

    @Test
    void serializedByteSizeEqualsMeasuredWireBytes() {
        ReviewPacket packet = service().assembleFromSnapshot(ReviewFixtures.codeReviewerGraph(),
                "code-reviewer", List.of(new ReviewTarget(ReviewFixtures.SUBJECT, TargetKind.ARTIFACT_ID)),
                List.of(), ReviewControls.defaults(), ReviewExecution.defaults(), null);
        int stamped = packet.meta().bounds().serializedByteSize();
        int measured = ReviewPacketWire.serializedWireSize(packet);
        assertThat(stamped).isEqualTo(measured).isPositive();
    }
}
