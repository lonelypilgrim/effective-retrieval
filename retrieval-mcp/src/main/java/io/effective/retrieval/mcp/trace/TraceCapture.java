package io.effective.retrieval.mcp.trace;

import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * The capture facade the tool-call path calls into (FR-001).
 *
 * <p>Exists so {@code McpServerMain.callTool} only starts and stops the clock and delegates: no
 * shape, digest, or predicate logic lives in that class. It also owns the one
 * {@link TraceConfigResources} instance the capture side uses, which is the SAME loader the
 * summariser reads (research D12), so capture and summary cannot disagree about which
 * (tool, parameter) pairs bear predicates.
 *
 * <p>Construction is lazy and total: if the committed resources cannot be loaded, capture degrades
 * to shape-and-digest-only rather than failing a tool call (FR-010).
 */
public final class TraceCapture {

    private final ArgumentShaper shaper;
    private final TraceConfigResources resources;

    private TraceCapture(ArgumentShaper shaper, TraceConfigResources resources) {
        this.shaper = shaper;
        this.resources = resources;
    }

    public static TraceCapture create() {
        TraceConfigResources resources;
        try {
            resources = TraceConfigResources.load();
        } catch (Throwable ex) {
            resources = null;
        }
        Set<String> tools = resources == null ? Set.of() : resources.toolClasses().keySet();
        return new TraceCapture(new ArgumentShaper(DeclaredParameters.forTools(tools)), resources);
    }

    public ArgumentShape shape(String tool, Map<String, Object> arguments) {
        return shaper.shape(tool, arguments);
    }

    /**
     * Predicates for the (tool, parameter) pairs the committed mapping names, and only those.
     * Returns {@code null} when this call has no mapped parameter present, so the entry omits the
     * field rather than carrying an empty object.
     */
    public Map<String, PredicateSet> predicates(String tool, Map<String, Object> arguments) {
        if (resources == null || arguments == null || arguments.isEmpty()) {
            return null;
        }
        Set<String> mapped = resources.predicateParametersOf(tool);
        if (mapped.isEmpty()) {
            return null;
        }
        Map<String, PredicateSet> computed = new TreeMap<>();
        for (String parameter : mapped) {
            Object value = arguments.get(parameter);
            if (value != null) {
                computed.put(parameter, DerivedPredicates.of(value));
            }
        }
        return computed.isEmpty() ? null : computed;
    }

    /** The shared resources, or {@code null} when they could not be loaded. */
    public TraceConfigResources resources() {
        return resources;
    }
}
