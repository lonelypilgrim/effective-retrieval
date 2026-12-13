package io.effective.retrieval.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** read_cached_result: validation order, overrides, unknown keys, blank handle, multi-section include. */
class ReadCachedResultExtraTest {

    private Map<String, Object> payload() {
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("summary", "s");
        p.put("results", List.of("a", "b"));
        p.put("pageInfo", Map.of("total", 2, "returned", 2, "hasMore", false));
        p.put("blob", "x".repeat(40_000));
        return p;
    }

    private String defer(MaddSeamTestSupport s, String tool) throws Exception {
        s.register(tool, 262_144, in -> payload());
        return s.call(tool, Map.of("deliveryPolicy", "defer")).path("resultHandle").asText();
    }

    @Test
    void blankHandleIsInvalidParameters() throws Exception {
        MaddSeamTestSupport s = new MaddSeamTestSupport();
        JsonNode read = s.call("read_cached_result", Map.of("resultHandle", "  "));
        assertThat(read.path("error").asText()).isEqualTo("invalid_parameters");
    }

    @Test
    void unknownDeliveryValueIsRejected() throws Exception {
        MaddSeamTestSupport s = new MaddSeamTestSupport();
        String handle = defer(s, "search_artifacts");
        // An unknown delivery throws IllegalArgumentException → framed as a JSON-RPC error (-32602).
        // Drive it and assert the server emitted a JSON-RPC error, not a success payload.
        String argsJson = "{\"resultHandle\":\"" + handle + "\",\"delivery\":\"weird\"}";
        String bodyTemplate = "{\"jsonrpc\":\"2.0\",\"id\":\"c\",\"method\":\"tools/call\",\"params\":{"
                + "\"name\":\"read_cached_result\",\"arguments\":" + argsJson + "}}";
        McpEntrypointFixture.Invocation inv = McpEntrypointFixture.invoke(
                s.gateway, McpEntrypointFixture.frame(bodyTemplate));
        JsonNode resp = McpEntrypointFixture.responses(inv.stdout()).get(0);
        assertThat(resp.path("error").path("code").asInt()).isEqualTo(-32602);
    }

    @Test
    void unknownKeyIsRejected() throws Exception {
        MaddSeamTestSupport s = new MaddSeamTestSupport();
        String handle = defer(s, "search_artifacts");
        JsonNode read = s.call("read_cached_result", Map.of("resultHandle", handle, "bogusKey", 1));
        assertThat(read.path("error").asText()).isEqualTo("invalid_parameters");
        assertThat(read.path("message").asText()).contains("bogusKey");
    }

    @Test
    void multiSectionIncludeKeepsAllRequestedTopLevelKeys() throws Exception {
        MaddSeamTestSupport s = new MaddSeamTestSupport();
        String handle = defer(s, "search_artifacts");
        JsonNode read = s.call("read_cached_result", Map.of("resultHandle", handle,
                "include", List.of("pageInfo", "summary")));
        assertThat(read.has("pageInfo")).isTrue();
        assertThat(read.has("summary")).isTrue();
        assertThat(read.has("results")).isFalse();
        assertThat(read.has("blob")).isFalse();
    }

    @Test
    void maxResponseSizeOverrideForcesTruncationOnFullRead() throws Exception {
        MaddSeamTestSupport s = new MaddSeamTestSupport();
        String handle = defer(s, "search_artifacts");
        // Origin bound 262144 fits, but a tiny per-read override forces delivered_truncated.
        JsonNode read = s.call("read_cached_result", Map.of("resultHandle", handle,
                "delivery", "full", "maxResponseSize", 500));
        assertThat(read.path("truncated").asBoolean()).isTrue();
    }

    @Test
    void validationOrderExpiredBeforeStale() throws Exception {
        // An expired + gen-changed handle resolves expired FIRST (FR-024 order).
        io.effective.retrieval.mcp.madd.MaddConfig config =
                new io.effective.retrieval.mcp.madd.MaddConfig(32_768, 64, 32L * 1024 * 1024, 1_000, 5_000, true);
        MaddSeamTestSupport s = new MaddSeamTestSupport(config);
        String handle = defer(s, "search_artifacts");
        s.artifactGen = "artifacts-2"; // also stale.
        s.clock.set(1_000_000L);       // also expired.
        JsonNode read = s.call("read_cached_result", Map.of("resultHandle", handle));
        assertThat(read.path("status").asText()).isEqualTo("expired"); // expiry checked before gen.
    }
}
