package io.effective.retrieval.core.runtime.index;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.databind.deser.std.StdDeserializer;
import com.fasterxml.jackson.databind.deser.std.UntypedObjectDeserializer;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Feature 495 (FR-004, plan D2): binds an untyped ({@code Object}) manifest value -- in practice the values of
 * {@code Diagnostic.details}, the only {@code Object}-typed property reachable from {@code IndexingManifest} -- with
 * Jackson's recursive {@code Vanilla} untyped deserializer, then makes every nested map and list unmodifiable.
 * Jackson 2.17's default is the non-recursive {@code UntypedObjectDeserializerNR}; the two bind identical values and
 * types for these inputs (verified at the diff gate; the oracle pins the results), and nesting depth is capped at
 * 1000 by {@code StreamReadConstraints} before either recursion matters. A memoized manifest is shared by every
 * request in the JVM, so nothing reachable from it may be mutable. Insertion order and {@code null}s are kept (so
 * {@code equals} and the serialized bytes are unchanged);
 * the record constructors already copy their own typed collections.
 */
final class FrozenUntypedDeserializer extends StdDeserializer<Object> {

    private static final long serialVersionUID = 1L;

    FrozenUntypedDeserializer() {
        super(Object.class);
    }

    @Override
    public Object deserialize(JsonParser parser, DeserializationContext context) throws IOException {
        return freeze(UntypedObjectDeserializer.Vanilla.std.deserialize(parser, context));
    }

    @Override
    public Object getNullValue(DeserializationContext context) {
        return null;
    }

    static Object freeze(Object value) {
        if (value instanceof Map<?, ?> map) {
            Map<Object, Object> copy = new LinkedHashMap<>(map.size() * 2);
            map.forEach((key, element) -> copy.put(key, freeze(element)));
            return Collections.unmodifiableMap(copy);
        }
        if (value instanceof List<?> list) {
            List<Object> copy = new ArrayList<>(list.size());
            for (Object element : list) {
                copy.add(freeze(element));
            }
            return Collections.unmodifiableList(copy);
        }
        return value;
    }
}
