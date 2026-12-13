package io.effective.retrieval.mcp.trace;

import java.util.Collection;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * Computes an {@link ArgumentShape} from a call's arguments (FR-002a, FR-002d).
 *
 * <p>Records declared top-level parameter names and their value kinds. Nested object keys are
 * counted and discarded; undeclared top-level keys are counted and discarded. Neither is ever
 * written by name, because both are caller-controlled text that can carry paths and identifiers —
 * the case SC-007 plants explicitly.
 *
 * <p>Every walk is bounded (depth, breadth, total nodes) and a bound that fires sets
 * {@code truncated}. The walk terminates within its bound on any input the transport accepts, so it
 * cannot stall or exhaust memory on a payload {@link CallTraceRecorder} could not degrade (FR-002d).
 */
public final class ArgumentShaper {

    static final int MAX_DEPTH = 8;
    static final int MAX_BREADTH = 128;
    static final int MAX_NODES = 4096;

    /**
     * Per-value ceiling shared with {@link ArgumentDigest}. A string longer than this is bounded on
     * the digest path and sets {@code truncated} here -- at ANY depth, not only at the top level,
     * so the entry always says when a bound fired (FR-002a, FR-002d).
     */
    static final int MAX_VALUE_CHARS = 8192;

    private final DeclaredParameters declared;

    public ArgumentShaper(DeclaredParameters declared) {
        this.declared = declared;
    }

    public ArgumentShape shape(String tool, Map<String, Object> arguments) {
        if (arguments == null || arguments.isEmpty()) {
            return ArgumentShape.empty();
        }
        Set<String> declaredNames = declared.of(tool);
        Map<String, String> params = new TreeMap<>();
        int unknown = 0;
        Counter counter = new Counter();

        int seen = 0;
        for (Map.Entry<String, Object> entry : new TreeMap<>(arguments).entrySet()) {
            if (seen++ >= MAX_BREADTH) {
                counter.truncated = true;
                break;
            }
            if (declaredNames.contains(entry.getKey())) {
                params.put(entry.getKey(), kindOf(entry.getValue()));
            } else {
                unknown++;
            }
            if (entry.getValue() instanceof String text && text.length() > MAX_VALUE_CHARS) {
                counter.truncated = true;
            }
            countNested(entry.getValue(), 1, counter);
        }
        return new ArgumentShape(params, counter.nestedKeys, unknown, counter.truncated);
    }

    /** Value kind, never the value itself. */
    private static String kindOf(Object value) {
        if (value == null) {
            return "null";
        }
        if (value instanceof String) {
            return "string";
        }
        if (value instanceof Boolean) {
            return "boolean";
        }
        if (value instanceof Number) {
            return "number";
        }
        if (value instanceof Collection<?>) {
            return "array";
        }
        if (value instanceof Map<?, ?>) {
            return "object";
        }
        return "string";
    }

    /** Counts nested keys without recording any of them. Bounded on depth, breadth and total nodes. */
    private static void countNested(Object value, int depth, Counter counter) {
        if (value == null || counter.nodes >= MAX_NODES) {
            if (counter.nodes >= MAX_NODES) {
                counter.truncated = true;
            }
            return;
        }
        if (depth > MAX_DEPTH) {
            counter.truncated = true;
            return;
        }
        if (value instanceof String text) {
            if (text.length() > MAX_VALUE_CHARS) {
                counter.truncated = true;
            }
            return;
        }
        if (value instanceof Map<?, ?> map) {
            int seen = 0;
            for (Map.Entry<?, ?> e : map.entrySet()) {
                if (seen++ >= MAX_BREADTH) {
                    counter.truncated = true;
                    return;
                }
                counter.nodes++;
                counter.nestedKeys++;
                if (counter.nodes >= MAX_NODES) {
                    counter.truncated = true;
                    return;
                }
                countNested(e.getValue(), depth + 1, counter);
            }
        } else if (value instanceof Collection<?> collection) {
            int seen = 0;
            for (Object item : collection) {
                if (seen++ >= MAX_BREADTH) {
                    counter.truncated = true;
                    return;
                }
                counter.nodes++;
                if (counter.nodes >= MAX_NODES) {
                    counter.truncated = true;
                    return;
                }
                countNested(item, depth + 1, counter);
            }
        }
    }

    private static final class Counter {
        int nestedKeys;
        int nodes;
        boolean truncated;
    }
}
