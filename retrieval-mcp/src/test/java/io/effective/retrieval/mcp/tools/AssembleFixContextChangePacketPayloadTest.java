package io.effective.retrieval.mcp.tools;

import io.effective.retrieval.core.runtime.fixcontext.ChangePacketTestView;
import io.effective.retrieval.core.runtime.fixcontext.FixContextPacket;
import io.effective.retrieval.core.runtime.fixcontext.FixContextPacket.FileList;
import io.effective.retrieval.core.runtime.fixcontext.FixContextPacket.NeighborList;
import io.effective.retrieval.core.runtime.fixcontext.FixContextPacket.Subject;
import io.effective.retrieval.core.runtime.fixcontext.FixContextPacket.Uncertainty;
import io.effective.retrieval.core.runtime.fixcontext.NextStep;
import io.effective.retrieval.core.runtime.fixcontext.OmittedSection;
import io.effective.retrieval.core.runtime.recommendtests.RecommendTestsResult;
import io.effective.retrieval.core.runtime.recommendtests.RecommendedTest;
import io.effective.retrieval.core.runtime.recommendtests.Tier;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 168 — the SERVED MCP payload mapping for the full ChangePacket superset: every new field is mapped
 * with the exact key + value, and the legacy coverage/coverageGap are NOT present.
 */
class AssembleFixContextChangePacketPayloadTest {

    @Test
    @SuppressWarnings("unchecked")
    void everyChangePacketFieldIsMappedWithExactKeysAndValues() {
        Subject subject = new Subject("java.method:a.S#m()", "m", "a.S#m()", "java.method", "java.class:a.S",
                "a/S.java", 1, 2, "EXACT");
        RecommendedTest test = new RecommendedTest("test.junit.method:a.STest#m", "a.STest", "m", "STest#m",
                Tier.CALL_EVIDENCE, "EXACT", List.of(), "t/STest.java", null, null, null);
        ChangePacketTestView view = new ChangePacketTestView(List.of(test), List.of(), List.of(), false,
                RecommendTestsResult.CAVEAT, Map.of("call-evidence", 1), Map.of(), "gen-a", "gen-g", "ok");
        OmittedSection omitted = new OmittedSection("callees", 3, "assemble_fix_context",
                Map.of("artifactId", "java.method:a.S#m()"));
        NextStep step = new NextStep("impact", Map.of("artifactId", "java.method:a.S#m()"), "high blastRadius");

        FixContextPacket packet = new FixContextPacket(FixContextPacket.STATUS_OK, subject,
                new NeighborList(List.of(), false, 0, null), new NeighborList(List.of(), false, 0, null),
                null, false, new FileList(List.of(), false, 0, null), new FileList(List.of(), false, 0, null),
                new Uncertainty(0, 0, 0, 0), null, null, FixContextPacket.CrossModule.EMPTY, null, null, null,
                view, List.of(omitted), List.of(step), List.of("subject", "callers"), false, 6000, 4242);

        Map<String, Object> payload = AssembleFixContextTool.toPayload(packet);

        assertThat(payload).doesNotContainKeys("coverage", "coverageGap");

        Map<String, Object> tv = (Map<String, Object>) payload.get("testView");
        assertThat(tv.get("coverageGap")).isEqualTo(false);
        assertThat(tv.get("caveat")).isEqualTo(RecommendTestsResult.CAVEAT);
        assertThat(tv.get("countsByTier")).isEqualTo(Map.of("call-evidence", 1));
        // Feature 172 (FR-003): the embedded entry is leaned to the 4-key identity set (testClass/method/
        // sourcePath/... dropped). This single below-K entry triggers NO embeddedOmittedByTier/embeddedFollowup.
        Map<String, Object> tvEntry = ((List<Map<String, Object>>) tv.get("directEvidenceTests")).get(0);
        assertThat(tvEntry).containsOnlyKeys("testId", "selector", "tier", "confidence");
        assertThat(tv).doesNotContainKeys("embeddedOmittedByTier", "embeddedFollowup");
        // The hand-passed serializedByteSize (4242) is ECHOED by toPayload (not re-stamped on this path), so it
        // is unaffected by the field-drop (documented in the plan's pinned-byte inventory).

        List<Map<String, Object>> om = (List<Map<String, Object>>) payload.get("omitted");
        assertThat(om).hasSize(1);
        assertThat(om.get(0).get("section")).isEqualTo("callees");
        assertThat(om.get(0).get("omittedCount")).isEqualTo(3);
        assertThat(om.get(0).get("followupTool")).isEqualTo("assemble_fix_context");
        assertThat(om.get(0).get("followupArgs")).isEqualTo(Map.of("artifactId", "java.method:a.S#m()"));
        assertThat(om.get(0).get("underlyingStatus")).isNull();

        List<Map<String, Object>> ns = (List<Map<String, Object>>) payload.get("nextSteps");
        assertThat(ns).hasSize(1);
        assertThat(ns.get(0).get("tool")).isEqualTo("impact");
        assertThat(ns.get(0).get("args")).isEqualTo(Map.of("artifactId", "java.method:a.S#m()"));
        assertThat(ns.get(0).get("reason")).isEqualTo("high blastRadius");

        assertThat(payload.get("tierMembership")).isEqualTo(List.of("subject", "callers"));
        assertThat(payload.get("budgetExceededByMandatory")).isEqualTo(false);
        assertThat(payload.get("effectiveTokenBudget")).isEqualTo(6000);
        assertThat(payload.get("serializedByteSize")).isEqualTo(4242);
    }

    @Test
    void absentTestViewOmitsTheKeyButStillEmitsTheListAndScalarFields() {
        Subject subject = new Subject("java.method:a.S#m()", "m", "a.S#m()", "java.method", null,
                "a/S.java", 1, 2, "EXACT");
        // Legacy ctor → testView null, budget scalars absent/false.
        FixContextPacket packet = new FixContextPacket(FixContextPacket.STATUS_OK, subject,
                new NeighborList(List.of(), false, 0, null), new NeighborList(List.of(), false, 0, null),
                null, false, new FileList(List.of(), false, 0, null), new FileList(List.of(), false, 0, null),
                new Uncertainty(0, 0, 0, 0), null, null, FixContextPacket.CrossModule.EMPTY, null, null);

        Map<String, Object> payload = AssembleFixContextTool.toPayload(packet);

        assertThat(payload).doesNotContainKey("testView");
        assertThat(payload.get("omitted")).isEqualTo(List.of());
        assertThat(payload.get("nextSteps")).isEqualTo(List.of());
        assertThat(payload.get("tierMembership")).isEqualTo(List.of());
        assertThat(payload.get("budgetExceededByMandatory")).isEqualTo(false);
        assertThat(payload.get("effectiveTokenBudget")).isNull();
        assertThat(payload.get("serializedByteSize")).isNull();
    }
}
