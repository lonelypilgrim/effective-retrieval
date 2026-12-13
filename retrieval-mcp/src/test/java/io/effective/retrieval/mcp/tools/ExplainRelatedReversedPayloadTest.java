package io.effective.retrieval.mcp.tools;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.core.runtime.context.EvidenceRecord;
import io.effective.retrieval.core.runtime.explain.ProofHop;
import io.effective.retrieval.core.runtime.explain.ProofPath;
import io.effective.retrieval.core.runtime.explain.ProofTrace;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import io.effective.retrieval.mcp.render.ExplainRelatedRenderer;
import io.effective.retrieval.mcp.render.ResponseFormat;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 530 (FR-002, FR-007, FR-009, FR-011; US2): the served proof hop says {@code "reversed":true} right after
 * {@code targetId} only when its link was crossed backwards; summary style keeps the marker, band and facets and drops
 * only the evidence references; the text renderings flip the arrow on that hop alone; a forward proof serves exactly
 * the bytes it served before (literals pinned from base output).
 */
class ExplainRelatedReversedPayloadTest {

    private static final String CALLEE = "java.method:r.Callee#run()";
    private static final String CALLER = "java.method:r.Caller#call()";
    private static final String ENDPOINT = "java.method:r.Api#get()";
    private static final String CLIENT = "java.method:r.Client#get()";
    private static final String FEIGN = "acme.feign.invokes";

    private static final EvidenceRecord CALL = new EvidenceRecord("ev-1", CALLER, "src/Caller.java", 3, 3,
            "calls run", "EXACT", "java-source", null, null);
    private static final EvidenceRecord INVOKE = new EvidenceRecord("ev-2", CLIENT, "src/Client.java", 9, 9,
            "Feign request line", "INFERRED", "spring-beans", null, null);

    private static Map<String, Object> fields() {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("verb", "GET");
        fields.put("clientPath", "/loans/{id}");
        fields.put("matchedPattern", "/loans/{id}");
        return fields;
    }

    /** A reverse proof callee ← caller ← … : one reversed calls hop, then one reversed declared hop. */
    private static ProofTrace reverse(String style) {
        ProofHop calls = new ProofHop(CALLEE, "calls", CALLER, "EXACT", null, "varies", false, List.of("ev-1"),
                "direct", "must", null, null, true);
        ProofHop invokes = new ProofHop(ENDPOINT, FEIGN, CLIENT, "INFERRED", null, null, true, List.of("ev-2"),
                null, null, List.of("field"), fields(), true);
        ProofPath one = new ProofPath(List.of(calls), 1, "EXACT", mix(1, 0), 1.0);
        ProofPath two = new ProofPath(List.of(invokes), 1, "INFERRED", mix(0, 1), 0.8);
        return new ProofTrace(CALLEE, CALLER, "gen-1", "FRESH", style, List.of(one, two), null,
                List.of(CALL, INVOKE), false, List.of());
    }

    /** The forward proof caller → callee as base serves it. */
    private static ProofTrace forward() {
        ProofHop calls = new ProofHop(CALLER, "calls", CALLEE, "EXACT", null, "varies", false, List.of("ev-1"),
                "direct", "must", null, null);
        ProofPath path = new ProofPath(List.of(calls), 1, "EXACT", mix(1, 0), 1.0);
        return new ProofTrace(CALLER, CALLEE, "gen-1", "FRESH", "proof", List.of(path), null, List.of(CALL), false,
                List.of());
    }

    private static Map<String, Integer> mix(int exact, int inferred) {
        Map<String, Integer> mix = new LinkedHashMap<>();
        mix.put("EXACT", exact);
        mix.put("INFERRED", inferred);
        mix.put("HEURISTIC", 0);
        mix.put("MANUAL", 0);
        return mix;
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> hops(ProofTrace trace, int path) {
        List<Map<String, Object>> paths = (List<Map<String, Object>>) ExplainRelatedTool.toPayload(trace)
                .get("paths");
        return (List<Map<String, Object>>) paths.get(path).get("hops");
    }

    @Test
    void aReversedHopSaysSoRightAfterTargetId() {
        Map<String, Object> hop = hops(reverse("proof"), 0).getFirst();

        assertThat(new ArrayList<>(hop.keySet())).containsExactly("sourceId", "linkType", "targetId", "reversed",
                "confidence", "edgeTypeDescription", "edgeConfidenceClass", "registryMiss", "invocationForm",
                "targetResolution", "evidenceRefs");
        assertThat(hop).containsEntry("reversed", true);
        assertThat(ResponseJson.toJson(hop)).startsWith("{\"sourceId\":\"" + CALLEE + "\",\"linkType\":\"calls\","
                + "\"targetId\":\"" + CALLER + "\",\"reversed\":true,\"confidence\":\"EXACT\"");
    }

    @Test
    void aForwardHopCarriesNoReversedKeyAtAll() {
        assertThat(hops(forward(), 0).getFirst()).doesNotContainKey("reversed");
        assertThat(ResponseJson.toJson(ExplainRelatedTool.toPayload(forward()))).doesNotContain("reversed");
    }

    @Test
    void summaryStyleKeepsTheMarkerBandAndFacetsAndDropsOnlyTheEvidenceReferences() {
        Map<String, Object> proof = hops(reverse("proof"), 1).getFirst();
        Map<String, Object> summary = hops(reverse("summary"), 1).getFirst();

        assertThat(summary).doesNotContainKey("evidenceRefs");
        Map<String, Object> proofWithoutRefs = new LinkedHashMap<>(proof);
        proofWithoutRefs.remove("evidenceRefs");
        assertThat(ResponseJson.toJson(summary)).isEqualTo(ResponseJson.toJson(proofWithoutRefs))
                .isEqualTo("{\"sourceId\":\"" + ENDPOINT + "\",\"linkType\":\"" + FEIGN + "\",\"targetId\":\""
                        + CLIENT + "\",\"reversed\":true,\"confidence\":\"INFERRED\","
                        + "\"registryMiss\":true,\"linkSites\":[\"field\"],"
                        + "\"linkFields\":{\"verb\":\"GET\",\"clientPath\":\"/loans/{id}\","
                        + "\"matchedPattern\":\"/loans/{id}\"}}");
    }

    @Test
    void theMarkdownAndPlainRenderingsFlipTheArrowOnTheReversedHopOnly() {
        String markdown = new ExplainRelatedRenderer(ResponseFormat.MARKDOWN).render(reverse("proof"));
        String plain = new ExplainRelatedRenderer(ResponseFormat.PLAIN).render(reverse("proof"));

        assertThat(markdown).contains("- " + CALLEE + " ← [calls/EXACT] " + CALLER + " {invocationForm=direct, "
                + "targetResolution=must} [ev-1]\n");
        assertThat(markdown).startsWith("# explain_related — " + CALLEE + " → " + CALLER);
        assertThat(plain).contains("- " + CALLEE + " <- [calls/EXACT] " + CALLER);
        assertThat(new ExplainRelatedRenderer(ResponseFormat.MARKDOWN).render(forward()))
                .contains("- " + CALLER + " → [calls/EXACT] " + CALLEE).doesNotContain("←");
    }

    @Test
    void aForwardProofServesTheBaseBytesInEveryFormat() {
        assertThat(ResponseJson.toJson(ExplainRelatedTool.toPayload(forward()))).isEqualTo(FORWARD_JSON_AT_BASE);
        assertThat(new ExplainRelatedRenderer(ResponseFormat.MARKDOWN).render(forward()))
                .isEqualTo(FORWARD_MARKDOWN_AT_BASE);
        assertThat(new ExplainRelatedRenderer(ResponseFormat.PLAIN).render(forward())).isEqualTo(FORWARD_PLAIN_AT_BASE);
    }

    @Test
    void theOutputSchemaDeclaresTheMarkerAsABooleanOnTheProofHop() throws Exception {
        JsonNode schema;
        try (InputStream in = getClass().getClassLoader().getResourceAsStream("mcp/tools/explain_related.schema.json")) {
            schema = new ObjectMapper().readTree(in);
        }
        JsonNode reversed = schema.path("outputSchema").path("oneOf").path(0).path("properties").path("paths")
                .path("items").path("properties").path("hops").path("items").path("properties").path("reversed");

        assertThat(reversed.path("type").asText()).isEqualTo("boolean");
        assertThat(reversed.path("description").asText()).contains("(530)", "against its stored direction",
                "Absent on every other hop");
    }

    /** Captured from base (master 2e2b68bcc) for {@link #forward()}. */
    private static final String FORWARD_JSON_AT_BASE = "{\"from\":\"" + CALLER + "\",\"to\":\"" + CALLEE + "\","
            + "\"generationId\":\"gen-1\",\"freshness\":\"FRESH\",\"style\":\"proof\",\"paths\":[{\"hops\":[{"
            + "\"sourceId\":\"" + CALLER + "\",\"linkType\":\"calls\",\"targetId\":\"" + CALLEE + "\","
            + "\"confidence\":\"EXACT\",\"edgeConfidenceClass\":\"varies\",\"registryMiss\":false,"
            + "\"invocationForm\":\"direct\",\"targetResolution\":\"must\",\"evidenceRefs\":[\"ev-1\"]}],"
            + "\"pathLength\":1,\"aggregateBand\":\"EXACT\",\"confidenceMix\":{\"EXACT\":1,\"INFERRED\":0,"
            + "\"HEURISTIC\":0,\"MANUAL\":0},\"confidenceWeight\":1.0}],\"evidencePacket\":[{\"id\":\"ev-1\","
            + "\"artifactId\":\"" + CALLER + "\",\"sourcePath\":\"src/Caller.java\",\"lineStart\":3,\"lineEnd\":3,"
            + "\"reason\":\"calls run\",\"confidence\":\"EXACT\",\"producer\":\"java-source\"}],\"truncated\":false}";
    private static final String FORWARD_MARKDOWN_AT_BASE = "# explain_related — " + CALLER + " → " + CALLEE
            + " — freshness=FRESH — 1 path(s)\n\n## Path 1: EXACT (1 hop(s), weight=1.00)\n- " + CALLER
            + " → [calls/EXACT] " + CALLEE + " {invocationForm=direct, targetResolution=must} [ev-1]\n\n"
            + "## Evidence (1)\n- ev-1: src/Caller.java:3 [java-source, EXACT]\n\n";
    private static final String FORWARD_PLAIN_AT_BASE = "# explain_related — " + CALLER + " -> " + CALLEE
            + " — freshness=FRESH — 1 path(s)\n\n## Path 1: EXACT (1 hop(s), weight=1.00)\n- " + CALLER
            + " -> [calls/EXACT] " + CALLEE + " {invocationForm=direct, targetResolution=must} [ev-1]\n\n"
            + "## Evidence (1)\n- ev-1: src/Caller.java:3 [java-source, EXACT]\n\n";
}
