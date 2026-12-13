package io.effective.retrieval.core.runtime.output;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.databind.JsonSerializer;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializerProvider;
import com.fasterxml.jackson.databind.module.SimpleModule;
import java.io.IOException;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class CompactJsonSizerTest {
    @ParameterizedTest
    @ValueSource(ints = {0, 1, 31, 8191, 8192, 8193, 262144, Integer.MAX_VALUE})
    void exactStringEncodingAndOvershootHoldAtEveryBudget(int budget) throws Exception {
        Map<String, Object> payload = Map.of("text", "界😀\"\\\n".repeat(20_000) + "\uD800");
        int exact = bytes(ResponseJson.toJson(payload));
        var measured = CompactJsonSizer.measure(payload, budget);
        assertThat(measured.exceededLimit()).isEqualTo(exact > budget);
        if (exact <= budget) assertThat(measured.bytes()).isEqualTo(exact);
        else assertThat((long) measured.bytes()).isBetween((long) budget + 1, (long) budget + CompactJsonSizer.MAX_BUFFER_BYTES);
    }

    @Test
    void closingFlushesSmallPayloadAndTrailingUnpairedSurrogate() throws Exception {
        Map<String, Object> value = Map.of("text", "end\uD800");
        int exact = bytes(ResponseJson.toJson(value));
        assertThat(exact).isEqualTo(15);
        assertThat(CompactJsonSizer.measure(value, exact)).isEqualTo(new CompactJsonSizer.Measurement(exact, false));
        assertThat(CompactJsonSizer.measure(value, exact - 1).exceededLimit()).isTrue();
    }

    @Test
    void mapperWithAutoCloseAndFlushDisabledStillFlushesOnOwnedWriterClose() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        mapper.getFactory().disable(JsonGenerator.Feature.AUTO_CLOSE_TARGET);
        mapper.disable(com.fasterxml.jackson.databind.SerializationFeature.FLUSH_AFTER_WRITE_VALUE);
        Map<String, Object> value = Map.of("text", "😀");
        assertThat(CompactJsonSizer.measure(value, 15, mapper)).isEqualTo(new CompactJsonSizer.Measurement(15, false));
        assertThat(CompactJsonSizer.measure(value, 14, mapper).exceededLimit()).isTrue();
    }

    @Test
    void sharedDefaultsAndEmptyStrippingAreMeasuredWithoutChangingSource() throws Exception {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("field", "😀"); row.put("missing", List.of());
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("rows", java.util.Collections.nCopies(8, row));
        String expected = ResponseJson.toJson(payload);
        assertThat(expected).isEqualTo("{\"rows\":[{},{},{},{},{},{},{},{}],\"rowsDefaults\":{\"field\":\"😀\"}}");
        assertThat(CompactJsonSizer.measure(payload, 1000).bytes()).isEqualTo(bytes(expected));
        assertThat(row).containsEntry("missing", List.of()).containsEntry("field", "😀");
        assertThat(payload.keySet()).containsExactly("rows");
    }

    @Test
    void wrappedBudgetExceptionIsNotASerializationFailure() throws Exception {
        ObjectMapper mapper = mapper(false);
        var measured = CompactJsonSizer.measure(Map.of("wrapped", new Large(false)), 100, mapper);
        assertThat(measured.exceededLimit()).isTrue();
        assertThat(measured.bytes()).isBetween(101, 100 + CompactJsonSizer.MAX_BUFFER_BYTES);
    }

    @Test
    void realPrimaryIOExceptionSurvivesSuppressedBudgetExceptionOnClose() {
        ObjectMapper mapper = mapper(true);
        assertThatThrownBy(() -> CompactJsonSizer.measure(new Large(true), 100, mapper))
                .isInstanceOf(IOException.class).hasMessageContaining("real serializer failure");
    }

    @Test
    void nonBudgetRuntimeCompactionFailurePropagatesForCallerPolicy() {
        Map<String, Object> broken = new java.util.AbstractMap<>() {
            @Override public java.util.Set<Entry<String, Object>> entrySet() { throw new IllegalStateException("compaction failed"); }
        };
        assertThatThrownBy(() -> CompactJsonSizer.measure(broken, 100)).isInstanceOf(IllegalStateException.class)
                .hasMessage("compaction failed");
    }

    @Test
    void serializerRuntimeFailureIsNotAFalseFit() {
        ObjectMapper mapper = new ObjectMapper() {
            @Override public void writeValue(Writer writer, Object value) { throw new IllegalStateException("serializer failed"); }
        };
        assertThatThrownBy(() -> CompactJsonSizer.measure(Map.of("a", 1), 100, mapper))
                .isInstanceOf(IllegalStateException.class).hasMessage("serializer failed");
    }

    @Test
    void swallowedWriteFailureStillReportsTheLatchedStopAndNeverCountsMoreChunks() throws Exception {
        AtomicInteger attempts = new AtomicInteger();
        ObjectMapper mapper = new ObjectMapper() {
            @Override public void writeValue(Writer writer, Object value) throws IOException {
                for (int i = 0; i < 3; i++) {
                    try { attempts.incrementAndGet(); writer.write("x".repeat(20_000)); writer.flush(); }
                    catch (IOException intentionallySwallowed) { }
                }
                try { writer.close(); } catch (IOException intentionallySwallowed) { }
            }
        };
        var measured = CompactJsonSizer.measure(Map.of(), 100, mapper);
        assertThat(attempts.get()).isEqualTo(3);
        assertThat(measured.exceededLimit()).as("a swallowed sentinel cannot become a fit").isTrue();
        assertThat(measured.bytes()).isEqualTo(8192);
    }

    @Test
    void hugeSerializerStopsBeforeItProducesItsRemainingChunks() throws Exception {
        AtomicInteger chunks = new AtomicInteger();
        ObjectMapper mapper = new ObjectMapper() {
            @Override public void writeValue(Writer writer, Object value) throws IOException {
                for (int i = 0; i < 100_000; i++) {
                    chunks.incrementAndGet();
                    writer.write("x".repeat(8192));
                }
            }
        };
        var measured = CompactJsonSizer.measure(Map.of(), 262144, mapper);
        assertThat(measured.exceededLimit()).isTrue();
        assertThat(measured.bytes()).isEqualTo(262144 + 8192);
        assertThat(chunks.get()).isBetween(33, 34);
    }

    @Test
    void fullMeasurementStillFindsErrorsBeyondAnEarlierBoundedStop() throws Exception {
        Map<String, Object> value = new LinkedHashMap<>();
        value.put("first", "x".repeat(100_000)); value.put("last", new Object());
        assertThat(CompactJsonSizer.measure(value, 100).exceededLimit()).isTrue();
        assertThatThrownBy(() -> CompactJsonSizer.measure(value, Integer.MAX_VALUE)).isInstanceOf(IOException.class);
    }

    private static ObjectMapper mapper(boolean fail) {
        ObjectMapper mapper = new ObjectMapper();
        SimpleModule module = new SimpleModule();
        module.addSerializer(Large.class, new JsonSerializer<Large>() {
            @Override public void serialize(Large value, JsonGenerator generator, SerializerProvider provider) throws IOException {
                generator.writeString("x".repeat(fail ? 3000 : 30_000));
                if (fail) throw new IOException("real serializer failure");
            }
        });
        return mapper.registerModule(module);
    }

    private record Large(boolean fail) { }
    private static int bytes(String value) { return value.getBytes(StandardCharsets.UTF_8).length; }
}
