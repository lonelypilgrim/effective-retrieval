package io.effective.retrieval.mcp.trace;

import io.effective.retrieval.mcp.madd.CacheMode;
import io.effective.retrieval.mcp.madd.DeferredDeliveryEnvelope;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 370: the two small predicates the capture path depends on and that no other test can
 * falsify.
 *
 * <p>{@code isDeferred} in particular was flagged by the diff gate: the server-level tests only
 * ever see {@code deferred: false} (triggering a real MADD deferral needs an oversized response
 * from a bound index), and the recorder test round-trips a hardcoded {@code true}. So the predicate
 * itself could be wrong about the envelope's shape and every other test would still be green. It is
 * asserted here against an envelope built by {@link DeferredDeliveryEnvelope} itself, so a change
 * to that envelope's key breaks this test rather than silently zeroing the deferral field.
 */
class TraceHookTest {

    @Test
    void aRealDeferredEnvelopeIsRecognised() {
        Map<String, Object> envelope = DeferredDeliveryEnvelope.deferred(
                "handle-1", "snap-1", "search_artifacts", "auto", CacheMode.PAYLOAD_FULL, false,
                new DeferredDeliveryEnvelope.SizeStats(4096, 1024, 2048, 900, true, true, false),
                null);

        assertThat(TraceHook.isDeferred(envelope))
                .as("built by the production envelope factory, so its key cannot drift unnoticed")
                .isTrue();
    }

    @Test
    void anOrdinaryResultIsNotDeferred() {
        assertThat(TraceHook.isDeferred(Map.of("rows", java.util.List.of()))).isFalse();
        assertThat(TraceHook.isDeferred("a string result")).isFalse();
        assertThat(TraceHook.isDeferred(null)).isFalse();
        assertThat(TraceHook.isDeferred(java.util.List.of("a", "b"))).isFalse();
    }

    @Test
    void anEmptyMapIsNotDeferred() {
        assertThat(TraceHook.isDeferred(new LinkedHashMap<String, Object>())).isFalse();
    }

    @Test
    void serializedSizeMeasuresTheCanonicalPayloadInBytes() {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("a", "x");

        long size = TraceHook.serializedSize(payload);

        assertThat(size).isEqualTo("{\"a\":\"x\"}".length());
    }

    @Test
    void serializedSizeReturnsZeroRatherThanThrowingOnAnUnserializablePayload() {
        // The capture path runs after the tool returned; it must never turn a successful call into
        // a failure (FR-010).
        Map<String, Object> cyclic = new LinkedHashMap<>();
        cyclic.put("self", cyclic);

        assertThat(TraceHook.serializedSize(cyclic)).isZero();
    }

    @Test
    void generationIdIsNullWhenThereIsNoStatusOrTheSupplierThrows() {
        assertThat(TraceHook.generationId(null)).isNull();
        assertThat(TraceHook.generationId(() -> null)).isNull();
        assertThat(TraceHook.generationId(() -> {
            throw new IllegalStateException("no binding");
        })).isNull();
    }

    @Test
    void generationIdReportsTheSuppliedGeneration() {
        assertThat(TraceHook.generationId(() -> "gen-7")).isEqualTo("gen-7");
    }

    @Test
    void recordStampsTheEntryWithTheSuppliedGeneration(@org.junit.jupiter.api.io.TempDir java.nio.file.Path dir)
            throws Exception {
        // Feature 442: record carries whatever the generation supplier reports, verbatim.
        var err = new java.io.PrintStream(new java.io.ByteArrayOutputStream(), true,
                java.nio.charset.StandardCharsets.UTF_8);
        CallTraceRecorder recorder = CallTraceRecorder.open(
                new CallTraceConfig(dir, CallTraceConfig.ENABLED_BY_ENV), () -> 1L, err, null);
        TraceHook.record(recorder, true, "get_tool_docs", Map.of(), TraceEntry.OUTCOME_OK, null, 0L, 0L, false,
                () -> "gen-served");

        java.nio.file.Path file;
        try (var files = java.nio.file.Files.list(dir)) {
            file = files.filter(f -> f.toString().endsWith(".jsonl")).findFirst().orElseThrow();
        }
        var lines = java.nio.file.Files.readAllLines(file);
        var entry = io.effective.retrieval.core.runtime.output.ResponseJson.mapper().readTree(lines.get(lines.size() - 1));
        assertThat(entry.path("kind").asText()).isEqualTo(TraceEntry.KIND);
        assertThat(entry.path("generationId").asText()).isEqualTo("gen-served");
    }

    @Test
    void recordIsAStrictNoOpWhenTracingIsFalse() {
        // Passing a null recorder would NPE if the guard were missing or evaluated late.
        TraceHook.record(null, false, "search_source", Map.of("query", "x"),
                TraceEntry.OUTCOME_OK, null, 0L, 0L, false, () -> null);
    }
}
