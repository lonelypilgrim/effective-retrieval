package io.effective.retrieval.mcp.trace;

import java.util.Map;
import java.util.TreeMap;

/**
 * The recorded shape of a call's arguments (FR-002a).
 *
 * <p><strong>Declared top-level parameter names only.</strong> Nested object keys are never
 * recorded — they can be caller-controlled paths or identifiers — and an undeclared top-level key
 * is counted, never named, for the same reason. That is what makes SC-007 hold when a fixture
 * plants an identifier as a key rather than as a value.
 *
 * @param params            declared top-level parameter name to value kind
 * @param nestedKeysElided  how many nested keys were seen and not recorded
 * @param unknownTopLevelKeys how many top-level keys the tool does not declare
 * @param truncated         whether a depth, breadth, or size bound cut the walk
 */
public record ArgumentShape(
        Map<String, String> params,
        int nestedKeysElided,
        int unknownTopLevelKeys,
        boolean truncated
) {
    public ArgumentShape {
        // unmodifiableMap over a TreeMap, NOT Map.copyOf -- see TraceEntry: copyOf would discard
        // this sort and make the record's key order vary per JVM run.
        params = params == null
                ? Map.of()
                : java.util.Collections.unmodifiableMap(new TreeMap<>(params));
    }

    public static ArgumentShape empty() {
        return new ArgumentShape(Map.of(), 0, 0, false);
    }

    /**
     * The same shape with {@code truncated} forced on. Used when the DIGEST hit its size ceiling
     * without any shaper cap firing -- a spread of mid-size values can do that -- so the entry
     * still says a bound fired (FR-002d).
     */
    public ArgumentShape withTruncated() {
        return truncated ? this : new ArgumentShape(params, nestedKeysElided, unknownTopLevelKeys, true);
    }
}
