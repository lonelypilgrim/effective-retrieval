package io.effective.retrieval.mcp.trace;

import com.fasterxml.jackson.databind.JsonNode;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * THE single loader for the three committed trace resources (research D12).
 *
 * <p>Both the capture path and {@link TraceSummariser} read through this class. A second reader
 * would let capture and summary disagree about a tool's class or a predicate-bearing pair while
 * both still passed, and would let the CLI re-encode the count rules in Java — hollowing out
 * FR-020 without any test noticing.
 */
public final class TraceConfigResources {

    private static final String TOOL_CLASSES = "/mcp/trace/tool-classes.json";
    private static final String PREDICATE_PARAMETERS = "/mcp/trace/predicate-parameters.json";
    private static final String COUNT_RULES = "/mcp/trace/count-rules.json";

    private final Map<String, String> toolClasses;
    private final Map<String, Set<String>> predicateParameters;
    private final List<CountRule> countRules;

    private TraceConfigResources(Map<String, String> toolClasses,
                                 Map<String, Set<String>> predicateParameters,
                                 List<CountRule> countRules) {
        this.toolClasses = Map.copyOf(toolClasses);
        this.predicateParameters = Map.copyOf(predicateParameters);
        this.countRules = List.copyOf(countRules);
    }

    public static TraceConfigResources load() {
        return new TraceConfigResources(readToolClasses(), readPredicateParameters(), readCountRules());
    }

    /** Class of a tool: {@code composite} | {@code hit-list} | {@code fragment} | {@code other}. */
    public String classOf(String tool) {
        return toolClasses.getOrDefault(tool, "other");
    }

    public Map<String, String> toolClasses() {
        return toolClasses;
    }

    /** Predicate-bearing parameters for a tool; empty when the tool has none (FR-016c). */
    public Set<String> predicateParametersOf(String tool) {
        return predicateParameters.getOrDefault(tool, Set.of());
    }

    public Map<String, Set<String>> predicateParameters() {
        return predicateParameters;
    }

    public List<CountRule> countRules() {
        return countRules;
    }

    /** One published count, expressed as data rather than as behaviour code (FR-020). */
    public record CountRule(String name, String blockedItem, String kind) {
    }

    private static Map<String, String> readToolClasses() {
        return parseToolClasses(read(TOOL_CLASSES));
    }

    /** Package-private so the empty-input failure is asserted directly, not by reflection. */
    static Map<String, String> parseToolClasses(JsonNode root) {
        Map<String, String> classes = new TreeMap<>();
        root.fields().forEachRemaining(e -> classes.put(e.getKey(), e.getValue().asText()));
        if (classes.isEmpty()) {
            throw new IllegalStateException(TOOL_CLASSES + " is empty; every registered tool must be classified (FR-016b)");
        }
        return classes;
    }

    private static Map<String, Set<String>> readPredicateParameters() {
        return parsePredicateParameters(read(PREDICATE_PARAMETERS));
    }

    /** Package-private so the empty-mapping failure is asserted directly, not by reflection. */
    static Map<String, Set<String>> parsePredicateParameters(JsonNode root) {
        Map<String, Set<String>> pairs = new LinkedHashMap<>();
        for (JsonNode node : root) {
            String tool = node.path("tool").asText(null);
            String parameter = node.path("parameter").asText(null);
            if (tool == null || parameter == null) {
                throw new IllegalStateException(PREDICATE_PARAMETERS + " entry missing tool or parameter");
            }
            pairs.computeIfAbsent(tool, k -> new TreeSet<>()).add(parameter);
        }
        if (pairs.isEmpty()) {
            // An empty mapping would make count (d) structurally always zero, which satisfies the
            // sabotage suite by never moving. Fail loudly instead (FR-016c).
            throw new IllegalStateException(PREDICATE_PARAMETERS + " is empty; count (d) would be vacuous (FR-016c)");
        }
        Map<String, Set<String>> frozen = new LinkedHashMap<>();
        pairs.forEach((tool, params) -> frozen.put(tool, Set.copyOf(params)));
        return frozen;
    }

    private static List<CountRule> readCountRules() {
        return parseCountRules(read(COUNT_RULES));
    }

    /** Package-private so the empty-rules failure is asserted directly, not by reflection. */
    static List<CountRule> parseCountRules(JsonNode root) {
        List<CountRule> rules = new ArrayList<>();
        for (JsonNode node : root) {
            rules.add(new CountRule(
                    node.path("name").asText(),
                    node.path("blockedItem").asText(),
                    node.path("kind").asText()));
        }
        if (rules.isEmpty()) {
            throw new IllegalStateException(COUNT_RULES + " is empty; FR-021 would be vacuous with nothing published");
        }
        return rules;
    }

    private static JsonNode read(String resource) {
        try (InputStream in = TraceConfigResources.class.getResourceAsStream(resource)) {
            if (in == null) {
                throw new IllegalStateException("missing committed trace resource: " + resource);
            }
            return ResponseJson.mapper().readTree(in);
        } catch (UncheckedIOException | java.io.IOException ex) {
            throw new IllegalStateException("unreadable trace resource: " + resource, ex);
        }
    }
}
