package io.effective.retrieval.mcp;

import io.effective.retrieval.core.api.contract.GenerationInfo;
import io.effective.retrieval.core.api.contract.RetrievalEnvelope;
import io.effective.retrieval.core.api.contract.TruncationInfo;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.cluster.ClusterPacket;
import io.effective.retrieval.core.api.model.structure.StructureFollowup;
import io.effective.retrieval.core.api.model.structure.StructureTruncation;
import io.effective.retrieval.core.api.output.DiagnosticCompactor;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import io.effective.retrieval.mcp.render.ClusterPacketRenderer;
import io.effective.retrieval.mcp.tools.GetArtifactTool;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 188 T006 — the four EMPIRICALLY OBSERVED drift-residue sites (ANALYSIS.md Phase 0:
 * ops 031/037/069/073 of the 181↔186↔187 drift diffs), exercised through their REAL producing
 * code (the 149 lesson: never gate a serving fix on in-memory stand-ins). Each record's
 * {@code Map.copyOf} destroys caller order per-JVM; pass 0 must emit canonical sorted order and
 * byte-identical JSON regardless of how the source map was built.
 */
class MapOrderResidueSitesTest {

    private static Map<String, Object> reversed(Map<String, Object> source) {
        List<Map.Entry<String, Object>> entries = List.copyOf(source.entrySet());
        Map<String, Object> out = new LinkedHashMap<>();
        for (int i = entries.size() - 1; i >= 0; i--) {
            out.put(entries.get(i).getKey(), entries.get(i).getValue());
        }
        return out;
    }

    // ---- residue site: diagnostics[].details (op 069) ----

    @Test
    void diagnosticDetailsEmitSortedThroughDiagnosticCompactor() {
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("nextOffset", 20);
        details.put("acceptedCount", 10);
        Diagnostic forward = new Diagnostic("flow.truncated", DiagnosticSeverity.INFO, "more steps",
                List.of(), null, List.of(), null, "g1", "flow", details);
        Diagnostic backward = new Diagnostic("flow.truncated", DiagnosticSeverity.INFO, "more steps",
                List.of(), null, List.of(), null, "g1", "flow", reversed(details));

        String a = ResponseJson.toJson(DiagnosticCompactor.toMap(forward));
        String b = ResponseJson.toJson(DiagnosticCompactor.toMap(backward));

        assertThat(a).contains("\"details\":{\"acceptedCount\":10,\"nextOffset\":20}");
        assertThat(b).isEqualTo(a);
    }

    // ---- residue site: get_artifact result.fields (op 037, db.table artifact) ----

    @Test
    void artifactFieldsEmitSortedThroughGetArtifactPayload() {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("tableQuoted", false);
        fields.put("legacyId", "db.table:person");
        fields.put("catalogMissing", true);
        fields.put("architecturalRole", "persistence");

        String a = ResponseJson.toJson(GetArtifactTool.toPayload(envelopeFor(fields)));
        String b = ResponseJson.toJson(GetArtifactTool.toPayload(envelopeFor(reversed(fields))));

        // tableQuoted=false survives Rule 1 (booleans preserved) — it sorts last.
        assertThat(a).contains("\"fields\":{\"architecturalRole\":\"persistence\","
                + "\"catalogMissing\":true,\"legacyId\":\"db.table:person\",\"tableQuoted\":false}");
        assertThat(b).isEqualTo(a);
    }

    private static RetrievalEnvelope<Artifact> envelopeFor(Map<String, Object> fields) {
        Evidence ev = new Evidence("sql-schema", "schema/person.sql", 1, 5, "CREATE TABLE person",
                "fixture", Confidence.EXACT);
        Artifact artifact = new Artifact("db.table:person", "db.table", "root", "person", "person",
                "table person", "person table", "schema/person.sql:L1-L5", fields,
                "sql-schema", "g1", List.of(ev));
        return new RetrievalEnvelope<>(new GenerationInfo("g1", "graph-1", "CURRENT", "ph", "psh"),
                List.of(), false, TruncationInfo.none(), artifact, null);
    }

    // ---- residue sites: followupHandles[].params + truncation[].followupHandle.params (ops 031/073) ----

    @Test
    void followupParamsEmitSortedThroughClusterPacketRenderer() {
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("maxMembers", 25);
        params.put("offset", 25);
        params.put("clusterId", "cluster:abc");
        ClusterPacket forward = packetWith(params);
        ClusterPacket backward = packetWith(reversed(params));

        String a = ResponseJson.toJson(ClusterPacketRenderer.toPayload(forward));
        String b = ResponseJson.toJson(ClusterPacketRenderer.toPayload(backward));

        String canonicalParams = "\"params\":{\"clusterId\":\"cluster:abc\",\"maxMembers\":25,\"offset\":25}";
        // Both the truncation[].followupHandle.params and followupHandles[].params copies are sorted.
        assertThat(a).containsOnlyOnce("\"truncation\":[{\"scope\":\"members\",\"limit\":25,"
                + "\"returned\":25,\"omitted\":75,\"followupHandle\":{\"kind\":\"CONTINUE_SECTION\","
                + canonicalParams + "}}]");
        assertThat(a).containsOnlyOnce("\"followupHandles\":[{\"kind\":\"CONTINUE_SECTION\"," + canonicalParams + "}]");
        assertThat(b).isEqualTo(a);
    }

    private static ClusterPacket packetWith(Map<String, Object> params) {
        StructureFollowup followup = new StructureFollowup("CONTINUE_SECTION", params);
        return new ClusterPacket("g1", null, null, List.of(), List.of(), List.of(), null, null,
                List.of(), List.of(),
                List.of(new StructureTruncation("members", 25, 25, 75, followup)),
                List.of(followup), null);
    }
}
