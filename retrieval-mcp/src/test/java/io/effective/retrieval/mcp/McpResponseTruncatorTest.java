package io.effective.retrieval.mcp;

import io.effective.retrieval.core.api.model.PluginToolDescriptor;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class McpResponseTruncatorTest {
    private final McpResponseTruncator truncator = new McpResponseTruncator(new McpResponseSizer());

    @Test
    void truncatesOrderedCollectionsWithoutReorderingItems() {
        PluginToolDescriptor descriptor = descriptor("impact", 1_200);

        Object result = truncator.enforce(descriptor, List.of("first", "second", "x".repeat(2_000), "fourth"));

        McpBoundedToolResponse response = (McpBoundedToolResponse) result;
        assertThat(response.result()).isEqualTo(List.of("first", "second"));
        assertThat(response.truncation().droppedResults()).isEqualTo(2);
        assertThat(response.summary()).isEqualTo("MCP tool impact response was truncated; 2 result item(s) were omitted.");
    }

    @Test
    void firstItemTooLargeReturnsMetadataOnlyCollectionResponse() {
        PluginToolDescriptor descriptor = descriptor("impact", 1_200);

        Object result = truncator.enforce(descriptor, List.of("x".repeat(2_000), "second"));

        McpBoundedToolResponse response = (McpBoundedToolResponse) result;
        assertThat(response.result()).isEqualTo(List.of());
        assertThat(response.truncation().reason()).isEqualTo("first_item_too_large");
        assertThat(response.truncation().droppedResults()).isEqualTo(2);
        assertThat(response.diagnostics().get(0).message())
                .isEqualTo("MCP tool response exceeded its declared bound; the first item could not fit.");
    }

    @Test
    void keepsMultibyteStringPreviewUtf8Safe() {
        PluginToolDescriptor descriptor = descriptor("java.search", 1_200);

        String original = "alpha-%s-omega".formatted("🙂".repeat(1000));
        assertThat(io.effective.retrieval.core.runtime.output.ResponseJson.toJson(original)
                .getBytes(java.nio.charset.StandardCharsets.UTF_8).length).isGreaterThan(1_200);
        Object result = truncator.enforce(descriptor, original);

        McpBoundedToolResponse response = (McpBoundedToolResponse) result;
        assertThat(response.result().toString()).contains("🙂");
        assertThat(response.result().toString()).doesNotContain("\uFFFD");
        assertThat(response.truncation().sizeUnit()).isEqualTo("estimated_utf8_bytes");
        assertThat(response.truncation().returnedSize()).isLessThanOrEqualTo(1_200);
    }

    @Test
    void fallsBackToSafeStringPreviewWhenStructuredSerializationFails() {
        PluginToolDescriptor descriptor = descriptor("java.search", 1_200);
        SelfReferencingPayload payload = new SelfReferencingPayload("payload-" + "x".repeat(3_000));

        McpResponseSizer.SizeEstimate estimate = new McpResponseSizer().estimate(payload);
        Object result = truncator.enforce(descriptor, payload);

        assertThat(estimate).isEqualTo(new McpResponseSizer.SizeEstimate(3_008, true));
        McpBoundedToolResponse response = (McpBoundedToolResponse) result;
        assertThat(response.result().toString()).startsWith("payload-");
        assertThat(response.diagnostics().get(0).details())
                .containsEntry("component", "mcp.gateway")
                .containsEntry("serializationFallback", true);
    }

    @Test
    void generatesDeterministicFollowUpHint() {
        PluginToolDescriptor descriptor = descriptor("search_artifacts", 1_200);

        Object result = truncator.enforce(descriptor, List.of("a", "b", "x".repeat(2_000), "d"));

        McpBoundedToolResponse response = (McpBoundedToolResponse) result;
        assertThat(response.followUpHints()).containsExactly(new McpFollowUpHint(
                "ADJUST_BOUNDS",
                "search_artifacts",
                Map.of("max_results", 1, "maxResults", 1),
                "Retry with fewer results or narrower filters before requesting more detail.",
                "fh_mcp_response_truncated"
        ));
    }

    @Test
    void preservesEnvelopeLikeMetadataWhenItFits() {
        PluginToolDescriptor descriptor = descriptor("impact", 1_300);
        Map<String, Object> envelope = new LinkedHashMap<>();
        envelope.put("generation", Map.of("freshness", "CURRENT"));
        envelope.put("diagnostics", List.of(Map.of("code", "impact.cycle_detected")));
        envelope.put("result", List.of("x".repeat(3_000), "small"));

        Object result = truncator.enforce(descriptor, envelope);

        McpBoundedToolResponse response = (McpBoundedToolResponse) result;
        assertThat(response.result()).isInstanceOf(Map.class);
        @SuppressWarnings("unchecked")
        Map<Object, Object> preview = (Map<Object, Object>) response.result();
        assertThat(preview)
                .containsEntry("generation", Map.of("freshness", "CURRENT"))
                .containsEntry("diagnostics", List.of(Map.of("code", "impact.cycle_detected")));
        assertThat(preview).doesNotContainKey("result");
    }

    @Test
    void repeatedTruncationOfSameInputIsDeterministic() {
        PluginToolDescriptor descriptor = descriptor("impact", 1_200);
        List<String> values = List.of("first", "second", "x".repeat(2_000), "fourth");

        Object first = truncator.enforce(descriptor, values);
        Object second = truncator.enforce(descriptor, values);

        assertThat(second).isEqualTo(first);
    }

    @Test
    void concurrentTruncationIsDeterministicAndStateless() {
        PluginToolDescriptor descriptor = descriptor("impact", 1_200);
        List<String> values = List.of("first", "second", "x".repeat(2_000), "fourth");
        Object expected = truncator.enforce(descriptor, values);

        List<Object> results = IntStream.range(0, 20)
                .parallel()
                .mapToObj(ignored -> truncator.enforce(descriptor, values))
                .toList();

        assertThat(results).containsOnly(expected);
    }

    @Test
    void alreadyTruncatedResponseIsIdempotent() {
        McpBoundedToolResponse existing = McpBoundedToolResponse.truncated(
                List.of(),
                "existing",
                new McpTruncationMetadata(10, 20, 10, "estimated_utf8_bytes", "response_too_large", 1),
                List.of(new McpGatewayDiagnostic("retrieval.response_truncated", "WARN", "existing",
                        "impact", "retry", Map.of("component", "mcp.gateway"))),
                List.of(new McpFollowUpHint("ADJUST_BOUNDS", "impact", Map.of("max_results", 1),
                        "retry", "fh_existing")));

        Object result = truncator.enforce(descriptor("impact", 10), existing);

        assertThat(result).isSameAs(existing);
    }

    @Test
    void singleItemCollectionExceedingBudgetReportsFirstItemTooLarge() {
        PluginToolDescriptor descriptor = descriptor("search_artifacts", 65_536);
        List<String> value = List.of("x".repeat(70_000));

        Object result = truncator.enforce(descriptor, value);

        McpBoundedToolResponse response = (McpBoundedToolResponse) result;
        assertThat(response.result()).isEqualTo(List.of());
        assertThat(response.truncation().reason()).isEqualTo("first_item_too_large");
        assertThat(response.truncation().droppedResults()).isEqualTo(1);
    }

    @Test
    void truncatorBinarySearchBoundsKeptToLogN() {
        PluginToolDescriptor descriptor = descriptor("search_artifacts", 65_536);
        List<String> values = IntStream.range(0, 10_000)
                .mapToObj(i -> "item-" + String.format("%04d", i) + "-" + "x".repeat(190))
                .toList();

        AtomicInteger estimateCallCount = new AtomicInteger();
        McpResponseSizer countingSizer = new McpResponseSizer(new com.fasterxml.jackson.databind.ObjectMapper()) {
            @Override
            public SizeEstimate estimate(Object value) {
                estimateCallCount.incrementAndGet();
                return super.estimate(value);
            }

            @Override
            public SizeEstimate estimate(Object value, int maxBytes) {
                estimateCallCount.incrementAndGet();
                return super.estimate(value, maxBytes);
            }
        };
        McpResponseTruncator countingTruncator = new McpResponseTruncator(countingSizer);

        Object result = countingTruncator.enforce(descriptor, values);

        assertThat(result).isInstanceOf(McpBoundedToolResponse.class);
        assertThat(estimateCallCount.get())
                .as("binary-search bound: estimate calls must be << 10_000")
                .isLessThan(1_000);
    }

    @Test
    void payloadAtExactlyMaxResponseSizePassesThroughUntruncated() {
        // Per spec Edge Cases (inclusive maximum): a response that exactly equals the
        // declared maximum size must NOT trigger truncation.
        PluginToolDescriptor descriptor = descriptor("search_artifacts", 500);
        // Build a Map whose JSON serialization is exactly 500 bytes. Compose iteratively
        // so the test is robust to small ObjectMapper rendering differences.
        com.fasterxml.jackson.databind.ObjectMapper mapper = new com.fasterxml.jackson.databind.ObjectMapper();
        java.util.Map<String, Object> value = new java.util.LinkedHashMap<>();
        value.put("k", "");
        try {
            int currentBytes = mapper.writeValueAsBytes(value).length;
            int padding = 500 - currentBytes;
            value.put("k", "x".repeat(Math.max(0, padding)));
            int finalBytes = mapper.writeValueAsBytes(value).length;
            assertThat(finalBytes).as("fixture payload should serialize to exactly 500 bytes").isEqualTo(500);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }

        Object result = truncator.enforce(descriptor, value);

        // The truncator's enforce() returns the original Map unchanged when bytes <= max.
        assertThat(result).as("payload at exactly the max byte boundary must NOT be truncated").isSameAs(value);
    }

    @Test
    void payloadJustOverBudgetIsTruncatedWithMetadata() {
        // Per spec Edge Cases (over-budget by a small amount): a response that exceeds the max
        // must be truncated and the truncation metadata must be populated (originalSize,
        // returnedSize, maxResponseSize, reason, droppedResults). The reason field is a stable
        // diagnostic identifier (either "response_too_large" or "first_item_too_large" depending
        // on whether ANY item fits within the budget).
        // Budget must be large enough that the truncation envelope overhead fits plus
        // at least one preserved item; otherwise reason==first_item_too_large fires instead
        // of response_too_large. The truncated envelope overhead (truncation metadata,
        // diagnostics, summary, follow-up hints) is approximately 800-1000 bytes.
        PluginToolDescriptor descriptor = descriptor("search_artifacts", 2_000);
        // Use enough items × bytes-per-item so the unwrapped list exceeds 2000 bytes
        // (forcing truncation) but each individual item is much smaller (so the binary
        // search settles on response_too_large).
        List<String> values = IntStream.range(0, 100)
                .mapToObj(i -> "item-" + String.format("%03d", i) + "-payload-content")
                .toList();

        Object result = truncator.enforce(descriptor, values);

        assertThat(result).isInstanceOf(McpBoundedToolResponse.class);
        McpBoundedToolResponse response = (McpBoundedToolResponse) result;
        assertThat(response.truncation().reason())
                .as("over-budget payload with fitting items must be tagged response_too_large")
                .isEqualTo("response_too_large");
        assertThat(response.truncation().droppedResults())
                .as("some items must be reported as dropped")
                .isGreaterThan(0);
        assertThat(response.truncation().maxResponseSize()).isEqualTo(2_000);
        assertThat(response.truncation().measuredOriginalSize())
                .as("measuredOriginalSize metadata must reflect pre-truncation payload size")
                .isGreaterThan(2_000);
        assertThat(response.truncation().returnedSize())
                .as("returnedSize metadata must fit within the budget")
                .isLessThanOrEqualTo(2_000);
    }

    private static PluginToolDescriptor descriptor(String name, int maxResponseSize) {
        return new PluginToolDescriptor(name, "desc", "input", "output", maxResponseSize, "FAST",
                List.of(), List.of("mcp-bounded-response"), "SUPPORTED", "");
    }

    private static final class SelfReferencingPayload {
        private final String value;

        private SelfReferencingPayload(String value) {
            this.value = value;
        }

        public SelfReferencingPayload getSelf() {
            return this;
        }

        @Override
        public String toString() {
            return value;
        }
    }
}
