package io.effective.retrieval.core.runtime.trace;

import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.core.runtime.trace.fixtures.TraceFixtures;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 169 (T035, FR-018/SC-004) — repeated identical invocations of BOTH tools on a fixed index are
 * byte-identical. The assertion compares the SERIALIZED projected payload (the bytes an agent actually
 * receives over MCP/CLI), not a record {@code toString()}: the payload is a {@code LinkedHashMap} whose
 * key/element order is the contract surface, so byte-equality of the serialized payload proves stable
 * id-tiebroken ordering end to end.
 */
class TraceDeterminismTest {

    @TempDir
    Path projectRoot;

    /** A deterministic, order-sensitive serialization of a nested payload (maps keep insertion order). */
    private static String serialize(Object value) {
        StringBuilder sb = new StringBuilder();
        write(sb, value);
        return sb.toString();
    }

    @SuppressWarnings("unchecked")
    private static void write(StringBuilder sb, Object value) {
        if (value instanceof java.util.Map<?, ?> map) {
            sb.append('{');
            boolean first = true;
            for (var entry : ((java.util.Map<String, Object>) map).entrySet()) {
                if (!first) {
                    sb.append(',');
                }
                first = false;
                sb.append('"').append(entry.getKey()).append("\":");
                write(sb, entry.getValue());
            }
            sb.append('}');
        } else if (value instanceof List<?> list) {
            sb.append('[');
            for (int i = 0; i < list.size(); i++) {
                if (i > 0) {
                    sb.append(',');
                }
                write(sb, list.get(i));
            }
            sb.append(']');
        } else {
            sb.append(String.valueOf(value));
        }
    }

    @Test
    void entrypointTracePayloadIsByteIdenticalAcrossRepeatedInvocations() {
        RetrievalService service = TraceServiceTestSupport.indexed(projectRoot,
                TraceFixtures.springMyBatisUsers());

        List<String> serials = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            EntrypointTraceResult result = service.traceFromEntrypoint("/users/{id}", null,
                    RetrievalControls.defaults(), null);
            serials.add(serialize(TraceProjection.entrypoint(result)));
        }
        assertThat(serials.get(1)).isEqualTo(serials.get(0));
        assertThat(serials.get(2)).isEqualTo(serials.get(0));
    }

    @Test
    void tableTracePayloadIsByteIdenticalAcrossRepeatedInvocations() {
        RetrievalService service = TraceServiceTestSupport.indexed(projectRoot,
                TraceFixtures.myBatisJpaCombined());

        List<String> serials = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            TableTraceResult result = service.traceFromTable("orders", RetrievalControls.defaults(), null);
            serials.add(serialize(TraceProjection.table(result)));
        }
        assertThat(serials.get(1)).isEqualTo(serials.get(0));
        assertThat(serials.get(2)).isEqualTo(serials.get(0));
    }
}
