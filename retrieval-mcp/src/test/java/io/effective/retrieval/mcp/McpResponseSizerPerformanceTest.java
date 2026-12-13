package io.effective.retrieval.mcp;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class McpResponseSizerPerformanceTest {
    private final McpResponseSizer sizer = new McpResponseSizer(new ObjectMapper());

    @Test
    void boundedEstimatorShortCircuitsOnLargePayloadWithinTimeBudget() {
        // ~60 MB serialized: 200,000 entries × 300 chars each
        List<String> hugeList = IntStream.range(0, 200_000)
                .mapToObj(i -> "x".repeat(300))
                .collect(Collectors.toList());

        long startNanos = System.nanoTime();
        McpResponseSizer.SizeEstimate estimate = sizer.estimate(hugeList, 256_000);
        long elapsedMillis = (System.nanoTime() - startNanos) / 1_000_000;

        assertThat(estimate.bytes()).isGreaterThan(256_000);
        assertThat(estimate.exceededLimit()).isTrue();
        assertThat(estimate.serializationFallback()).isFalse();
        assertThat(elapsedMillis)
                .as("bounded estimator must short-circuit within 250 ms")
                .isLessThan(250);
    }

    @Test
    void boundedEstimatorReportsExactBytesWhenUnderLimit() throws Exception {
        List<String> smallList = List.of("hello", "world");

        McpResponseSizer.SizeEstimate estimate = sizer.estimate(smallList, 1_000_000);

        byte[] expectedBytes = new ObjectMapper().writeValueAsBytes(smallList);
        assertThat(estimate.bytes()).isEqualTo(expectedBytes.length);
        assertThat(estimate.exceededLimit()).isFalse();
    }

    @Test
    void unboundedEstimateOverloadPreservedForBackwardCompat() throws Exception {
        List<String> smallList = List.of("hello", "world");

        McpResponseSizer.SizeEstimate unbounded = sizer.estimate(smallList);
        McpResponseSizer.SizeEstimate bounded = sizer.estimate(smallList, Integer.MAX_VALUE);

        assertThat(unbounded.bytes()).isEqualTo(bounded.bytes());
        assertThat(unbounded.serializationFallback()).isEqualTo(bounded.serializationFallback());
    }
}
