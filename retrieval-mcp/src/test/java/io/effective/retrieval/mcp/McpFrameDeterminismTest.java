package io.effective.retrieval.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import io.effective.retrieval.core.api.model.PluginToolDescriptor;
import io.effective.retrieval.core.api.model.RetrievalStatus;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 188 T007/T008 — determinism of the MCP JSON-RPC FRAME (FR-005) and of the oversize
 * truncation wrapper (plan-critique PC-1): the frame literals were multi-key {@code Map.of}
 * (per-JVM key order on every response), and the truncated {@code McpBoundedToolResponse} is a
 * record serialized natively by Jackson — past the pass-0 payload-tree walk — so its preview and
 * hint/diagnostic maps must be canonical BEFORE wrapping (seam canonicalization + D8 record fixes).
 * All assertions are on the REAL served stdout bytes.
 */
class McpFrameDeterminismTest {

    private static final String CALL_PROBE =
            "{\"jsonrpc\":\"2.0\",\"id\":\"r1\",\"method\":\"tools/call\",\"params\":{\"name\":\"map_order_probe\",\"arguments\":{}}}";

    private static PluginToolDescriptor probeDescriptor(int maxResponseSize) {
        return new PluginToolDescriptor("map_order_probe", "Feature 188 probe", "", "",
                maxResponseSize, "FAST", List.of(), List.of("mcp-entrypoint"), "SUPPORTED", "");
    }

    // ---- FR-005: tools/call response frame ----

    @Test
    void toolsCallFrameEmitsConventionalDeterministicKeyOrder() {
        McpToolGateway gateway = new McpToolGateway();
        gateway.register(probeDescriptor(65_536), input -> Map.of("ok", true));

        McpEntrypointFixture.Invocation invocation =
                McpEntrypointFixture.invoke(gateway, McpEntrypointFixture.frame(CALL_PROBE));

        assertThat(invocation.exitCode()).isZero();
        // Exact frame layout: jsonrpc, id, result; content item type before text.
        assertThat(invocation.stdout())
                .contains("{\"jsonrpc\":\"2.0\",\"id\":\"r1\",\"result\":{\"content\":[{\"type\":\"text\",\"text\":\"");
    }

    private static final String INIT_FRAME =
            "{\"jsonrpc\":\"2.0\",\"id\":\"i1\",\"method\":\"initialize\",\"params\":{}}";

    @Test
    void initializeResultEmitsExactDocumentedOrder() {
        // Feature 316 appends `instructions` as the LAST result key. The prefix is still asserted
        // byte-exactly (Feature 188 key order); the instructions body is deliberately not pinned
        // here — its content is AgentInstructionsTest's job, and hardcoding it would make every
        // wording change look like a wire-contract break.
        McpToolGateway gateway = new McpToolGateway();

        McpEntrypointFixture.Invocation invocation =
                McpEntrypointFixture.invoke(gateway, McpEntrypointFixture.frame(INIT_FRAME));

        assertThat(invocation.stdout()).contains(
                "{\"jsonrpc\":\"2.0\",\"id\":\"i1\",\"result\":{\"protocolVersion\":\"2024-11-05\","
                        + "\"serverInfo\":{\"name\":\"effective-retrieval\",\"version\":\"0.1.0-SNAPSHOT\"},"
                        + "\"capabilities\":{\"tools\":{\"listChanged\":false}},\"instructions\":\"");
    }

    @Test
    void initializeWithoutAStatusSupplierRendersDoctrineOnlyAndStillSucceeds() {
        // A minimal gateway has no facade wired. Connect must still succeed and must say the state
        // is unavailable rather than inventing one.
        McpToolGateway gateway = new McpToolGateway();

        McpEntrypointFixture.Invocation invocation =
                McpEntrypointFixture.invoke(gateway, McpEntrypointFixture.frame(INIT_FRAME));

        assertThat(invocation.exitCode()).isZero();
        assertThat(invocation.stdout()).doesNotContain("\"error\"");
        assertThat(invocation.stdout()).contains("get_code_fragment");
        assertThat(invocation.stdout()).contains(AgentInstructions.UNAVAILABLE_LINE);
    }

    @Test
    void initializeWithAReadyStatusServesDoctrineAndTheLiveStateBlockTogether() {
        // US2 AS1 on the wire. The gateway degrade tests only prove the absent/null/throw paths, so
        // without this a wiring that never calls the supplier — or calls it and drops the state
        // block — would ship green against pure renderer fixtures.
        McpToolGateway gateway = new McpToolGateway();
        gateway.installStatusSupplier(() -> readyStatus("/srv/projects/demo", 46_000));

        McpEntrypointFixture.Invocation invocation =
                McpEntrypointFixture.invoke(gateway, McpEntrypointFixture.frame(INIT_FRAME));

        assertThat(invocation.exitCode()).isZero();
        String stdout = invocation.stdout();
        assertThat(stdout).contains("\"capabilities\":{\"tools\":{\"listChanged\":false}},\"instructions\":\"");
        assertThat(stdout).contains("get_code_fragment");
        assertThat(stdout).contains("/srv/projects/demo");
        assertThat(stdout).contains("46000 artifacts");
        assertThat(stdout).contains("freshness FRESH");
    }

    @Test
    void initializeWithAnUnboundStatusServesNotReadyAndTheFrozenRemediation() {
        // US1 AS1 on the wire. Unbound otherwise exists only as a renderer fixture plus a facade
        // contract behaviour, with nothing proving the two meet.
        McpToolGateway gateway = new McpToolGateway();
        gateway.installStatusSupplier(() -> RetrievalStatus.async("NOT_INDEXED", null, null,
                null, null, "NOT_INDEXED", null, null, null, 0, 0L, List.of(), null));

        McpEntrypointFixture.Invocation invocation =
                McpEntrypointFixture.invoke(gateway, McpEntrypointFixture.frame(INIT_FRAME));

        assertThat(invocation.exitCode()).isZero();
        String stdout = invocation.stdout();
        assertThat(stdout).contains(AgentInstructions.NOT_READY);
        assertThat(stdout).contains(AgentInstructions.REFUSE);
        assertThat(stdout).contains(AgentInstructions.REMEDIATION);
        assertThat(stdout).contains(AgentInstructions.RIGHT_NOW);
    }

    @Test
    void initializeSurvivesAThrowingStatusSupplier() {
        McpToolGateway gateway = new McpToolGateway();
        gateway.installStatusSupplier(() -> {
            throw new IllegalStateException("status read blew up");
        });

        McpEntrypointFixture.Invocation invocation =
                McpEntrypointFixture.invoke(gateway, McpEntrypointFixture.frame(INIT_FRAME));

        assertThat(invocation.exitCode()).isZero();
        assertThat(invocation.stdout()).doesNotContain("\"error\"");
        assertThat(invocation.stdout()).contains(AgentInstructions.UNAVAILABLE_LINE);
    }

    @Test
    void initializeInstructionsAreIdenticalAcrossConnectsWithTheSameStatus() {
        // The frame's determinism contract becomes "same status => same string"; two connects with
        // statuses differing only in job/generation/timestamps must still serve identical bytes.
        McpToolGateway first = new McpToolGateway();
        first.installStatusSupplier(() -> readyStatus("/srv/projects/demo", 12));
        McpToolGateway second = new McpToolGateway();
        second.installStatusSupplier(() -> RetrievalStatus.async("REUSED", "/srv/projects/demo",
                "other-job", "other-gen", "other-gen", "FRESH",
                java.time.Instant.parse("2027-01-01T00:00:00Z"), null, null, 3, 77L,
                List.of(), summaryOf(12)));

        String a = McpEntrypointFixture.invoke(first, McpEntrypointFixture.frame(INIT_FRAME)).stdout();
        String b = McpEntrypointFixture.invoke(second, McpEntrypointFixture.frame(INIT_FRAME)).stdout();

        assertThat(a).isEqualTo(b);
    }

    private static RetrievalStatus readyStatus(String root, int artifacts) {
        return RetrievalStatus.async("SUCCEEDED", root, "job-1", "gen-1", "gen-1", "FRESH",
                java.time.Instant.parse("2026-08-08T00:00:00Z"), null, null, 0, 1L,
                List.of(), summaryOf(artifacts));
    }

    private static io.effective.retrieval.core.api.model.IndexingValidationSummary summaryOf(int artifacts) {
        return new io.effective.retrieval.core.api.model.IndexingValidationSummary(
                "gen-1", "gen-1", "gen-1",
                io.effective.retrieval.core.api.model.GenerationFreshnessState.CURRENT, 1L,
                List.of("java-source"), artifacts, Map.of(), 0, 0, Map.of(), Map.of(),
                List.of(), Map.of(), false,
                new io.effective.retrieval.core.api.model.IndexingValidationSummary.Truncation(
                        1, 0, 0, 0, "none"),
                List.of());
    }

    @Test
    void repeatedInvocationsServeByteIdenticalResponses() {
        // Two separate server loops over the same gateway content: stdout must be byte-identical
        // (within one JVM this pins loop-level determinism; cross-JVM determinism follows from the
        // sorted/literal construction, which no longer depends on ImmutableCollections salt).
        McpToolGateway a = new McpToolGateway();
        a.register(probeDescriptor(65_536), input -> Map.of("zeta", 1, "alpha", 2, "mid", 3));
        McpToolGateway b = new McpToolGateway();
        b.register(probeDescriptor(65_536), input -> Map.of("zeta", 1, "alpha", 2, "mid", 3));

        String outA = McpEntrypointFixture.invoke(a, McpEntrypointFixture.frame(CALL_PROBE)).stdout();
        String outB = McpEntrypointFixture.invoke(b, McpEntrypointFixture.frame(CALL_PROBE)).stdout();

        assertThat(outA).isEqualTo(outB);
        assertThat(outA).contains("{\\\"alpha\\\":2,\\\"mid\\\":3,\\\"zeta\\\":1}");
    }

    @Test
    void serializedToolsListIsByteStableWithDeterministicEntryOrder() throws Exception {
        byte[] first = McpServerMain.serializedToolsList(McpEntrypointFixture.gateway());
        byte[] second = McpServerMain.serializedToolsList(McpEntrypointFixture.gateway());

        assertThat(second).isEqualTo(first);
        JsonNode tools = McpEntrypointFixture.JSON.readTree(first).path("tools");
        assertThat(tools.isArray()).isTrue();
        List<String> fieldOrder = new ArrayList<>();
        tools.get(0).fieldNames().forEachRemaining(fieldOrder::add);
        assertThat(fieldOrder).containsExactly("name", "description", "inputSchema");
    }

    // ---- PC-1: oversize truncation wrapper ----

    private static Map<String, Object> oversizePayload(boolean reversedDetails) {
        Map<String, Object> details = new HashMap<>();
        if (reversedDetails) {
            details.put("zPlugin", "sql-schema");
            details.put("mode", "strict");
            details.put("aCount", 3);
        } else {
            details.put("aCount", 3);
            details.put("mode", "strict");
            details.put("zPlugin", "sql-schema");
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("generation", "g1");
        payload.put("details", details);
        payload.put("result", "x".repeat(4_000)); // forces map-entry truncation at maxResponseSize 1300
        return payload;
    }

    @Test
    void truncatedResponsePreviewEmitsCanonicalOrderAndIsByteIdenticalAcrossInsertionOrders() throws Exception {
        McpToolGateway a = new McpToolGateway();
        a.register(probeDescriptor(1_300), input -> oversizePayload(false));
        McpToolGateway b = new McpToolGateway();
        b.register(probeDescriptor(1_300), input -> oversizePayload(true));

        McpEntrypointFixture.Invocation invA =
                McpEntrypointFixture.invoke(a, McpEntrypointFixture.frame(CALL_PROBE));
        McpEntrypointFixture.Invocation invB =
                McpEntrypointFixture.invoke(b, McpEntrypointFixture.frame(CALL_PROBE));

        assertThat(invA.exitCode()).isZero();
        // The wrapper is a record serialized natively by Jackson: its inner text must carry the
        // canonicalized (sorted) details map even though pass-0 cannot recurse into the record.
        JsonNode response = McpEntrypointFixture.responses(invA.stdout()).get(0);
        String text = response.path("result").path("content").get(0).path("text").textValue();
        assertThat(text).contains("\"truncated\":true");
        assertThat(text).contains("\"details\":{\"aCount\":3,\"mode\":\"strict\",\"zPlugin\":\"sql-schema\"}");
        assertThat(text).doesNotContain("\"result\":\"xxxx"); // the oversize entry was dropped

        // PC-7: survivor selection + bytes identical regardless of source-map insertion order.
        assertThat(invB.stdout()).isEqualTo(invA.stdout());
    }

    @Test
    void truncationFollowUpHintParametersEmitSortedKeys() throws Exception {
        // A truncated tool gets the deterministic ADJUST_BOUNDS hint whose parameters were a
        // 2-key Map.of (per-JVM order) — D8 fixes the record constructor to canonical sorted order.
        McpToolGateway gateway = new McpToolGateway();
        gateway.register(new PluginToolDescriptor("search_artifacts", "Feature 188 probe", "", "",
                        1_200, "FAST", List.of(), List.of("mcp-entrypoint"), "SUPPORTED", ""),
                input -> List.of("a", "b", "x".repeat(2_500), "d"));
        String call = "{\"jsonrpc\":\"2.0\",\"id\":\"r1\",\"method\":\"tools/call\","
                + "\"params\":{\"name\":\"search_artifacts\",\"arguments\":{}}}";

        McpEntrypointFixture.Invocation invocation =
                McpEntrypointFixture.invoke(gateway, McpEntrypointFixture.frame(call));

        JsonNode response = McpEntrypointFixture.responses(invocation.stdout()).get(0);
        String text = response.path("result").path("content").get(0).path("text").textValue();
        // String order: "maxResults" < "max_results" ('R' 0x52 < '_' 0x5F).
        assertThat(text).contains("\"suggestedParameters\":{\"maxResults\":1,\"max_results\":1}");
    }

    @Test
    void lineTransportFramesAreEquallyDeterministic() {
        McpToolGateway gateway = new McpToolGateway();
        gateway.register(probeDescriptor(65_536), input -> Map.of("beta", 2, "alpha", 1));

        McpEntrypointFixture.Invocation invocation =
                McpEntrypointFixture.invoke(gateway, McpEntrypointFixture.line(CALL_PROBE));

        assertThat(invocation.stdout())
                .contains("{\"jsonrpc\":\"2.0\",\"id\":\"r1\",\"result\":{\"content\":[{\"type\":\"text\",\"text\":\"")
                .contains("{\\\"alpha\\\":1,\\\"beta\\\":2}");
        assertThat(invocation.stdout().getBytes(StandardCharsets.UTF_8)[invocation.stdout()
                .getBytes(StandardCharsets.UTF_8).length - 1]).isEqualTo((byte) '\n');
    }
}
