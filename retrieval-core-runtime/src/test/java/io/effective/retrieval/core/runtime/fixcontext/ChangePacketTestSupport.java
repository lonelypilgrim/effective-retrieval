package io.effective.retrieval.core.runtime.fixcontext;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.runtime.fixcontext.risk.ChangeRiskWeights;
import io.effective.retrieval.core.runtime.fixcontext.packing.PackingWeights;
import io.effective.retrieval.core.runtime.negative.NegativeConstraintsConfig;
import io.effective.retrieval.core.runtime.recommendtests.RecommendTestsReadModel;
import io.effective.retrieval.core.runtime.recommendtests.RecommendTestsResult;
import java.util.List;

/**
 * Feature 168 — shared test helpers for the {@code ChangePacketReadModel} suite: compose the base
 * {@link FixContextPacket} + the singleton {@link RecommendTestsResult} from a snapshot exactly as the evolved
 * {@code FixContextService} does, and expose the EXACT JSON byte sizer the budget guarantee is phrased on.
 */
final class ChangePacketTestSupport {

    static final ObjectMapper JSON = new ObjectMapper();

    private static final FixContextReadModel FIX = new FixContextReadModel();
    private static final RecommendTestsReadModel TESTS = new RecommendTestsReadModel();

    private ChangePacketTestSupport() {
    }

    /** The un-evolved base packet (legacy coverage/coverageGap present; ChangePacket fields absent). */
    static FixContextPacket basePacket(GraphSnapshot snapshot, String subjectId) {
        return FIX.assemble(snapshot, subjectId, ChangeRiskWeights.DEFAULT, PackingWeights.DEFAULT, List.of(),
                NegativeConstraintsConfig.DEFAULT, List.of());
    }

    /** The singleton recommend_tests result for the subject (the evolved test authority). */
    static RecommendTestsResult tests(GraphSnapshot snapshot, String subjectId) {
        return TESTS.recommend(snapshot, List.of(subjectId), true, 50);
    }

    /**
     * The EXACT serialized byte length of the EMITTED (canonical agent-facing WIRE) packet — the budget
     * guarantee unit (bytes, not tokens). C1: this is the SAME projection {@link ChangePacketWire} the MCP tool
     * emits AND the {@link ChangePacketReadModel} packer sizes against, so the budget tests assert
     * measured == emitted on the actual wire bytes (NOT the internal record serialization, which differs).
     */
    static int actualBytes(FixContextPacket packet) {
        return ChangePacketWire.serializedWireSize(packet);
    }

    /** The serialized wire bytes themselves (for byte-identity goldens / parity diffs). */
    static byte[] wireBytes(FixContextPacket packet) {
        try {
            return JSON.writeValueAsBytes(ChangePacketWire.toWire(packet));
        } catch (Exception ex) {
            throw new AssertionError("packet must serialize", ex);
        }
    }

    /** Assemble the evolved packet for a snapshot subject at the given budget/intent (the model under test). */
    static FixContextPacket assemble(GraphSnapshot snapshot, String subjectId, Integer tokenBudget, Intent intent) {
        return new ChangePacketReadModel().assemble(
                basePacket(snapshot, subjectId), tests(snapshot, subjectId), tokenBudget, intent);
    }
}
