package io.effective.retrieval.mcp.trace;

import com.fasterxml.jackson.databind.JsonNode;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import java.io.InputStream;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * Resolves a tool's <em>declared</em> top-level parameter names from its committed input schema.
 *
 * <p>This is the boundary FR-002a rests on: a key the tool declares may be recorded by name, and a
 * key it does not declare is caller-controlled text that may only be counted. Reading the schema
 * rather than a hand-maintained list means a new parameter cannot drift out of the definition.
 */
public final class DeclaredParameters {

    private static final String SCHEMA_DIR = "/mcp/tools/";
    private final Map<String, Set<String>> byTool = new LinkedHashMap<>();

    private DeclaredParameters() {
    }

    /** Loads declared parameters for each of the given tool names. Unknown schemas resolve empty. */
    public static DeclaredParameters forTools(Iterable<String> toolNames) {
        DeclaredParameters resolved = new DeclaredParameters();
        for (String tool : toolNames) {
            resolved.byTool.put(tool, load(tool));
        }
        return resolved;
    }

    /**
     * Declared parameter names for a tool. An empty set means "no schema found" — every key is then
     * treated as undeclared and therefore counted rather than named, which fails safe for FR-013.
     */
    public Set<String> of(String tool) {
        return byTool.getOrDefault(tool, Set.of());
    }

    public boolean declares(String tool, String parameter) {
        return of(tool).contains(parameter);
    }

    public Set<String> tools() {
        return Collections.unmodifiableSet(byTool.keySet());
    }

    private static Set<String> load(String tool) {
        String resource = SCHEMA_DIR + tool + ".schema.json";
        try (InputStream in = DeclaredParameters.class.getResourceAsStream(resource)) {
            if (in == null) {
                return Set.of();
            }
            JsonNode root = ResponseJson.mapper().readTree(in);
            JsonNode properties = root.path("inputSchema").path("properties");
            if (!properties.isObject()) {
                return Set.of();
            }
            Set<String> names = new TreeSet<>();
            properties.fieldNames().forEachRemaining(names::add);
            return Set.copyOf(names);
        } catch (Exception ex) {
            // Fail safe: an unreadable schema means "declares nothing", so every key is counted
            // rather than named. Never propagate — this runs on the tool-call path (FR-010).
            return Set.of();
        }
    }
}
