package io.effective.retrieval.tests.negative;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.core.runtime.fixcontext.FixContextPacket;
import io.effective.retrieval.core.runtime.negative.NegativeConstraintsBlock;
import io.effective.retrieval.core.runtime.negative.NegativeConstraintsReadModel;
import io.effective.retrieval.mcp.tools.AssembleFixContextTool;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 166 (T036, I1/R6/SC-006) — the FixContext-side 256 KiB byte-ceiling. An OVER-CAP block embedded in
 * the {@code assemble_fix_context} payload stays under 262144 bytes and is truncation-marked. DISTINCT from
 * the 64 KiB describe ceiling (T034).
 */
class FixContextByteCeilingTest {

    static final int FIXCONTEXT_CEILING = 262144;

    @Test
    void overCapBlockSerializedInFixContextEnvelopeStaysUnder256KiBAndIsTruncated() throws Exception {
        NegativeConstraintsBlock block = DescribeByteCeilingTest.overCapBlock();
        assertThat(block.constraints().size())
                .isLessThanOrEqualTo(NegativeConstraintsReadModel.MAX_CONSTRAINTS);
        assertThat(block.truncated()).isTrue();

        FixContextPacket packet = new FixContextPacket(
                FixContextPacket.STATUS_OK, null,
                new FixContextPacket.NeighborList(List.of(), false, 0, null),
                new FixContextPacket.NeighborList(List.of(), false, 0, null),
                null, false,
                new FixContextPacket.FileList(List.of(), false, 0, null),
                new FixContextPacket.FileList(List.of(), false, 0, null),
                new FixContextPacket.Uncertainty(0, 0, 0, 0), null, null,
                FixContextPacket.CrossModule.EMPTY, null, block);

        Map<String, Object> payload = AssembleFixContextTool.toPayload(packet);
        byte[] bytes = new ObjectMapper().writeValueAsBytes(payload);
        assertThat(bytes.length).isLessThan(FIXCONTEXT_CEILING);

        @SuppressWarnings("unchecked")
        Map<String, Object> negative = (Map<String, Object>) payload.get("negativeConstraints");
        assertThat(negative).isNotNull();
        assertThat(negative.get("truncated")).isEqualTo(true);
    }
}
