package io.effective.retrieval.mcp.madd;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * Feature 187 (179-FU) US2 — the published {@code outputSchema} of all 9 MADD deferring tools is a
 * {@code oneOf(directBranch, deferredEnvelope)} that is contract-honest for BOTH a direct response and
 * a deferred envelope. Asserts on the real on-disk schema resources (the honesty surface is the schema
 * files + {@code get_tool_docs section=output}, NOT {@code tools/list}). Covers:
 *
 * <ul>
 *   <li>FR-001/FR-003: each tool's {@code outputSchema.oneOf} has exactly 2 branches; the direct
 *       branch's {@code required} array is the tool's EXACT prior array (verbatim — no widening).
 *   <li>FR-022: every tool's inline deferred branch is structurally identical to ONE canonical
 *       envelope definition (single-source-of-truth via test, mirroring the 176/186 guard) AND a real
 *       {@link DeferredDeliveryEnvelope#deferred} envelope satisfies that canonical branch (I2).
 *   <li>FR-006: the two branches are MUTUALLY EXCLUSIVE — a representative direct payload matches
 *       only the direct branch, a deferred envelope matches only the deferred branch (both directions,
 *       the C6 trap), including each tool's error/honest-empty shape (OQ-3 neutralized).
 * </ul>
 */
class MaddOutputSchemaOneOfTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    /** The 8 deferring tools whose direct branch is the verbatim flat schema (its required array). */
    private static final Map<String, List<String>> INLINE_DIRECT_REQUIRED = Map.ofEntries(
            // Feature 398 (FR-006): data/followupHandles/responseConfidence left this array —
            // Rule 1 omits them when empty, so requiring them was a claim no served page kept.
            Map.entry("search_artifacts", List.of("generationId", "summary",
                    "truncated", "refinementHints", "pageInfo")),
            // Feature 399: diagnostics left `required` — an array Rule 1 drops when empty, and a
            // source page routinely carries none.
            // Feature 518: hits and followupHandles left too (both absent on a zero-hit page).
            Map.entry("search_source", List.of("total", "returned", "hasMore")),
            // Feature 399: impacted and responseConfidence left `required` — both are Rule-1-
            // droppable and both were absent on an ordinary served page.
            // Feature 518: diagnostics left too (absent on a clean reply; 512's served test restored it).
            // Feature 531: the origin is named by branch 0's anyOf (originArtifactId or origins).
            Map.entry("impact", List.of("freshnessState")),
            // Feature 399: followupHandles and truncation left `required` (Rule-1-droppable, absent).
            // Feature 518: sections and diagnostics left too (absent on a clustered artifact with no sections).
            Map.entry("describe_artifact_structure", List.of("generation", "artifact",
                    "relationships", "evidence", "responseConfidence")),
            // Feature427: common carrier selects success/error/refusal; typed nested obligations
            // and missing-field negatives are verified by RecommendationResponseSchemaTest.
            Map.entry("recommend_tests", List.of("status")),
            Map.entry("assemble_fix_context", List.of("status", "callers", "callees")),
            Map.entry("traverse", List.of("generationId", "summary",
                    "truncated", "responseSizeBytes")),
            // Feature426: root carrier requirements; nested success/error/refusal obligations are
            // value-validated on actual tool-docs replies by UnreferencedResponseSchemaTest.
            Map.entry("find_unreferenced", List.of("status", "caveat")),
            // Feature 193: explain_stack_trace ships oneOf from birth (verbatim-required idiom;
            // the direct payload carries a non-"deferred" status, so there is NO not-guard — PC2).
            // Feature 518: exceptionChain and frames left (absent when the input holds no frames).
            Map.entry("explain_stack_trace", List.of("recommendation", "unmappedSummary", "parseStats")));

    /** All 11 supported deferring tools (template + 8 conversions + 191 + 193). */
    private static final List<String> ALL_TOOLS = List.of(
            "search_artifacts", "search_source", "impact", "describe_artifact_structure",
            "recommend_tests", "assemble_fix_context", "traverse", "trace_boundary_flow",
            "assemble_related_context", "find_unreferenced", "explain_stack_trace");

    private static JsonNode loadSchema(String tool) throws Exception {
        String resource = "/mcp/tools/" + tool + ".schema.json";
        try (InputStream in = MaddOutputSchemaOneOfTest.class.getResourceAsStream(resource)) {
            assertThat(in).as("schema resource %s present on classpath", resource).isNotNull();
            return JSON.readTree(new String(in.readAllBytes(), StandardCharsets.UTF_8));
        }
    }

    private static JsonNode oneOf(String tool) throws Exception {
        JsonNode oneOf = loadSchema(tool).path("outputSchema").path("oneOf");
        assertThat(oneOf.isArray()).as("%s outputSchema.oneOf is an array", tool).isTrue();
        return oneOf;
    }

    // ---- T2: structure + verbatim required ------------------------------------------------------

    @Test
    void everyDeferringToolPublishesOneOfWithExactlyTwoBranches() throws Exception {
        for (String tool : ALL_TOOLS) {
            // Feature 518: describe_artifact_structure gained its not-found branch, assemble_fix_context its
            // invalid-token-budget branch. Feature 523: trace_boundary_flow describes forward, reverse, no-rows and
            // the gateway's bounded wrapper around the deferral at index 1.
            int expected = "trace_boundary_flow".equals(tool) ? 5
                    : Set.of("impact", "describe_artifact_structure", "assemble_fix_context").contains(tool) ? 3 : 2;
            assertThat(oneOf(tool)).as("%s oneOf branch count", tool).hasSize(expected);
        }
    }

    @Test
    void inlineDirectBranchPreservesTheVerbatimRequiredArray() throws Exception {
        for (Map.Entry<String, List<String>> e : INLINE_DIRECT_REQUIRED.entrySet()) {
            JsonNode direct = oneOf(e.getKey()).get(0);
            assertThat(stringList(direct.path("required")))
                    .as("%s direct branch required (verbatim, FR-003)", e.getKey())
                    .isEqualTo(e.getValue());
        }
    }

    @Test
    void templateDirectBranchResolvesWithinThePublishedOutput() throws Exception {
        JsonNode arc = loadSchema("assemble_related_context");
        JsonNode direct = arc.path("outputSchema").path("oneOf").get(0);
        // Feature433: refs resolve within the published outputSchema, not the raw tool wrapper.
        assertThat(direct.path("$ref").asText()).isEqualTo("#/$defs/directPacket");
        // directPacket still present and carries snapshotId but NOT resultHandle/status (R4 exclusivity).
        JsonNode packetRequired = arc.path("outputSchema").path("$defs").path("directPacket").path("required");
        assertThat(stringList(packetRequired)).contains("snapshotId").doesNotContain("resultHandle", "status");
    }

    @Test
    void traceBoundaryFlowDirectBranchesAreClosedAndRequireAKeyNoEnvelopeCarries() throws Exception {
        // FR-005/OQ-4 originally made branch 0 a permissive object with a not-guard on status+resultHandle. Feature
        // 523 replaced it with described branches: each is closed (so status/resultHandle are rejected outright) and
        // requires a key the deferred envelope never carries (subject; the bounded wrapper's result).
        JsonNode oneOf = oneOf("trace_boundary_flow");
        assertThat(oneOf.get(1)).as("the deferral keeps index 1").isEqualTo(canonicalDeferredBranch());
        for (int i : new int[] {0, 2, 3, 4}) {
            JsonNode branch = oneOf.get(i);
            assertThat(branch.path("type").asText()).as("branch %d type", i).isEqualTo("object");
            assertThat(branch.path("additionalProperties").isBoolean()
                    && !branch.path("additionalProperties").asBoolean()).as("branch %d is closed", i).isTrue();
            assertThat(stringList(branch.path("required"))).as("branch %d requires a non-envelope key", i)
                    .containsAnyOf("subject", "result").doesNotContain("status", "resultHandle");
        }
    }

    // ---- T3: consistency / single-source-of-truth (FR-022) --------------------------------------

    /** The ONE canonical deferred-branch definition (D1). Every tool's deferred branch must equal it. */
    private static JsonNode canonicalDeferredBranch() throws Exception {
        // Parse from the search_artifacts file so the expected constant cannot drift independently —
        // but assert its shape explicitly so a wrong file edit is caught.
        return oneOf("search_artifacts").get(1);
    }

    @Test
    void allDeferringToolsShareOneStructurallyIdenticalDeferredBranch() throws Exception {
        JsonNode canonical = canonicalDeferredBranch();
        // Pin the canonical shape so the SSoT itself is asserted, not just internal agreement.
        assertThat(canonical.path("type").asText()).isEqualTo("object");
        assertThat(stringList(canonical.path("required")))
                .containsExactly("status", "resultHandle", "snapshotId", "meta");
        assertThat(canonical.path("properties").path("status").path("const").asText())
                .isEqualTo("deferred");
        assertThat(stringList(canonical.path("properties").path("meta").path("required")))
                .containsExactly("tool", "deliveryPolicy", "size");

        for (String tool : ALL_TOOLS) {
            JsonNode deferred = oneOf(tool).get(1);
            assertThat(deferred).as("%s deferred branch == canonical (FR-022)", tool)
                    .isEqualTo(canonical);
        }
    }

    @Test
    void realBuiltEnvelopeSatisfiesTheCanonicalDeferredBranch() throws Exception {
        // I2: close the loop — a production DeferredDeliveryEnvelope.deferred(...) must satisfy the
        // canonical branch (required keys + status const + meta.required) so a builder change is caught.
        DeferredDeliveryEnvelope.SizeStats size = new DeferredDeliveryEnvelope.SizeStats(
                40_000, 32_768, 65_536, 10_000, true, false, false);
        Map<String, Object> envelope = DeferredDeliveryEnvelope.deferred(
                "rh_abc", "index:art-1:graph-1", "search_artifacts", "auto",
                CacheMode.PAYLOAD_NO_SOURCE, false, size, ResultStats.empty());
        JsonNode node = JSON.valueToTree(envelope);

        assertThat(matchesBranch(node, canonicalDeferredBranch())).isTrue();
        // It legitimately carries EXTRA keys beyond required (sourceCached etc.) — matchesBranch must
        // NOT reject those (real envelopes are open).
        assertThat(node.path("meta").has("sourceCached")).isTrue();
    }

    // ---- T4: mutual exclusivity, both directions (the C6 trap, FR-006) --------------------------

    @Test
    void directPayloadMatchesOnlyTheDirectBranch() throws Exception {
        for (Map.Entry<String, List<String>> e : INLINE_DIRECT_REQUIRED.entrySet()) {
            JsonNode oneOf = oneOf(e.getKey());
            ObjectNode direct = representativeDirect(e.getValue());
            assertThat(matchesBranch(direct, oneOf.get(0)))
                    .as("%s direct payload matches direct branch", e.getKey()).isTrue();
            assertThat(matchesBranch(direct, oneOf.get(1)))
                    .as("%s direct payload does NOT match deferred branch", e.getKey()).isFalse();
        }
    }

    @Test
    void deferredEnvelopeMatchesOnlyTheDeferredBranch() throws Exception {
        JsonNode envelope = representativeDeferred();
        for (Map.Entry<String, List<String>> e : INLINE_DIRECT_REQUIRED.entrySet()) {
            JsonNode oneOf = oneOf(e.getKey());
            assertThat(matchesBranch(envelope, oneOf.get(1)))
                    .as("%s deferred envelope matches deferred branch", e.getKey()).isTrue();
            assertThat(matchesBranch(envelope, oneOf.get(0)))
                    .as("%s deferred envelope does NOT match direct branch", e.getKey()).isFalse();
        }
    }

    @Test
    void traceBoundaryFlowDeferredEnvelopeExcludedByNotGuardAndDirectByLackOfData() throws Exception {
        JsonNode oneOf = oneOf("trace_boundary_flow");
        JsonNode envelope = representativeDeferred();
        // Every trace branch requires subject (or, for the bounded wrapper, result), which the envelope lacks.
        for (int i : new int[] {0, 2, 3, 4}) {
            assertThat(matchesBranch(envelope, oneOf.get(i)))
                    .as("deferred envelope excluded from trace branch %d", i).isFalse();
        }
        assertThat(matchesBranch(envelope, oneOf.get(1))).isTrue();
        // A direct forward trace payload (neither status nor resultHandle) passes branch 0 and is excluded from
        // the deferred branch (lacks status==deferred + resultHandle). TraceBoundaryFlowSchemaTest validates
        // served replies against the full branches.
        ObjectNode tracePayload = JSON.createObjectNode();
        tracePayload.put("subject", "/owners/{id}");
        tracePayload.put("truncated", false);
        tracePayload.put("freshnessState", "CURRENT");
        tracePayload.putArray("candidates").addObject().put("artifactId", "spring.endpoint:example.A#GET");
        tracePayload.putObject("pageInfo").put("returned", 3);
        assertThat(matchesBranch(tracePayload, oneOf.get(0)))
                .as("direct trace payload passes the forward branch").isTrue();
        assertThat(matchesBranch(tracePayload, oneOf.get(1)))
                .as("direct trace payload excluded from deferred branch").isFalse();
    }

    @Test
    void errorAndEmptyPayloadsStillMatchTheDirectBranchOnly() throws Exception {
        // OQ-3 neutralized: the direct branch is the verbatim pre-187 schema, so a tool's error/empty
        // shape validates against it exactly as before. Spot-check the highest-risk status-first tools
        // plus a bm25-suppressed empty search.
        // recommend_tests: status=ok with empty lists (still carries every required key).
        ObjectNode rt = JSON.createObjectNode();
        rt.put("status", "ok");
        rt.put("totalDistinct", 0);
        rt.putArray("directEvidenceTests");
        rt.putArray("extendedTests");
        rt.putArray("coverageGaps");
        rt.put("truncated", false);
        rt.put("omittedCount", 0);
        rt.put("radiusTruncated", false);
        rt.put("radiusOmittedCount", 0);
        rt.put("caveat", "none");
        assertExclusiveDirect("recommend_tests", rt);

        // assemble_fix_context: status=fix_context.not_indexed with empty caller/callee lists.
        ObjectNode fc = JSON.createObjectNode();
        fc.put("status", "fix_context.not_indexed");
        fc.putArray("callers");
        fc.putArray("callees");
        assertExclusiveDirect("assemble_fix_context", fc);

        // search_artifacts: bm25-suppressed empty data (all required keys present, data empty).
        ObjectNode sa = JSON.createObjectNode();
        sa.put("generationId", "art-1");
        sa.putArray("data");
        sa.put("summary", "no confident matches");
        sa.putArray("followupHandles");
        sa.put("truncated", false);
        sa.putObject("responseConfidence");
        sa.putArray("refinementHints");
        sa.putNull("pageInfo");
        assertExclusiveDirect("search_artifacts", sa);
    }

    private void assertExclusiveDirect(String tool, JsonNode payload) throws Exception {
        JsonNode oneOf = oneOf(tool);
        assertThat(matchesBranch(payload, oneOf.get(0)))
                .as("%s error/empty payload matches direct branch", tool).isTrue();
        assertThat(matchesBranch(payload, oneOf.get(1)))
                .as("%s error/empty payload does NOT match deferred branch", tool).isFalse();
    }

    // ---- structural validation helpers (OQ-2: no third-party JSON-schema validator) -------------

    /**
     * STRUCTURAL branch match: the payload satisfies the branch's top-level {@code required} keys, any
     * {@code properties.*.const} on a required key, and the branch's {@code not.required} guard. It does
     * NOT reject EXTRA keys (real envelopes/payloads are open — I2). Handles the template's {@code $ref}
     * direct branch by resolving against directPacket's required (snapshotId, no resultHandle/status).
     */
    private boolean matchesBranch(JsonNode payload, JsonNode branch) {
        if (branch.has("$ref")) {
            // Only the in-file directPacket ref appears as a branch here; its discriminating shape is
            // "snapshotId present, resultHandle/status absent". A deferred envelope (status+handle)
            // therefore fails it; a direct packet passes.
            return payload.has("snapshotId") && !payload.has("resultHandle")
                    && payload.path("status").asText("").equals("");
        }
        JsonNode notReq = branch.path("not").path("required");
        if (notReq.isArray()) {
            boolean hasAllForbidden = true;
            for (JsonNode k : notReq) {
                if (!payload.has(k.asText())) {
                    hasAllForbidden = false;
                    break;
                }
            }
            if (hasAllForbidden) {
                return false; // the not-guard is violated → branch does not match.
            }
        }
        JsonNode required = branch.path("required");
        if (required.isArray()) {
            for (JsonNode k : required) {
                if (!payload.has(k.asText())) {
                    return false;
                }
            }
        }
        // Honor a const on any required property (the deferred branch's status const "deferred").
        JsonNode props = branch.path("properties");
        for (JsonNode k : required) {
            String name = k.asText();
            JsonNode constNode = props.path(name).path("const");
            if (!constNode.isMissingNode()
                    && !constNode.asText().equals(payload.path(name).asText(null))) {
                return false;
            }
        }
        return true;
    }

    private static List<String> stringList(JsonNode array) {
        List<String> out = new java.util.ArrayList<>();
        if (array.isArray()) {
            array.forEach(n -> out.add(n.asText()));
        }
        return out;
    }

    private ObjectNode representativeDirect(List<String> requiredKeys) {
        ObjectNode node = JSON.createObjectNode();
        for (String key : requiredKeys) {
            node.put(key, "x");
        }
        return node;
    }

    private JsonNode representativeDeferred() {
        ObjectNode env = JSON.createObjectNode();
        env.put("status", "deferred");
        env.put("resultHandle", "rh_1");
        env.put("snapshotId", "index:art-1:graph-1");
        ObjectNode meta = env.putObject("meta");
        meta.put("tool", "search_artifacts");
        meta.put("deliveryPolicy", "auto");
        meta.putObject("size").put("bytes", 40_000);
        meta.put("sourceCached", false); // an EXTRA key beyond required (open envelope).
        return env;
    }
}
