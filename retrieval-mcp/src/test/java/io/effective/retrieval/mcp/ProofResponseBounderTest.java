package io.effective.retrieval.mcp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.core.api.model.PluginToolDescriptor;
import io.effective.retrieval.core.runtime.context.EvidenceRecord;
import io.effective.retrieval.core.runtime.explain.ProofHop;
import io.effective.retrieval.core.runtime.explain.ProofPath;
import io.effective.retrieval.core.runtime.explain.ProofTrace;
import io.effective.retrieval.core.runtime.explain.WhyNot;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import io.effective.retrieval.mcp.render.ResponseFormat;
import io.effective.retrieval.mcp.tools.ExplainRelatedTool;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;

class ProofResponseBounderTest {
    static final String CODE = "retrieval.response_truncated";
    static final ObjectMapper JSON = new ObjectMapper();
    static final String ESCAPED = "位置🍏 \"branch\"\\file\n";
    private final McpResponseTruncator gateway = new McpResponseTruncator();

    static ProofTrace trace(String style) {
        List<EvidenceRecord> packet = new ArrayList<>();
        List<ProofPath> paths = new ArrayList<>();
        packet.add(new EvidenceRecord("ev-77", "source", "shared.java", 1, 1,
                "shared", "EXACT", "fixture", null, null));
        for (int i = 0; i < 20; i++) {
            String via = "via-" + i + "-" + ESCAPED.repeat(9);
            String id = "ev-" + (70 - i);
            packet.add(new EvidenceRecord(id, via, "fixture/" + ESCAPED.repeat(12) + i + ".java",
                    200 + i, 201 + i, "reason " + i, "EXACT", "fixture", null, null));
            ProofHop first = new ProofHop("source", "calls", via, "EXACT", "test", "EXACT", false,
                    List.of("ev-77"));
            ProofHop second = new ProofHop(via, "invokes", "sink", "EXACT", null, "EXACT", false,
                    List.of(id), null, null, List.of("field"), Map.of("verb", "GET"), i < 19);
            paths.add(new ProofPath(List.of(first, second), 2, "EXACT", Map.of("EXACT", 2), 1.0));
        }
        return new ProofTrace("source", "sink", "g", "FRESH", style, paths, null, packet, true,
                List.of("trace.search_budget_exhausted"), Set.of("invokes", "calls"));
    }

    static ProofTrace negative() {
        WhyNot miss = new WhyNot(WhyNot.NO_PATH_WITHIN_BOUNDS, ESCAPED.repeat(300),
                "source", "sink", 1, null);
        return new ProofTrace("source", "sink", "g", "FRESH", "proof",
                List.of(), miss, List.of(), false, List.of());
    }

    static PluginToolDescriptor limit(int bytes) {
        return new PluginToolDescriptor("explain_related", "test", "", "", bytes,
                "FAST", List.of(), List.of(), "SUPPORTED", "");
    }

    static int bytes(String text) {
        return text.getBytes(StandardCharsets.UTF_8).length;
    }

    static int size(Object value) {
        return bytes(ResponseJson.toJson(value));
    }

    private JsonNode deliver(Object source, int limit) throws Exception {
        Object result = gateway.enforce(limit(limit), source);
        String text = ResponseJson.toJson(result);
        assertThat(bytes(text)).isLessThanOrEqualTo(limit);
        return JSON.readTree(text);
    }

    @Test
    void exactFitAndOneByteUnderOnTheRealCompactUtf8Projection() throws Exception {
        var page = ExplainRelatedTool.toPayload(trace("proof"));
        String original = ResponseJson.toJson(page);
        int full = bytes(original);
        assertThat(full).isGreaterThan(original.length());
        assertThat(new McpResponseSizer().estimateUtf8Bytes(page)).isEqualTo(full);
        assertThat(gateway.enforce(limit(full), page)).isSameAs(page);
        JsonNode partial = deliver(page, full - 1);
        assertThat(partial.path("returnedPaths").asInt()).isEqualTo(19);
        assertThat(partial.path("omittedPaths").asInt()).isOne();
        assertThat(partial.path("truncated").asBoolean()).isTrue();
        assertThat(partial.path("diagnostics").toString()).contains(CODE, "trace.search_budget_exhausted");
        assertThat(partial.path("generationId").asText()).isEqualTo("g");
        assertThat(partial.path("freshness").asText()).isEqualTo("FRESH");
        assertThat(partial.path("allowedLinkTypes")).isEqualTo(JSON.readTree("[\"calls\",\"invokes\"]"));
        assertThat(partial.at("/completeness/state").asText()).isEqualTo("truncated");
        assertThat(partial.at("/completeness/bounds/0/name").asText()).isEqualTo("traceNodeBudget");
        assertThat(partial.at("/completeness/bounds/1/name").asText()).isEqualTo("maxResponseSize");
        assertThat(partial.at("/completeness/bounds/1/relaxable").asBoolean(true)).isFalse();
        assertThat(partial.path("narrowingHint").asText()).contains("summary");
        assertPacket(partial);
        assertThat(ResponseJson.toJson(page)).isEqualTo(original);
        assertThat(deliver(page, full)).isEqualTo(JSON.readTree(original));
    }

    static void assertPacket(JsonNode partial) {
        Set<String> cited = new TreeSet<>();
        Set<String> seen = new TreeSet<>();
        int count = partial.path("returnedPaths").asInt();
        assertThat(count).isBetween(1, 19);
        assertThat(partial.path("paths").size()).isEqualTo(count);
        assertThat(partial.path("omittedPaths").asInt()).isEqualTo(20 - count);
        for (int i = 0; i < count; ++i) {
            JsonNode hops = partial.path("paths").get(i).path("hops");
            assertThat(hops.size()).isEqualTo(2);
            assertThat(hops.get(0).path("targetId").asText()).startsWith("via-" + i + "-");
            assertThat(hops.get(0).at("/evidenceRefs/0").asText()).isEqualTo("ev-77");
            assertThat(hops.get(1).at("/evidenceRefs/0").asText()).isEqualTo("ev-" + (70 - i));
            assertThat(hops.get(1).path("reversed").asBoolean()).isTrue();
            assertThat(hops.get(1).at("/linkFields/verb").asText()).isEqualTo("GET");
            assertThat(hops.get(1).at("/linkSites/0").asText()).isEqualTo("field");
            for (JsonNode hop : hops) {
                for (JsonNode ref : hop.path("evidenceRefs")) cited.add(ref.asText());
            }
        }
        for (JsonNode record : partial.path("evidencePacket")) {
            String id = record.path("id").asText();
            assertThat(seen.add(id)).as(id).isTrue();
            JsonNode defaults = partial.path("evidencePacketDefaults");
            assertThat(record.has("producer") ? record.get("producer").asText()
                    : defaults.path("producer").asText()).isEqualTo("fixture");
            if (id.equals("ev-77")) {
                assertThat(record.path("sourcePath").asText()).isEqualTo("shared.java");
            } else {
                int index = 70 - Integer.parseInt(id.substring(3));
                assertThat(record.path("lineStart").asInt()).isEqualTo(200 + index);
                assertThat(record.path("sourcePath").asText()).isEqualTo(
                        "fixture/" + ESCAPED.repeat(12) + index + ".java");
            }
        }
        assertThat(seen).isEqualTo(cited).hasSize(count + 1);
    }

    @Test
    void compactDefaultsAreRestoredBeforeCutAndNeverLeakToLaterReads() throws Exception {
        var page = ExplainRelatedTool.toPayload(trace("proof"));
        String encoded = ResponseJson.toJson(page);
        assertThat(encoded).contains("pathsDefaults", "evidencePacketDefaults");
        Object cached = JSON.readValue(encoded, Map.class);
        int small = size(page) / 4;
        JsonNode direct = deliver(page, small);
        JsonNode fromCache = deliver(cached, small);
        assertPacket(direct);
        assertPacket(fromCache);
        assertThat(fromCache).isEqualTo(direct);
        assertThat(fromCache.path("returnedPaths").asInt()).isLessThan(10);
        assertThat(deliver(cached, size(page))).isEqualTo(JSON.readTree(encoded));
        assertThat(deliver(cached, small)).isEqualTo(fromCache);
    }

    @Test
    void summaryDropsWholePathsWithoutAddingCitations() throws Exception {
        var page = ExplainRelatedTool.toPayload(trace("summary"));
        JsonNode partial = deliver(page, size(page) / 2);
        assertThat(partial.path("returnedPaths").asInt()).isBetween(1, 19);
        assertThat(partial.path("paths").size()).isEqualTo(partial.path("returnedPaths").asInt());
        assertThat(partial.path("style").asText()).isEqualTo("summary");
        assertThat(partial.toString()).doesNotContain("evidencePacket", "evidenceRefs");
        assertThat(partial.path("narrowingHint").asText()).contains("maxDepth");
    }

    @Test
    void noCompleteFirstPathIsABudgetResultNotAnAbsenceClaim() throws Exception {
        var page = ExplainRelatedTool.toPayload(trace("proof"));
        JsonNode none = deliver(page, 700);
        assertThat(none.path("reason").asText()).isEqualTo("first_path_too_large");
        assertThat(none.path("returnedPaths").asInt(-1)).isZero();
        assertThat(none.path("omittedPaths").asInt()).isEqualTo(20);
        assertThat(none.at("/completeness/state").asText()).isEqualTo("budget-partial");
        assertThat(none.path("narrowingHint").asText()).contains("summary");
        assertThat(none.toString()).contains(CODE).doesNotContain("whyNot", "evidencePacket", "Defaults", "\"paths\"");
        JsonNode unavailable = deliver(ExplainRelatedTool.toPayload(negative()), 700);
        assertThat(unavailable.path("reason").asText()).isEqualTo("explanation_too_large");
        assertThat(unavailable.path("omittedPaths").asInt(-1)).isZero();
        assertThat(unavailable.has("whyNot")).isFalse();
        assertThat(deliver(page, 64).path("code").asText()).isEqualTo(CODE);
        assertThat(deliver(page, 2).toString()).isEqualTo("{}");
        assertThatThrownBy(() -> gateway.enforce(limit(1), page)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void deliveryOmissionPreservesIndependentTraversalBoundsAndPosture() throws Exception {
        var exhausted = new WhyNot(WhyNot.SEARCH_BUDGET_EXHAUSTED, ESCAPED.repeat(300),
                "source", "sink", 3, true);
        var negative = new ProofTrace("source", "sink", "g", "FRESH", "proof",
                List.of(), exhausted, List.of(), false, List.of("trace.search_budget_exhausted"));
        for (var trace : List.of(trace("proof"), negative)) {
            var page = ExplainRelatedTool.toPayload(trace);
            var completeness = new java.util.LinkedHashMap<String, Object>();
            ((Map<?, ?>) page.get("completeness")).forEach((k, v) -> completeness.put(k.toString(), v));
            completeness.put("posture", "open");
            page.put("completeness", completeness);
            String original = ResponseJson.toJson(page);
            JsonNode result = deliver(page, 700);
            assertThat(result.path("diagnostics").size()).isEqualTo(2);
            assertThat(result.at("/diagnostics/0").asText()).isEqualTo("trace.search_budget_exhausted");
            assertThat(result.at("/diagnostics/1").asText()).isEqualTo(CODE);
            assertThat(result.at("/completeness/state").asText()).isEqualTo("budget-partial");
            assertThat(result.at("/completeness/posture").asText()).isEqualTo("open");
            assertThat(result.at("/completeness/bounds/0/name").asText()).isEqualTo("traceNodeBudget");
            assertThat(result.at("/completeness/bounds/1/name").asText()).isEqualTo("maxResponseSize");
            assertThat(result.at("/completeness/bounds/1/limit").asInt()).isEqualTo(700);
            assertThat(result.path("returnedPaths").asInt(-1)).isZero();
            assertThat(result.path("omittedPaths").asInt(-1)).isEqualTo(trace.paths().size());
            for (String key : List.of("whyNot", "from", "to", "generationId", "allowedLinkTypes", "paths",
                    "pathsDefaults", "evidencePacket", "evidencePacketDefaults")) {
                assertThat(result.has(key)).as(key).isFalse();
            }
            assertThat(ResponseJson.toJson(page)).isEqualTo(original);
            for (var format : List.of(ResponseFormat.MARKDOWN, ResponseFormat.PLAIN)) {
                var rendered = new RenderedProof(trace, format);
                assertThat(deliver(rendered, 700).path("rendered").asText())
                        .contains(CODE, "trace.search_budget_exhausted", "returnedPaths=0")
                        .doesNotContain("## Path", "why-not", "source", "sink");
            }
        }
    }

    @Test
    void invalidWitnessTableCannotBeServedAsProof() throws Exception {
        var page = ExplainRelatedTool.toPayload(trace("proof"));
        var packet = (List<?>) page.get("evidencePacket");
        for (var malformed : List.of(packet.subList(1, packet.size()), List.of(packet.getFirst(), packet.getFirst()))) {
            page.put("evidencePacket", malformed);
            JsonNode response = deliver(page, 4_000);
            assertThat(response.path("reason").asText()).isEqualTo("proof_unavailable");
            assertThat(response.has("paths")).isFalse();
        }
    }

    @Test
    void aFittingMalformedPacketIsNotAnExceptionToTheCitationRule() throws Exception {
        var proof = trace("proof");
        var missing = new ProofTrace("source", "sink", "g", "FRESH", "proof",
                proof.paths(), null, proof.evidencePacket().subList(1, 21), false, List.of());
        var json = ExplainRelatedTool.toPayload(missing);
        int enough = size(json) + 100;
        JsonNode refusal = deliver(json, enough);
        assertThat(refusal.path("reason").asText()).isEqualTo("proof_unavailable");
        assertThat(refusal.has("paths")).isFalse();
        assertThat(refusal.has("evidencePacket")).isFalse();
        var rendered = new RenderedProof(missing, io.effective.retrieval.mcp.render.ResponseFormat.PLAIN);
        JsonNode envelope = deliver(rendered, size(rendered) + 100);
        assertThat(envelope.path("rendered").asText()).contains("proof_unavailable", "returnedPaths=0")
                .doesNotContain("[ev-77]", "## Path");
    }

    @Test
    void uncitedOriginalHopSurvivesWithoutInventedEvidence() throws Exception {
        var source = trace("proof");
        var original = source.paths().getFirst().hops();
        ProofHop first = new ProofHop("source", "calls", original.getFirst().targetId(),
                "EXACT", "test", "EXACT", false, List.of());
        var paths = new ArrayList<>(source.paths());
        paths.set(0, new ProofPath(List.of(first, original.getLast()), 2, "EXACT", Map.of("EXACT", 2), 1.0));
        var proof = new ProofTrace("source", "sink", "g", "FRESH", "proof", paths, null,
                source.evidencePacket(), false, List.of());
        JsonNode partial = deliver(ExplainRelatedTool.toPayload(proof), 3000);
        assertThat(partial.path("returnedPaths").asInt()).isOne();
        assertThat(partial.at("/paths/0/hops/0").has("evidenceRefs")).isFalse();
        assertThat(partial.at("/evidencePacket/0/id").asText()).isEqualTo("ev-70");
        assertThat(partial.path("evidencePacket").size()).isOne();
    }

    @Test
    void serializationFallbackIsNeverAProofFastPath() throws Exception {
        McpResponseSizer failing = new McpResponseSizer() {
            @Override public SizeEstimate estimate(Object value, int maxBytes) {
                return new SizeEstimate(1, true, false);
            }
        };
        var page = ExplainRelatedTool.toPayload(trace("proof"));
        Object refusal = new McpResponseTruncator(failing).enforce(limit(65536), page);
        JsonNode result = JSON.readTree(ResponseJson.toJson(refusal));
        assertThat(result.has("paths")).isFalse();
        assertThat(result.path("reason").asText()).isEqualTo("proof_unavailable");
    }
}
