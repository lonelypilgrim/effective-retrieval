package io.effective.retrieval.mcp.tools;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Feature 269 (D1/D4, FR-001..FR-011): the immutable, insertion-ordered in-memory model of the single
 * routing-catalog resource {@code mcp/tools/catalog.json}. It holds three data sets — the {@code families}
 * map (US1), the {@code workflows} recipes (US2), and the per-tool {@code routing} metadata (US3) — and
 * exposes deterministic, slice-only serializable views that {@link ToolDocsService} dispatches to.
 *
 * <p>Determinism (FR-011): everything is read into {@code LinkedHashMap}/{@code ArrayList} preserving the
 * file's insertion order, and the shared compact serializer ({@code ResponseJson}) preserves
 * {@code LinkedHashMap} order — so two consecutive served payloads are byte-identical without sorting any
 * runtime collection. The data is the source of truth; counts are NOT hard-coded (FR-016). The load-bearing
 * guard tests read these views (and the live registry) to assert the multiset bijection (FR-008), routing
 * completeness (FR-005), and no-dangling-reference (FR-010/FR-010a) invariants.
 *
 * <p>This class adds NO new derived store, NO graph/index behavior, and NO artifact/link contracts — it is a
 * pure documentation/metadata surface read once from a static classpath resource (RC-001/RC-004).
 */
public final class RoutingCatalog {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String RESOURCE = "mcp/tools/catalog.json";

    private static final RoutingCatalog INSTANCE = load();

    /** Ordered family records, each a slice-ready map {id, summary, primary[], secondary[], recommendedNext, nextCallHint}. */
    private final List<Map<String, Object>> families;
    /** Ordered workflow recipes, each {id, title, steps:[{tool, purpose}]}. */
    private final List<Map<String, Object>> workflows;
    /** toolName -> ordered routing record {whenToUse, useInsteadOf[], pairsWith[], avoidWhen, nextCalls[]}. */
    private final Map<String, Map<String, Object>> routing;

    private RoutingCatalog(List<Map<String, Object>> families,
                           List<Map<String, Object>> workflows,
                           Map<String, Map<String, Object>> routing) {
        this.families = families;
        this.workflows = workflows;
        this.routing = routing;
    }

    /** The single loaded instance (the resource is static documentation data baked into the jar). */
    public static RoutingCatalog instance() {
        return INSTANCE;
    }

    @SuppressWarnings("unchecked")
    private static RoutingCatalog load() {
        try (InputStream input = RoutingCatalog.class.getClassLoader().getResourceAsStream(RESOURCE)) {
            if (input == null) {
                // Fail fast (Constitution: startup must fail fast on a missing required resource). A
                // mis-packaged jar must NOT silently serve an empty routing surface — that would defeat the
                // whole feature in production. The build-time bijection guard cannot catch a packaging defect.
                throw new IllegalStateException(
                        "Required routing catalog resource not on the classpath: " + RESOURCE);
            }
            JsonNode root = JSON.readTree(input);
            // convertValue over a LinkedHashMap target preserves the JSON member order (FR-011).
            Map<String, Object> tree = JSON.convertValue(root, LinkedHashMap.class);

            List<Map<String, Object>> fam = asListOfMaps(tree.get("families"));
            List<Map<String, Object>> wf = asListOfMaps(tree.get("workflows"));

            Map<String, Map<String, Object>> rt = new LinkedHashMap<>();
            Object routingNode = tree.get("routing");
            if (routingNode instanceof Map<?, ?> map) {
                for (Map.Entry<?, ?> e : map.entrySet()) {
                    if (e.getValue() instanceof Map<?, ?> record) {
                        rt.put(String.valueOf(e.getKey()), (Map<String, Object>) record);
                    }
                }
            }
            return new RoutingCatalog(fam, wf, rt);
        } catch (IOException ex) {
            throw new IllegalStateException("Failed to load " + RESOURCE + ": " + ex.getMessage(), ex);
        }
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> asListOfMaps(Object node) {
        List<Map<String, Object>> out = new ArrayList<>();
        if (node instanceof List<?> list) {
            for (Object item : list) {
                if (item instanceof Map<?, ?> map) {
                    out.add((Map<String, Object>) map);
                }
            }
        }
        return out;
    }

    // ---- Slice-only serializable views (what get_tool_docs serves) ----

    /** US1: {@code {"families": [...]}} — ONLY the family map; no workflows, routing, or schema keys. */
    public Object catalogView() {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("families", families);
        return view;
    }

    /** US2: {@code {"workflows": [...]}} — ONLY the recipe list. */
    public Object workflowsView() {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("workflows", workflows);
        return view;
    }

    /** True when {@code toolName} has a routing record (used by the per-tool dispatch). */
    public boolean hasRouting(String toolName) {
        return routing.containsKey(toolName);
    }

    /**
     * US3: a single tool's routing record as {@code {toolName, whenToUse, useInsteadOf, pairsWith,
     * avoidWhen, nextCalls}} — ONLY this tool's record, never families/workflows. All five metadata fields
     * are ALWAYS constructed here (empty string/list where N/A; FR-005), so the served Object uniformly
     * carries the complete contract and any NON-empty value is always present on the wire.
     *
     * <p>Wire-shape note (deliberate, pinned by {@code RoutingCatalogReferencesTest}): the shared
     * {@code ResponseJson} compaction strips empty strings/lists from the serialized bytes for EVERY tool on
     * this surface (its documented {@code absent ≡ null ≡ empty} convention). So an empty {@code pairsWith}
     * is omitted from the wire JSON exactly as an empty field is for any other tool — routing is NOT special
     * cased, which keeps it consistent with the rest of the MCP/CLI surface (Principle V). The "present,
     * empty-where-N/A, never absent/null" contract is therefore satisfied at the served-Object level (what an
     * agent decodes as {@code absent ≡ empty}); a routing-specific exception would VIOLATE surface
     * consistency rather than uphold it.
     */
    public Object routingFor(String toolName) {
        Map<String, Object> record = routing.getOrDefault(toolName, Map.of());
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("toolName", toolName);
        view.put("whenToUse", str(record.get("whenToUse")));
        view.put("useInsteadOf", list(record.get("useInsteadOf")));
        view.put("pairsWith", list(record.get("pairsWith")));
        view.put("avoidWhen", str(record.get("avoidWhen")));
        view.put("nextCalls", list(record.get("nextCalls")));
        return view;
    }

    // ---- Derived views for the guard tests ----

    /** Ordered list of the family maps (read-only structural access for guards). */
    public List<Map<String, Object>> families() {
        return families;
    }

    /** Ordered list of the workflow recipe maps (read-only structural access for guards). */
    public List<Map<String, Object>> workflows() {
        return workflows;
    }

    /** The tool names that have a routing record, in file order. */
    public List<String> routingToolNames() {
        return new ArrayList<>(routing.keySet());
    }

    /**
     * FR-008 multiset: every tool name appearing in any family's {@code primary}+{@code secondary} list,
     * WITH multiplicity (duplicates preserved) so the bijection guard can assert each name appears exactly
     * once across the whole flattened multiset.
     */
    public List<String> coveredTools() {
        List<String> covered = new ArrayList<>();
        for (Map<String, Object> family : families) {
            covered.addAll(stringList(family.get("primary")));
            covered.addAll(stringList(family.get("secondary")));
        }
        return covered;
    }

    /**
     * FR-010 list-based references: every tool name referenced by routing lists
     * ({@code useInsteadOf}/{@code pairsWith}/{@code nextCalls}) and by every workflow step {@code tool}.
     */
    public List<String> allReferencedTools() {
        List<String> refs = new ArrayList<>();
        for (Map<String, Object> record : routing.values()) {
            refs.addAll(stringList(record.get("useInsteadOf")));
            refs.addAll(stringList(record.get("pairsWith")));
            refs.addAll(stringList(record.get("nextCalls")));
        }
        for (Map<String, Object> recipe : workflows) {
            for (Object stepObj : list(recipe.get("steps"))) {
                if (stepObj instanceof Map<?, ?> step) {
                    Object tool = step.get("tool");
                    if (tool != null) {
                        refs.add(String.valueOf(tool));
                    }
                }
            }
        }
        return refs;
    }

    /**
     * FR-010a prose: every free-text string across the data — family {@code summary}s, routing
     * {@code whenToUse}/{@code avoidWhen}, and every workflow step {@code purpose} — for the prose
     * tool-token scan.
     */
    public List<String> proseStrings() {
        List<String> prose = new ArrayList<>();
        for (Map<String, Object> family : families) {
            addIfText(prose, family.get("summary"));
            addIfText(prose, family.get("nextCallHint"));
        }
        for (Map<String, Object> record : routing.values()) {
            addIfText(prose, record.get("whenToUse"));
            addIfText(prose, record.get("avoidWhen"));
        }
        for (Map<String, Object> recipe : workflows) {
            for (Object stepObj : list(recipe.get("steps"))) {
                if (stepObj instanceof Map<?, ?> step) {
                    addIfText(prose, step.get("purpose"));
                }
            }
        }
        return prose;
    }

    private static void addIfText(List<String> sink, Object value) {
        if (value instanceof String s && !s.isBlank()) {
            sink.add(s);
        }
    }

    private static String str(Object value) {
        return value == null ? "" : String.valueOf(value);
    }

    @SuppressWarnings("unchecked")
    private static List<Object> list(Object value) {
        if (value instanceof List<?> list) {
            return (List<Object>) list;
        }
        return List.of();
    }

    /** Coerce a JSON array node into a list of strings (non-string entries stringified). */
    private static List<String> stringList(Object value) {
        List<String> out = new ArrayList<>();
        for (Object item : list(value)) {
            out.add(String.valueOf(item));
        }
        return out;
    }
}
