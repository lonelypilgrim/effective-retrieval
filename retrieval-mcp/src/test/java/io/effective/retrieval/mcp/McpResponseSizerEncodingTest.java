package io.effective.retrieval.mcp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.databind.JsonSerializer;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializerProvider;
import com.fasterxml.jackson.databind.module.SimpleModule;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class McpResponseSizerEncodingTest {
    @ParameterizedTest
    @ValueSource(strings = {"ascii", "界", "😀", "\uD800", "\uDC00", "quote\"slash\\line\n"})
    void bothOverloadsCountTheServedStringEncoding(String value) {
        Map<String, Object> payload = Map.of("text", value);
        int expected = bytes(ResponseJson.toJson(payload));
        McpResponseSizer sizer = new McpResponseSizer();
        assertThat(sizer.estimate(payload)).isEqualTo(new McpResponseSizer.SizeEstimate(expected, false));
        for (int budget : List.of(expected, expected + 1)) {
            assertThat(sizer.estimate(payload, budget)).isEqualTo(new McpResponseSizer.SizeEstimate(expected, false, false));
        }
        var under = sizer.estimate(payload, expected - 1);
        assertThat(under.exceededLimit()).isTrue();
        assertThat(under.serializationFallback()).isFalse();
        assertThat(under.bytes()).isBetween(expected, expected - 1 + 8192);
    }

    @ParameterizedTest
    @ValueSource(ints = {1998, 3998, 8190, 16382})
    void pairsAndTrailingLoneSurrogatesAcrossBuffersHaveExactCounts(int prefix) {
        Map<String, Object> payload = Map.of("text", "x".repeat(prefix) + "😀" + "界".repeat(3000) + "\uD800");
        int expected = bytes(ResponseJson.toJson(payload));
        var sizer = new McpResponseSizer();
        assertThat(sizer.estimate(payload).bytes()).isEqualTo(expected);
        assertThat(sizer.estimate(payload, expected)).isEqualTo(new McpResponseSizer.SizeEstimate(expected, false, false));
        assertThat(sizer.estimate(payload, expected - 1).exceededLimit()).isTrue();
    }

    @Test
    void defaultsAndEscapesUseTheSameCompactTreeWithoutMutation() {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("value", "😀\\\"\n");
        row.put("empty", "");
        Map<String, Object> payload = Map.of("rows", java.util.Collections.nCopies(8, row));
        String text = ResponseJson.toJson(payload);
        assertThat(text).contains("rowsDefaults");
        assertThat(new McpResponseSizer().estimate(payload).bytes()).isEqualTo(bytes(text));
        assertThat(row).containsEntry("empty", "").containsEntry("value", "😀\\\"\n");
    }

    @Test
    void genericTruncatorPreservesSupplementaryContentThatActuallyFits() {
        Map<String, Object> payload = Map.of("text", "😀".repeat(6000));
        assertThat(bytes(ResponseJson.toJson(payload))).isLessThan(65_536);
        Object out = new McpResponseTruncator().enforce(MaddSeamTestSupport.descriptor("legacy", 65_536), payload);
        assertThat(out).isSameAs(payload);
    }

    @Test
    void injectedMapperFailureKeepsTheExistingStringFallback() {
        ObjectMapper mapper = new ObjectMapper();
        SimpleModule module = new SimpleModule();
        module.addSerializer(Broken.class, new JsonSerializer<Broken>() {
            @Override public void serialize(Broken value, JsonGenerator generator, SerializerProvider provider) throws IOException {
                throw new IOException("real serializer failure");
            }
        });
        mapper.registerModule(module);
        Broken broken = new Broken();
        McpResponseSizer sizer = new McpResponseSizer(mapper);
        assertThat(sizer.estimate(broken)).isEqualTo(new McpResponseSizer.SizeEstimate(bytes(broken.toString()), true));
        assertThat(sizer.estimate(broken, 1)).isEqualTo(new McpResponseSizer.SizeEstimate(bytes(broken.toString()), true, true));
    }

    @Test
    void unrelatedRuntimeFailureStillPropagatesFromMcpSizing() {
        Map<String, Object> broken = new java.util.AbstractMap<>() {
            @Override public java.util.Set<Entry<String, Object>> entrySet() { throw new IllegalStateException("bad map"); }
        };
        McpResponseSizer sizer = new McpResponseSizer();
        assertThatThrownBy(() -> sizer.estimate(broken)).isInstanceOf(IllegalStateException.class).hasMessage("bad map");
        assertThatThrownBy(() -> sizer.estimate(broken, 100)).isInstanceOf(IllegalStateException.class).hasMessage("bad map");
    }

    static final class Broken { @Override public String toString() { return "fallback😀"; } }
    private static int bytes(String text) { return text.getBytes(StandardCharsets.UTF_8).length; }
}
