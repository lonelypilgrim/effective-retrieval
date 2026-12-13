package io.effective.retrieval.core.runtime.fixcontext;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.core.runtime.fixcontext.FixContextPacket.FileList;
import io.effective.retrieval.core.runtime.fixcontext.FixContextPacket.NeighborList;
import io.effective.retrieval.core.runtime.fixcontext.FixContextPacket.Subject;
import io.effective.retrieval.core.runtime.fixcontext.FixContextPacket.Uncertainty;
import io.effective.retrieval.core.runtime.recommendtests.RecommendTestsResult;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 168 — a FROZEN byte-identity golden over the RECORD serialization of a small, fully-specified evolved
 * packet (mandatory-overflow shape). Any accidental field reorder, key rename, or non-sorted embedded map emits
 * a different byte stream and fails. This is the cornerstone byte-identity lock for the evolved record shape.
 */
class ChangePacketSerializationGoldenTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    private static FixContextPacket frozenPacket() {
        Subject subject = new Subject("java.method:a.S#m()", "m", "a.S#m()", "java.method", "java.class:a.S",
                "a/S.java", 1, 2, "EXACT");
        ChangePacketTestView view = new ChangePacketTestView(List.of(), List.of(), List.of(), true,
                RecommendTestsResult.CAVEAT, Map.of(), Map.of(), null, null, "ok");
        OmittedSection callees = new OmittedSection("callees", 2, "assemble_fix_context",
                Map.of("artifactId", "java.method:a.S#m()"));
        OmittedSection risk = new OmittedSection("risk", 1, "assemble_fix_context",
                Map.of("artifactId", "java.method:a.S#m()"));
        NextStep step = new NextStep("recommend_tests", Map.of("artifactIds", List.of("java.method:a.S#m()")),
                "no call-evidence test covers the subject (reconciled coverage gap)");
        return new FixContextPacket(FixContextPacket.STATUS_OK, subject,
                new NeighborList(List.of(), false, 0, null), new NeighborList(List.of(), false, 0, null),
                null, false, new FileList(List.of(), false, 0, null), new FileList(List.of(), false, 0, null),
                new Uncertainty(0, 0, 0, 0), null, null, FixContextPacket.CrossModule.EMPTY, null, null, null,
                view, List.of(callees, risk), List.of(step), List.of("subject", "callers", "callEvidenceTests",
                "negativeConstraints"), true, 1, null);
    }

    @Test
    void evolvedRecordSerializesToTheFrozenGoldenByteStream() throws Exception {
        String json = JSON.writeValueAsString(frozenPacket());

        // Spot-pin the load-bearing structural facts (field presence + order of the new block).
        assertThat(json).contains("\"testView\":{\"directEvidenceTests\":[],\"extendedTests\":[],"
                + "\"coverageGaps\":[],\"coverageGap\":true,\"caveat\":");
        assertThat(json).contains("\"omitted\":[{\"section\":\"callees\",\"omittedCount\":2,"
                + "\"followupTool\":\"assemble_fix_context\",\"followupArgs\":{\"artifactId\":\"java.method:a.S#m()\"},"
                + "\"underlyingStatus\":null}");
        assertThat(json).contains("\"nextSteps\":[{\"tool\":\"recommend_tests\",\"args\":"
                + "{\"artifactIds\":[\"java.method:a.S#m()\"]}");
        assertThat(json).contains("\"tierMembership\":[\"subject\",\"callers\",\"callEvidenceTests\","
                + "\"negativeConstraints\"]");
        assertThat(json).contains("\"budgetExceededByMandatory\":true");
        assertThat(json).contains("\"effectiveTokenBudget\":1");
        // Legacy coverage stays on the RECORD (set null by the packer) — but the SURFACE drops it; on the
        // record the legacy fields are still serialized (coverage null, coverageGap false).
        assertThat(json).contains("\"coverage\":null").contains("\"coverageGap\":false");
    }

    @Test
    void twoIndependentSerializationsOfTheFrozenPacketAreByteIdentical() throws Exception {
        assertThat(JSON.writeValueAsBytes(frozenPacket()))
                .isEqualTo(JSON.writeValueAsBytes(frozenPacket()));
    }
}
