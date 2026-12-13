package io.effective.retrieval.core.runtime.context;

import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.databind.JsonSerializer;
import com.fasterxml.jackson.databind.SerializerProvider;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import java.io.IOException;
import java.util.List;
import java.util.Map;

/**
 * Feature 498 (FR-003) — serializes a free-form ({@code Object} / {@code Map}) packet component through
 * {@link ResponseJson#compact}, so it gets the same pass 0 / Rule 3 / Rule 1 a top-level tool payload gets.
 * Without it Rule 1 stops at the record boundary: {@code ResponseJson} walks maps and lists, never record
 * components, so a map nested in a record kept its nulls and empties.
 *
 * <p><b>Emptiness is decided here, unconditionally.</b> With a custom serializer Jackson asks THIS
 * serializer whether a {@code NON_EMPTY} property is empty, and the default answers only for null — so a
 * map that compacts to {@code {}} would otherwise still cost {@code "key":{}}.
 */
public final class CompactValueSerializer extends JsonSerializer<Object> {

    @Override
    public void serialize(Object value, JsonGenerator gen, SerializerProvider provider) throws IOException {
        provider.defaultSerializeValue(ResponseJson.compact(value), gen);
    }

    @Override
    public boolean isEmpty(SerializerProvider provider, Object value) {
        if (value == null) {
            return true;
        }
        Object compacted = ResponseJson.compact(value);
        return compacted == null
                || (compacted instanceof Map<?, ?> m && m.isEmpty())
                || (compacted instanceof List<?> l && l.isEmpty())
                || (compacted instanceof CharSequence s && s.isEmpty());
    }
}
