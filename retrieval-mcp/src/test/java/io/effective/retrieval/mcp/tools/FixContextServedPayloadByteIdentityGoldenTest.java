package io.effective.retrieval.mcp.tools;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.core.runtime.fixcontext.FixContextPacket;
import io.effective.retrieval.core.runtime.fixcontext.FixContextPacket.FileList;
import io.effective.retrieval.core.runtime.fixcontext.FixContextPacket.Neighbor;
import io.effective.retrieval.core.runtime.fixcontext.FixContextPacket.NeighborList;
import io.effective.retrieval.core.runtime.fixcontext.FixContextPacket.Subject;
import io.effective.retrieval.core.runtime.fixcontext.FixContextPacket.Uncertainty;
import io.effective.retrieval.core.runtime.fixcontext.packing.PackingEvidence;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 156 (Gate-3 remediation, FR-012/SC-002 byte-identity cornerstone) — a TRUE byte/string-equality
 * golden over the SERVED {@code assemble_fix_context} payload (the wire form an agent actually sees, produced
 * by {@link AssembleFixContextTool#toPayload}, NOT the internal record serialization). A non-truncating packet
 * is pinned byte-for-byte against a checked-in golden that was produced WITHOUT the new {@code packingEvidence}
 * key — so ANY byte the 156 code path would add to the served wire form of a non-truncating packet fails the
 * test. The companion {@link #servedTruncatingPacketGainsExactlyThePackingEvidenceKey()} proves the golden's
 * delta is EXACTLY the packingEvidence key (nothing else in the served payload moved).
 */
class FixContextServedPayloadByteIdentityGoldenTest {

    private static final String GOLDEN = "/fixcontext/served-fix-context-subcap-golden.json";
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static Subject subject() {
        return new Subject("java.method:com.example.Hub#busy()", "busy", "com.example.Hub#busy()",
                "java.method", "java.class:com.example.Hub", "a/Hub.java", 10, 20, "EXACT");
    }

    /** A SUB-CAP packet: 2 callers + 1 callee, NEITHER section truncated → no packingEvidence on the wire. */
    private static FixContextPacket subCapPacket(Map<String, PackingEvidence> evidence) {
        Neighbor c0 = new Neighbor("java.method:com.example.A#a()", "java.method", "a", "INFERRED",
                "exact-member", 1, false);
        Neighbor c1 = new Neighbor("java.method:com.example.B#b()", "java.method", "b", "INFERRED",
                "exact-member", 1, false);
        Neighbor d0 = new Neighbor("java.method:com.example.D#d()", "java.method", "d", "INFERRED",
                "exact-member", 1, false);
        NeighborList callers = new NeighborList(List.of(c0, c1), false, 0, null);
        NeighborList callees = new NeighborList(List.of(d0), false, 0, null);
        FileList likely = new FileList(List.of("a/Hub.java"), false, 0, null);
        FileList dnt = new FileList(List.of("a/Hub.java"), false, 0, null);
        Uncertainty uncertainty = new Uncertainty(3, 0, 0, 0);
        // Feature 167: a clean shared block (3 INFERRED-but-pinned callees → inferredLinkCount=3, clean:true)
        // backs the served `uncertainty` key.
        io.effective.retrieval.core.runtime.uncertainty.UncertaintyBlock block =
                new io.effective.retrieval.core.runtime.uncertainty.UncertaintyBlock(true, 0, 3,
                        List.of(), List.of(), 0, List.of(), false, 0, null, null, 0);
        return new FixContextPacket(FixContextPacket.STATUS_OK, subject(), callers, callees, null, false,
                likely, dnt, uncertainty, null, null, FixContextPacket.CrossModule.EMPTY, evidence, null, block);
    }

    @Test
    void servedSubCapPayloadIsByteIdenticalToTheCheckedInPre156Golden() throws Exception {
        // The non-truncating packet (packingEvidence == null) serialized via the SERVED toPayload path.
        Map<String, Object> payload = AssembleFixContextTool.toPayload(subCapPacket(null));
        assertThat(payload).doesNotContainKey("packingEvidence");
        String served = MAPPER.writeValueAsString(payload);
        assertThat(served).doesNotContain("packingEvidence");

        if (Boolean.getBoolean("er.regen.golden")) {
            System.out.println("REGEN GOLDEN >>>" + served + "<<<");
            return;
        }
        String golden = readGolden().strip();
        // TRUE byte/string equality of the whole served payload against the pre-156 golden.
        assertThat(served).isEqualTo(golden);
        assertThat(served.getBytes(StandardCharsets.UTF_8))
                .isEqualTo(golden.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void servedTruncatingPacketGainsExactlyThePackingEvidenceKey() throws Exception {
        // The SAME packet but with a truncating callers section + a packingEvidence block: the served payload
        // must be the golden PLUS exactly one new top-level key (packingEvidence); the byte-identity guarantee
        // is that the ADDITIVE block is the ONLY delta — every other key/value is unchanged.
        Map<String, Object> nonTrunc = AssembleFixContextTool.toPayload(subCapPacket(null));
        PackingEvidence ev = PackingEvidence.builder("multiplicity").truncated(true).kept(2).dropped(8)
                .byteTrimmed(0).addDropped("java.method:com.example.Z#z()", 6000).build();
        // Re-use the sub-cap packet but mark callers truncated so toPayload emits the block.
        FixContextPacket trunc = withTruncatingCallers(subCapPacket(Map.of("callers", ev)));
        Map<String, Object> truncPayload = AssembleFixContextTool.toPayload(trunc);
        assertThat(truncPayload).containsKey("packingEvidence");
        // Every NON-packingEvidence key/value is byte-identical to the non-truncating payload except the
        // callers block's truncation scalars (truncated/omittedCount/followupHandle) — pin the additive nature.
        truncPayload.keySet().forEach(k -> {
            if (!k.equals("packingEvidence") && !k.equals("callers")) {
                assertThat(truncPayload.get(k)).as("key %s unchanged by truncation", k)
                        .isEqualTo(nonTrunc.get(k));
            }
        });
    }

    // ===== Feature 168 (I3) — the EVOLVED served-payload golden (the C1 canonical-wire anchor) =====

    private static final String EVOLVED_GOLDEN = "/fixcontext/served-change-packet-evolved-golden.json";

    /** A fully-EVOLVED packet: real testView + nextSteps + omitted + tierMembership + budget scalars. */
    private static FixContextPacket evolvedPacket() {
        Neighbor c0 = new Neighbor("java.method:com.example.A#a()", "java.method", "a", "INFERRED",
                "exact-member", 1, false);
        NeighborList callers = new NeighborList(List.of(c0), false, 0, null);
        NeighborList callees = new NeighborList(List.of(), false, 0, null);
        FileList likely = new FileList(List.of("a/Hub.java"), false, 0, null);
        FileList dnt = new FileList(List.of("a/Hub.java"), false, 0, null);
        Uncertainty uncertainty = new Uncertainty(1, 0, 0, 0);
        io.effective.retrieval.core.runtime.uncertainty.UncertaintyBlock block =
                new io.effective.retrieval.core.runtime.uncertainty.UncertaintyBlock(true, 0, 1,
                        List.of(), List.of(), 0, List.of(), false, 0, null, null, 0);

        // A real reconciled testView: one call-evidence test → coverageGap false.
        io.effective.retrieval.core.runtime.recommendtests.RecommendedTest test =
                new io.effective.retrieval.core.runtime.recommendtests.RecommendedTest(
                        "test.junit.method:com.example.HubTest#busy", "com.example.HubTest", "busy",
                        "HubTest#busy", io.effective.retrieval.core.runtime.recommendtests.Tier.CALL_EVIDENCE,
                        "EXACT", List.of(), "t/HubTest.java", null, null, null);
        io.effective.retrieval.core.runtime.fixcontext.ChangePacketTestView view =
                new io.effective.retrieval.core.runtime.fixcontext.ChangePacketTestView(
                        List.of(test), List.of(), List.of(), false,
                        io.effective.retrieval.core.runtime.recommendtests.RecommendTestsResult.CAVEAT,
                        Map.of("call-evidence", 1), Map.of(), "gen-a", "gen-g", "ok");

        // A real omitted record (callees dropped to fit the budget) + a real nextStep.
        io.effective.retrieval.core.runtime.fixcontext.OmittedSection omitted =
                new io.effective.retrieval.core.runtime.fixcontext.OmittedSection("callees", 2,
                        "assemble_fix_context", Map.of("artifactId", "java.method:com.example.Hub#busy()"));
        io.effective.retrieval.core.runtime.fixcontext.NextStep step =
                new io.effective.retrieval.core.runtime.fixcontext.NextStep("validate_refactoring",
                        Map.of("artifactId", "java.method:com.example.Hub#busy()", "changeType", "rename"),
                        "the subject carries one or more negative constraints");

        FixContextPacket p = new FixContextPacket(FixContextPacket.STATUS_OK, subject(), callers, callees,
                /* coverage */ null, /* coverageGap */ false, likely, dnt, uncertainty, /* risk */ null,
                /* recoveryHint */ null, FixContextPacket.CrossModule.EMPTY, /* packingEvidence */ null,
                /* negativeConstraints */ null, block, view, List.of(omitted), List.of(step),
                List.of("subject", "callers", "callEvidenceTests"), false, 4000, null);
        return io.effective.retrieval.core.runtime.fixcontext.ChangePacketWire.withStampedByteSize(p);
    }

    @Test
    void servedEvolvedPayloadIsByteIdenticalToTheCheckedInEvolvedGolden() throws Exception {
        // The C1 anchor: the SAME canonical-wire projection the packer sizes against (measured) AND the MCP
        // tool emits (emitted). serializedByteSize stamped via the wire fixed point equals the ACTUAL served
        // wire byte length — so this golden pins measured == emitted for the evolved shape.
        FixContextPacket packet = evolvedPacket();
        Map<String, Object> payload = AssembleFixContextTool.toPayload(packet);
        // legacy keys gone; the evolved keys present (on the pre-compaction projection).
        assertThat(payload).doesNotContainKeys("coverage", "coverageGap");
        assertThat(payload).containsKeys("testView", "nextSteps", "tierMembership", "serializedByteSize");
        // The ACTUAL agent-facing wire is the 130-COMPACTED payload (ResponseJson.toJson — the SAME transport
        // the MCP server + CLI apply). serializedByteSize MUST equal THOSE bytes (measured == emitted on the
        // wire the agent really receives, NOT the pre-compaction projection).
        String served = io.effective.retrieval.core.runtime.output.ResponseJson.toJson(payload);
        assertThat(payload.get("serializedByteSize"))
                .isEqualTo(served.getBytes(StandardCharsets.UTF_8).length);

        if (Boolean.getBoolean("er.regen.golden")) {
            java.nio.file.Files.writeString(java.nio.file.Path.of(
                    "src/test/resources/fixcontext/served-change-packet-evolved-golden.json"), served);
            return;
        }
        String golden = readResource(EVOLVED_GOLDEN).strip();
        assertThat(served).isEqualTo(golden);
        assertThat(served.getBytes(StandardCharsets.UTF_8))
                .isEqualTo(golden.getBytes(StandardCharsets.UTF_8));
    }

    private String readResource(String path) throws Exception {
        try (InputStream in = getClass().getResourceAsStream(path)) {
            if (in == null) {
                throw new IllegalStateException("missing golden resource " + path);
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private static FixContextPacket withTruncatingCallers(FixContextPacket p) {
        NeighborList trunc = new NeighborList(p.callers().neighbors(), true, 8,
                "callers@after=java.method:com.example.B#b()");
        return new FixContextPacket(p.status(), p.subject(), trunc, p.callees(), p.coverage(), p.coverageGap(),
                p.likelyChangeFiles(), p.doNotTouchFiles(), p.uncertainty(), p.risk(), p.recoveryHint(),
                p.crossModule(), p.packingEvidence(), p.negativeConstraints());
    }

    private String readGolden() throws Exception {
        try (InputStream in = getClass().getResourceAsStream(GOLDEN)) {
            if (in == null) {
                throw new IllegalStateException("missing golden resource " + GOLDEN);
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
