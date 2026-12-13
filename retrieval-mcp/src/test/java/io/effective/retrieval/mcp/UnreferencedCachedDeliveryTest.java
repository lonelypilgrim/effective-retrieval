package io.effective.retrieval.mcp;

import static io.effective.retrieval.mcp.UnreferencedResponseBounderTest.*;
import static io.effective.retrieval.mcp.UnreferencedResponseServedTest.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import io.effective.retrieval.mcp.tools.ReadCachedResultTool;
import java.math.BigInteger;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

class UnreferencedCachedDeliveryTest {
    @ParameterizedTest
    @MethodSource("invalidBounds")
    void invalidNegativeSearchOverrideIsProtocolErrorBeforeTtlRenewal(Object override) throws Exception {
        Cached fixture = cached(page(30, 10, 250));
        long expiry = fixture.seam.cache.peek(fixture.handle).orElseThrow().expiryMillis();
        fixture.seam.clock.addAndGet(1000);
        Map<String, Object> args = new LinkedHashMap<>(Map.of("resultHandle", fixture.handle, "delivery", "full"));
        args.put("maxResponseSize", override);
        JsonNode response = frame(fixture.seam, args);
        assertThat(response.path("error").path("code").asInt()).isEqualTo(-32602);
        assertThat(response.path("error").path("message").asText()).startsWith("find_unreferenced.invalid_read_bound");
        assertThat(fixture.seam.cache.peek(fixture.handle).orElseThrow().expiryMillis()).isEqualTo(expiry);
        assertThat(fixture.calls.get()).isEqualTo(1);
    }
    static Stream<Object> invalidBounds() { return Stream.of(1, 4095, 0.5, 0, -1, 4294967301L,
            BigInteger.ONE.shiftLeft(80), "4096", null); }

    @ParameterizedTest
    @MethodSource("validBounds")
    void integralNumericBoundsProduceCompletePagesAndRespectReaderCap(Number override) throws Exception {
        Cached f = cached(page(200, 10, 250));
        JsonNode out = f.seam.call("read_cached_result", Map.of("resultHandle", f.handle, "maxResponseSize", override));
        assertThat(out.path("status").asText()).isEqualTo("ok");
        assertThat(expanded(out)).isNotEmpty();
        int effective = Math.min(override.intValue(), LIMIT);
        assertThat(out.path("truncation").path("maxResponseSize").asInt()).isEqualTo(effective);
        assertThat(bytes(ResponseJson.toJson(JSON.convertValue(out, Map.class)))).isLessThanOrEqualTo(effective);
    }
    static Stream<Number> validBounds() { return Stream.of(4096, 4096.0, 1e4, 262145, 400000); }

    @ParameterizedTest
    @ValueSource(strings = {"expired", "binding", "artifact", "graph"})
    void existingCacheRejectionsWinOverInvalidBoundWithoutRenewingTtl(String state) throws Exception {
        for (Object override : List.of(1, 0.5)) {
            Cached f = cached(page(30, 10, 250));
            long expiry = f.seam.cache.peek(f.handle).orElseThrow().expiryMillis();
            switch (state) {
                case "expired" -> f.seam.clock.set(expiry + 1);
                case "binding" -> f.seam.binding = "changed";
                case "artifact" -> f.seam.artifactGen = "changed";
                case "graph" -> f.seam.graphGen = "changed";
                default -> throw new AssertionError(state);
            }
            JsonNode out = f.seam.call("read_cached_result", Map.of("resultHandle", f.handle, "maxResponseSize", override));
            assertThat(out.path("status").asText()).isEqualTo(state.equals("expired") ? "expired" : "stale");
            assertThat(f.seam.cache.peek(f.handle).orElseThrow().expiryMillis()).isEqualTo(expiry);
        }
    }

    @ParameterizedTest
    @ValueSource(doubles = {1, 0.5})
    void summaryHasNoHiddenRowCursorWhileExplicitIncludeKeepsExistingOverridePolicy(double override) throws Exception {
        Cached f = cached(page(30, 10, 250));
        byte[] saved = f.seam.cache.peek(f.handle).orElseThrow().compressedBytes().clone();
        JsonNode summary = f.seam.call("read_cached_result", Map.of("resultHandle", f.handle, "delivery", "summary", "maxResponseSize", override));
        for (String field : List.of("results", "resultsDefaults", "nextCursor")) assertThat(summary.has(field)).as(field).isFalse();
        assertThat(summary.path("delivery").path("mode").asText()).isEqualTo("summary");
        assertThat(summary.path("delivery").path("resumable").asBoolean(true)).isFalse();
        assertThat(summary.path("delivery").path("message").asText()).contains("same handle", "standard", "full");
        assertThat(summary.path("omittedCount").asInt()).isEqualTo(10);
        assertThat(summary.path("totalMatched").asInt()).isEqualTo(40);
        JsonNode projection = f.seam.call("read_cached_result", Map.of("resultHandle", f.handle, "include", List.of("nextCursor"), "maxResponseSize", override));
        assertThat(projection).isEqualTo(JSON.valueToTree(Map.of("nextCursor", page(30, 10, 250).get("nextCursor"))));
        JsonNode full = f.seam.call("read_cached_result", Map.of("resultHandle", f.handle));
        assertThat(expanded(full)).hasSize(30);
        assertThat(f.seam.cache.peek(f.handle).orElseThrow().compressedBytes()).containsExactly(saved);
        assertThat(f.calls.get()).isEqualTo(1);
    }

    @Test
    void oversizedSummaryRefusesBeforeOuterGenericTrimmingCanRemoveHonesty() throws Exception {
        Map<String, Object> page = page(30, 10, 250);
        page.put("scopeEcho", Map.of("effectiveLimit", 50, "path", "界".repeat(100000)));
        Cached f = cached(page);
        String text = f.seam.callText("read_cached_result", Map.of("resultHandle", f.handle, "delivery", "summary"));
        JsonNode out = JSON.readTree(text);
        assertRefusal(out, "envelope_too_large");
        assertThat(out.path("caveat").asText()).isEqualTo(io.effective.retrieval.core.runtime.unreferenced.FindUnreferencedReadModel.CAVEAT);
        assertThat(bytes(text)).isLessThanOrEqualTo(LIMIT);
    }

    @ParameterizedTest
    @ValueSource(strings = {"find_unreferenced.invalid", "find_unreferenced.not_indexed"})
    void errorSummaryPreservesOriginalStatusAndAddsNonresumableDisclosure(String status) throws Exception {
        Map<String, Object> page = page(0, 0, 0);
        page.put("status", status);
        page.put("diagnostics", List.of(Map.of("code", status.equals("find_unreferenced.invalid") ? "find_unreferenced.invalid_mode" : status,
                "severity", "WARN", "message", "Correct request or index the project.")));
        Cached f = cached(page);
        JsonNode out = f.seam.call("read_cached_result", Map.of("resultHandle", f.handle, "delivery", "summary"));
        assertThat(out.path("status").asText()).isEqualTo(status);
        assertThat(out.path("delivery").path("mode").asText()).isEqualTo("summary");
        assertThat(out.path("delivery").path("resumable").asBoolean(true)).isFalse();
        assertThat(out.has("results") || out.has("nextCursor")).isFalse();
    }

    @Test
    void nonfiniteDirectHandlerOverrideIsRejectedWithoutNarrowing() throws Exception {
        Cached f = cached(page(30, 10, 250));
        ReadCachedResultTool tool = new ReadCachedResultTool(f.seam.context, new McpResponseTruncator());
        for (double value : new double[] {Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY}) {
            assertThatThrownBy(() -> tool.handle(Map.of("resultHandle", f.handle, "maxResponseSize", value)))
                    .isInstanceOf(IllegalArgumentException.class).hasMessageStartingWith("find_unreferenced.invalid_read_bound");
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"find_unreferenced.invalid", "find_unreferenced.not_indexed"})
    void oversizedErrorSummaryKeepsTheSummaryMarkerWithItsOriginalCode(String status) throws Exception {
        Map<String, Object> source = page(0, 0, 0);
        source.put("status", status);
        String code = status.equals("find_unreferenced.invalid") ? "find_unreferenced.invalid_mode" : status;
        source.put("diagnostics", List.of(Map.of("code", code, "severity", "WARN", "message", "界".repeat(100000))));
        Cached f = cached(source);
        JsonNode out = f.seam.call("read_cached_result", Map.of("resultHandle", f.handle, "delivery", "summary"));
        assertThat(out.path("status").asText()).isEqualTo(status);
        assertThat(out.path("diagnostics").get(0).path("code").asText()).isEqualTo(code);
        assertThat(out.path("delivery").path("mode").asText()).isEqualTo("summary");
        assertThat(out.path("delivery").path("resumable").asBoolean(true)).isFalse();
        assertThat(UnreferencedResponseSchemaTest.matches("read_cached_result", out)).isTrue();
    }

    @Test
    void readerCapIsAppliedOnceBeforePackingEvenWhenOriginDefaultIsLarger() throws Exception {
        Map<String, Object> source = page(200, 10, 250);
        assertThat(bytes(ResponseJson.toJson(source))).isBetween(262145, 400000);
        for (Integer override : new Integer[] {null, 262145, 400000}) {
            Cached f = cached(source, 400000);
            List<Integer> limits = new java.util.ArrayList<>();
            McpResponseTruncator recording = new McpResponseTruncator() {
                @Override public Object enforce(io.effective.retrieval.core.api.model.PluginToolDescriptor descriptor, Object value) {
                    assertThat(descriptor.name()).isEqualTo("find_unreferenced"); limits.add(descriptor.maxResponseSize());
                    return super.enforce(descriptor, value);
                }
            };
            ReadCachedResultTool reader = new ReadCachedResultTool(f.seam.context, recording);
            f.seam.gateway.register(reader.descriptor(), reader::handle);
            Map<String, Object> args = new LinkedHashMap<>(Map.of("resultHandle", f.handle));
            if (override != null) args.put("maxResponseSize", override);
            String content = f.seam.callText("read_cached_result", args);
            JsonNode out = JSON.readTree(content);
            assertThat(limits).containsExactly(262144);
            assertThat(out.path("status").asText()).isEqualTo("ok");
            assertThat(out.path("truncation").path("returnedSize").asInt()).isEqualTo(bytes(content));
            assertThat(out.path("truncation").path("maxResponseSize").asInt()).isEqualTo(262144);
            assertThat(f.calls.get()).isEqualTo(1);
        }
    }

    @Test
    void validReadRenewsTtlAndOtherOriginsKeepTheirOriginalTinyBoundPolicy() throws Exception {
        Cached f = cached(page(30, 10, 250));
        long expiry = f.seam.cache.peek(f.handle).orElseThrow().expiryMillis();
        f.seam.clock.addAndGet(1000);
        f.seam.call("read_cached_result", Map.of("resultHandle", f.handle, "maxResponseSize", 10000));
        assertThat(f.seam.cache.peek(f.handle).orElseThrow().expiryMillis()).isEqualTo(expiry + 1000);
        MaddSeamTestSupport seam = new MaddSeamTestSupport();
        Map<String, Object> canonical = Map.of("value", "x".repeat(3000));
        seam.register("search_source", LIMIT, ignored -> canonical);
        String handle = seam.call("search_source", Map.of("deliveryPolicy", "defer")).path("resultHandle").asText();
        String tiny = seam.callText("read_cached_result", Map.of("resultHandle", handle, "maxResponseSize", 1));
        assertThat(tiny).isEqualTo(ResponseJson.toJson(new McpResponseTruncator().enforce(MaddSeamTestSupport.descriptor("search_source", 1), canonical)));
        assertThat(seam.callText("read_cached_result", Map.of("resultHandle", handle, "maxResponseSize", 0.5)))
                .isEqualTo(ResponseJson.toJson(canonical));
    }

    static Cached cached(Map<String, Object> page) throws Exception {
        return cached(page, LIMIT);
    }
    static Cached cached(Map<String, Object> page, int originBound) throws Exception {
        MaddSeamTestSupport seam = new MaddSeamTestSupport();
        seam.artifactGen = "artifact-gen"; seam.graphGen = "graph-gen";
        AtomicInteger calls = new AtomicInteger();
        seam.register("find_unreferenced", originBound, args -> { calls.incrementAndGet(); return page; });
        JsonNode deferred = seam.call("find_unreferenced", Map.of("mode", "no_incoming", "deliveryPolicy", "defer"));
        assertThat(deferred.path("status").asText()).isEqualTo("deferred");
        return new Cached(seam, deferred.path("resultHandle").asText(), calls);
    }
    static JsonNode frame(MaddSeamTestSupport seam, Map<String, Object> args) throws Exception {
        String body = JSON.writeValueAsString(Map.of("jsonrpc", "2.0", "id", "bounds", "method", "tools/call",
                "params", Map.of("name", "read_cached_result", "arguments", args)));
        var invocation = McpEntrypointFixture.invoke(seam.gateway, McpEntrypointFixture.frame(body));
        return McpEntrypointFixture.responses(invocation.stdout()).getFirst();
    }
    record Cached(MaddSeamTestSupport seam, String handle, AtomicInteger calls) { }
}
