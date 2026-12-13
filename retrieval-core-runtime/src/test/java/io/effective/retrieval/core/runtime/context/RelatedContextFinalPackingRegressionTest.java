package io.effective.retrieval.core.runtime.context;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.annotation.JsonValue;
import io.effective.retrieval.core.api.model.QueryBound;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class RelatedContextFinalPackingRegressionTest {
    /*
     * Feature 498 — the enumerated byte delta (FR-001–FR-003) these two scenarios' packets lost, so the pins
     * below are derived from the pre-498 sizes rather than re-blessed. Per resource: ,"role":null (12)
     * ,"rankEvidence":null (20) ,"evidenceRefs":[] (18) ,"followUpHandles":[] (21) ,"changeSurface":null
     * (21) = 92. Per packet: ,"relationshipPaths":[] (23) ,"evidencePacket":[] (20) ,"followUpHints":[]
     * (19) ,"llm":null (11) ,"llmDiagnostics":[] (20) ,"reason":null (14) ,"nextSteps":[] (15) = 122, plus
     * whichever of ,"rankedResources":[] (21) ,"uncertainty":[] (17) ,"diagnostics":[] (17)
     * ,"detail":null (14) the packet had.
     */
    private static final int PRE_498_AUDIT_FULL = 4668;
    private static final int AUDIT_FULL_498_DELTA = 3 * 92 + 122 + 17 + 17;
    private static final int PRE_498_EMPTY_FULL = 5014;
    private static final int EMPTY_FULL_498_DELTA = 122 + 21 + 14;
    @Test
    void auditNonFloorCandidateFitsAfterItsOmissionsAndSummary() {
        String topId = "a".repeat(850);
        var full = packet(List.of(resource(1, topId), resource(2, "b"), resource(3, "c")),
                List.of(), List.of());

        assertThat(bytes(full)).isEqualTo(PRE_498_AUDIT_FULL - AUDIT_FULL_498_DELTA);
        // The pre-498 cap (4396) moved by the delta of the packet it must admit: the top-only packed packet,
        // which lost one resource's 92 and the packet-level 122 + 17 + 17 minus the omitted.reason (14) and
        // omitted.nextSteps (15) it now carries — so the boundary sits exactly where it sat before.
        int cap = 4396 - (92 + 122 + 17 + 17 - 14 - 15);
        var result = new RelatedContextPacker().pack(full, cap);

        assertThat(bytes(result)).as("canonical packet including omission metadata").isLessThanOrEqualTo(cap);
        assertThat(ids(result)).containsExactly(topId);
        assertThat(result.omitted()).isEqualTo(new OmittedAccount(2, 0, 0, 0,
                "maxResponseSize", List.of("Raise maxResponseSize and rerun")));
        assertSummary(result, 1, 0, 0);
    }

    @Test
    void exactFitIsByteIdenticalAndOneByteLessUsesUtf8() {
        var full = packet(List.of(resource(1, "first"), resource(2, "é🚀".repeat(220))),
                List.of(), List.of());
        int size = bytes(full);
        assertThat(size).isGreaterThan(ResponseJson.toJson(full).length());
        var packer = new RelatedContextPacker();

        assertThat(packer.pack(full, size)).isSameAs(full);
        var shorter = packer.pack(full, size - 1);
        assertThat(bytes(shorter)).isLessThan(size);
        assertThat(ids(shorter)).containsExactly("first");
        assertThat(shorter.omitted().resources()).isEqualTo(1);
    }

    @Test
    void auditEmptyPacketFitsWithItsCompletenessAndLowSignalDiagnostic() {
        var assembler = emptyAssembler(List.of());
        var full = assembler.assemble(emptyRequest(32768));
        assertThat(bytes(full)).isEqualTo(PRE_498_EMPTY_FULL - EMPTY_FULL_498_DELTA);
        assertThat(full.completeness()).isEqualTo(Map.of("state", "empty"));

        // One byte under the full packet, as before 498 (5014 → 5013).
        int cap = bytes(full) - 1;
        var packed = assembler.assemble(emptyRequest(cap));

        assertThat(bytes(packed)).isLessThanOrEqualTo(cap);
        assertThat(packed.prompt()).isEqualTo(full.prompt());
        assertThat(packed.rankedResources()).isEmpty();
        assertThat(packed.uncertainty()).isEmpty();
        assertThat(packed.diagnostics()).isEqualTo(full.diagnostics());
        assertThat(packed.completeness()).containsEntry("state", "budget-partial");
        assertBound(packed, "maxResponseSize");
        assertSummary(packed, 0, 0, 0);
    }

    @Test
    void queryBoundMetadataSurvivesBothExactFitAndEmptyTrimming() {
        QueryBound queryBound = QueryBound.containsTierSkipped(315);
        var assembler = emptyAssembler(List.of(queryBound));
        var full = assembler.assemble(emptyRequest(32768));
        int limit = bytes(full);

        var exact = assembler.assemble(emptyRequest(limit));
        assertThat(ResponseJson.toJson(exact)).isEqualTo(ResponseJson.toJson(full));
        var packed = assembler.assemble(emptyRequest(limit - 1));

        assertThat(bytes(packed)).isLessThan(limit);
        assertThat(packed.diagnostics()).extracting(DiagnosticNote::code)
                .containsExactly("related.low_signal", queryBound.reason());
        assertBound(packed, queryBound.reason());
        assertBound(packed, "maxResponseSize");
        assertThat(packed.completeness()).containsEntry("state", "budget-partial");
    }

    @Test
    void primaryPathAndEndpointTakePriorityOverALargerHigherRankedRow() {
        var surface = new CountingSurface();
        var first = resource(1, "first", "ev-first", surface);
        var extra = resource(2, "wide".repeat(420), "ev-extra");
        var end = resource(3, "endpoint", "ev-end");
        var path = new RelationshipPath("first", "endpoint",
                List.of(new PathHop("first", "calls", "endpoint", "EXACT", List.of("ev-hop"))),
                "call evidence", 1, Map.of("EXACT", 1));
        var full = packet(List.of(first, extra, end), List.of(path),
                List.of(evidence("ev-first", first), evidence("ev-extra", extra),
                        evidence("ev-end", end), evidence("ev-hop", first)));

        var result = new RelatedContextPacker().pack(full, 4096);

        assertThat(surface.serializations).isEqualTo(3);
        assertThat(bytes(result)).isLessThanOrEqualTo(4096);
        assertThat(ids(result)).containsExactly("first", "endpoint");
        assertThat(result.rankedResources()).extracting(RankedResource::rank).containsExactly(1, 2);
        assertThat(result.relationshipPaths()).containsExactly(path);
        assertThat(result.omitted()).isEqualTo(new OmittedAccount(1, 0, 1, 0,
                "maxResponseSize", List.of("Raise maxResponseSize and rerun")));
        var refs = new LinkedHashSet<String>();
        result.rankedResources().forEach(r -> refs.addAll(r.evidenceRefs()));
        result.relationshipPaths().forEach(p -> p.path().forEach(hop -> refs.addAll(hop.evidenceRefs())));
        assertThat(refs).containsExactly("ev-first", "ev-end", "ev-hop");
        assertThat(result.evidencePacket()).extracting(EvidenceRecord::id).containsExactlyElementsOf(refs);
        assertSummary(result, 2, 1, 3);
    }

    @Test
    void irreducibleEmptyEnvelopePreservesPromptAndDisclosesTheOverflow() {
        var floor = emptyAssembler(List.of()).assemble(emptyRequest(4096));

        assertThat(bytes(floor)).isGreaterThan(4096);
        assertThat(floor.prompt()).isEqualTo("x".repeat(4200));
        assertThat(floor.rankedResources()).isEmpty();
        assertThat(floor.followUpHints()).isEmpty();
        assertThat(floor.uncertainty()).isEmpty();
        assertThat(floor.diagnostics()).extracting(DiagnosticNote::code).containsExactly("related.low_signal");
        assertThat(floor.completeness()).containsEntry("state", "budget-partial");
        assertBound(floor, "maxResponseSize");
        assertSummary(floor, 0, 0, 0);
    }

    @Test
    void irreducibleRankOneAndItsEvidenceRemainIntact() {
        var top = resource(1, "seed", "ev-top", Map.of("blob", "é".repeat(2400)));
        var lower = resource(2, "lower", "ev-lower");
        var full = packet(List.of(top, lower), List.of(),
                List.of(evidence("ev-top", top), evidence("ev-lower", lower)));

        var result = new RelatedContextPacker().pack(full, 4096);

        assertThat(bytes(result)).isGreaterThan(4096);
        assertThat(result.rankedResources()).containsExactly(top);
        assertThat(result.evidencePacket()).containsExactly(evidence("ev-top", top));
        assertThat(result.omitted().reason()).isEqualTo("maxResponseSize");
        assertThat(result.omitted().resources()).isEqualTo(1);
        assertThat(result.omitted().evidence()).isEqualTo(1);
        assertSummary(result, 1, 0, 1);
    }

    @Test
    void exactPackedBoundaryFavorsAnotherResourceOverASecondaryPath() {
        var top = resource(1, "top", "ev-top");
        var end = resource(2, "end", "ev-end");
        var extra = resource(3, "extra", "ev-extra");
        var rows = List.of(top, end, extra);
        var primary = new RelationshipPath("top", "end",
                List.of(new PathHop("top", "calls", "end", "EXACT", List.of("ev-primary"))),
                "primary edge", 1, Map.of("EXACT", 1));
        var secondary = new RelationshipPath("end", "extra",
                List.of(new PathHop("end", "calls", "middle", "EXACT", List.of("ev-hop-one")),
                        new PathHop("middle", "calls", "extra", "EXACT", List.of("ev-hop-two"))),
                "wide".repeat(400), 2, Map.of("EXACT", 2));
        var visibleEvidence = List.of(evidence("ev-top", top), evidence("ev-end", end),
                evidence("ev-extra", extra), evidence("ev-primary", top));
        var fullEvidence = new java.util.ArrayList<>(visibleEvidence);
        fullEvidence.add(evidence("ev-hop-one", end));
        fullEvidence.add(evidence("ev-hop-two", extra));
        var full = packet(rows, List.of(primary, secondary), fullEvidence);
        var expected = new RelatedContextResponse("p", "understand", "low", List.of("default:understand"),
                "g", "index:g:g", "FRESH",
                Summary.ofDeterministic("Intent understand: 3 related resources, 1 relationship path, 4 evidence records."),
                rows, List.of(primary), visibleEvidence, List.of(), List.of(),
                new OmittedAccount(0, 2, 2, 1, "maxResponseSize", List.of("Raise maxResponseSize and rerun")),
                List.of());
        int limit = bytes(expected);
        assertThat(bytes(full)).isGreaterThan(limit);
        var packer = new RelatedContextPacker();

        var exact = packer.pack(full, limit);
        assertThat(ResponseJson.toJson(exact)).isEqualTo(ResponseJson.toJson(expected));
        var oneByteShort = packer.pack(full, limit - 1);

        assertThat(bytes(oneByteShort)).isLessThan(limit);
        assertThat(ids(oneByteShort)).containsExactly("top", "end");
        assertThat(oneByteShort.relationshipPaths()).containsExactly(primary);
        assertThat(oneByteShort.evidencePacket()).extracting(EvidenceRecord::id)
                .containsExactly("ev-top", "ev-end", "ev-primary");
        assertThat(oneByteShort.omitted()).isEqualTo(new OmittedAccount(1, 2, 3, 1,
                "maxResponseSize", List.of("Raise maxResponseSize and rerun")));
    }

    @Test
    void impossiblePrimaryEndpointIsDroppedWithItsPathAndEvidence() {
        String large = "endpoint".repeat(550);
        var surface = new CountingSurface();
        var top = resource(1, "top", "ev-top", surface);
        var end = resource(2, large, "ev-end");
        var lower = resource(3, "lower", "ev-lower");
        var path = new RelationshipPath("top", large,
                List.of(new PathHop("top", "calls", large, "EXACT", List.of("ev-hop"))),
                "primary edge", 1, Map.of("EXACT", 1));
        var full = packet(List.of(top, end, lower), List.of(path), List.of(evidence("ev-top", top),
                evidence("ev-end", end), evidence("ev-lower", lower), evidence("ev-hop", top)));

        var packed = new RelatedContextPacker().pack(full, 4096);

        assertThat(surface.serializations).as("do not remeasure the failed primary candidate").isEqualTo(6);
        assertThat(bytes(packed)).isLessThanOrEqualTo(4096);
        assertThat(packed.rankedResources()).containsExactly(top);
        assertThat(packed.relationshipPaths()).isEmpty();
        assertThat(packed.evidencePacket()).containsExactly(evidence("ev-top", top));
        assertThat(packed.omitted()).isEqualTo(new OmittedAccount(2, 1, 3, 1,
                "maxResponseSize", List.of("Raise maxResponseSize and rerun")));
        assertSummary(packed, 1, 0, 1);
    }

    static final class CountingSurface {
        private int serializations;

        @JsonValue
        public Map<String, Object> payload() {
            serializations++;
            return Map.of("fixture", "unchanged");
        }
    }

    private static RelatedContextAssembler emptyAssembler(List<QueryBound> bounds) {
        return new RelatedContextAssembler(
                (q, max, kinds) -> new RelatedContextAssembler.SeedSearchHits(List.of(), List.of(), 0, false, bounds),
                null, null, new RelatedExpansionPolicy(), null, "index:null:null", "NOT_INDEXED");
    }

    private static RelatedContextRequest emptyRequest(int bytes) {
        return RelatedContextRequest.builder("x".repeat(4200)).maxResponseSize(bytes).build();
    }

    private static void assertBound(RelatedContextResponse packet, String name) {
        assertThat(packet.completeness()).isNotNull();
        assertThat(ResponseJson.toJson(packet.completeness())).contains("\"name\":\"" + name + "\"");
    }

    private static void assertSummary(RelatedContextResponse r, int rows, int paths, int records) {
        assertThat(r.summary().deterministic()).isEqualTo("Intent understand: "
                + rows + " related resource" + (rows == 1 ? "" : "s") + ", "
                + paths + " relationship path" + (paths == 1 ? "" : "s") + ", "
                + records + " evidence record" + (records == 1 ? "" : "s") + ".");
    }

    private static int bytes(RelatedContextResponse r) {
        return ResponseJson.toJson(r).getBytes(StandardCharsets.UTF_8).length;
    }

    private static List<String> ids(RelatedContextResponse r) {
        return r.rankedResources().stream().map(RankedResource::artifactId).toList();
    }

    private static EvidenceRecord evidence(String id, RankedResource r) {
        return new EvidenceRecord(id, r.artifactId(), "src/" + r.rank() + ".java", 1, 1,
                "fixture", "EXACT", "java-source", null, null);
    }

    private static RankedResource resource(int rank, String id) {
        return resource(rank, id, null, null);
    }

    private static RankedResource resource(int rank, String id, String ref) {
        return resource(rank, id, ref, null);
    }

    private static RankedResource resource(int rank, String id, String ref, Object changeSurface) {
        return new RankedResource(rank, id, "java.method", id, id, "root", "java-source", 1000-rank,
                "secondary", null, List.of("why " + id), null, ref == null ? List.of() : List.of(ref),
                List.of(), changeSurface);
    }

    private static RelatedContextResponse packet(List<RankedResource> rows, List<RelationshipPath> paths,
            List<EvidenceRecord> evidence) {
        return new RelatedContextResponse("p", "understand", "low", List.of("default:understand"), "g",
                "index:g:g", "FRESH", Summary.ofDeterministic("s"), rows, paths, evidence, List.of(),
                List.of(), OmittedAccount.none(), List.of());
    }
}
