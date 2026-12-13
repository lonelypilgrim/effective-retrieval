package io.effective.retrieval.mcp;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.core.runtime.output.CompactJsonSizer;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

public class McpResponseSizer {
    public static final String SIZE_UNIT = "estimated_utf8_bytes";

    private final ObjectMapper objectMapper;

    public McpResponseSizer() {
        this(new ObjectMapper());
    }

    McpResponseSizer(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper == null ? new ObjectMapper() : objectMapper;
    }

    /**
     * Counts UTF8 of the compact content String, saturating only above the public integer range.
     * Preserved for backward compatibility.
     */
    public SizeEstimate estimate(Object value) {
        try {
            return new SizeEstimate(CompactJsonSizer.measure(value, Integer.MAX_VALUE, objectMapper).bytes(), false);
        } catch (IOException | IllegalArgumentException ex) {
            return new SizeEstimate(String.valueOf(value).getBytes(StandardCharsets.UTF_8).length, true);
        }
    }

    /**
     * Counts UTF8 of the compact content String, short-circuiting as soon as the running byte
     * count exceeds {@code maxBytes}. When the limit is exceeded, the returned estimate carries
     * {@code exceededLimit() == true} and {@code bytes()} is an approximate count (may be slightly
     * above {@code maxBytes}).
     *
     * @param value    the object to serialize for size estimation
     * @param maxBytes the byte budget to short-circuit at
     * @return a {@link SizeEstimate} with exact bytes when under budget, or exceeded flag when over
     */
    public SizeEstimate estimate(Object value, int maxBytes) {
        try {
            var measured = CompactJsonSizer.measure(value, maxBytes, objectMapper);
            return new SizeEstimate(measured.bytes(), false, measured.exceededLimit());
        } catch (IOException | IllegalArgumentException ex) {
            int fallback = String.valueOf(value).getBytes(StandardCharsets.UTF_8).length;
            return new SizeEstimate(fallback, true, fallback > maxBytes);
        }
    }

    /**
     * Returns the estimated UTF-8 byte length without a budget limit.
     * Preserved for backward compatibility.
     */
    public int estimateUtf8Bytes(Object value) {
        return estimate(value).bytes();
    }

    /**
     * Returns the estimated UTF-8 byte length, short-circuiting when it exceeds {@code maxBytes}.
     * When the budget is exceeded, the returned value is an approximate count above the limit.
     */
    public int estimateUtf8Bytes(Object value, int maxBytes) {
        return estimate(value, maxBytes).bytes();
    }

    /**
     * Size estimate for a serialized MCP response payload.
     *
     * @param bytes               the estimated byte count (exact if under budget; approximate if over)
     * @param serializationFallback true when JSON serialization failed and a string fallback was used
     * @param exceededLimit       true when the estimate hit the configured byte budget
     */
    public record SizeEstimate(int bytes, boolean serializationFallback, boolean exceededLimit) {
        /**
         * Backward-compatible 2-field constructor. Produces an estimate where {@code exceededLimit}
         * is always {@code false}.
         */
        public SizeEstimate(int bytes, boolean serializationFallback) {
            this(bytes, serializationFallback, false);
        }
    }

}
