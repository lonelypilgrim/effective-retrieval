package io.effective.retrieval.mcp.tools;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.GraphQueryDiagnosticCodes;
import io.effective.retrieval.core.api.model.PluginToolDescriptor;
import io.effective.retrieval.core.api.model.structure.CompletenessView;
import io.effective.retrieval.core.runtime.schema.EdgeTypeRegistry;
import io.effective.retrieval.core.runtime.schema.NegativeClaimPostureFold;
import io.effective.retrieval.core.runtime.structure.CompletenessPayload;
import io.effective.retrieval.core.runtime.structure.CompletenessViewMapper;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.core.runtime.service.RetrievalService.Direction;
import io.effective.retrieval.core.runtime.service.RetrievalService.GraphQueryRequest;
import io.effective.retrieval.core.runtime.service.RetrievalService.GraphQueryResult;
import io.effective.retrieval.core.runtime.service.RetrievalService.GroupBy;
import io.effective.retrieval.mcp.McpRetrievalFacade;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;

/**
 * Feature 204: the {@code query_graph} advanced-tier MCP tool — a bounded, closed-vocabulary typed graph
 * query returning a deduplicated reachable node SET ({@code groupBy} absent) OR aggregation buckets
 * ({@code groupBy} present). Modeled on {@link ImpactTool} (ctor(facade) + {@link #name()} +
 * {@link #descriptor()} + {@link #handle(Map)} + static {@link #toPayload}). MCP-only in v1 (no CLI parity).
 *
 * <p><b>Validation split (D4)</b>: this tool does ONLY structural validation — the feature-176
 * {@code KNOWN_KEYS} guard ({@code unknown_parameter}), {@code where} flat-string-map shape
 * ({@code invalid_where}), {@code where} keys ⊆ {kind,module} ({@code unsupported_where_key}),
 * {@code direction} enum parse ({@code invalid_direction}), {@code groupBy} enum parse incl. cluster
 * ({@code unsupported_group_by}). All vocabulary/selector validation (edge types, kind, artifact-id) lives
 * in {@code RetrievalService.queryGraph} (the single validation home) and is lifted here into the SAME
 * {@code invalid_parameters} envelope so the whole rejection surface is uniform.
 */
public class QueryGraphTool {

    private static final String DESCRIPTION =
            "Run a bounded typed graph query from an artifact for the deduplicated set of reachable nodes "
                    + "or aggregation buckets (groupBy kind or edge-type), with honest clamp and truncation "
                    + "bounds.";

    public static final String MANUAL =
            "Bounded, closed-vocabulary typed graph query over the bound snapshot. Two shapes: (1) a "
            + "deduplicated reachable node SET from a 'from' artifact under edgeTypes (declared or manual.*), "
            + "direction (outgoing|incoming|both), maxDepth, and where={kind,module} equality filters; (2) "
            + "aggregation buckets via groupBy=kind|edge-type (groupBy may omit 'from' for a budget-bounded "
            + "whole-graph aggregation). NOT path enumeration (no 'to'; use traverse). Bounded by four ceilings "
            + "- maxDepth (clamp 8), limit (clamp 1000), budget (visited-node cap, clamp 100000), response "
            + "bytes (65536) - and EVERY bound is reported (graph_query.clamped / graph_query.truncated naming "
            + "the bound; engine omittedCount and MCP delivery droppedResults are separate; expansionCount always present; budget bounds NODES, so whole-graph "
            + "edge-type expansionCount may exceed it). Nodes sort (depth asc, id asc), buckets (count desc, key "
            + "asc), byte-identical per generation. Invalid vocabulary is a LOUD invalid_parameters reject "
            + "naming the token + a graph_query.* code; valid-but-empty is an HONEST ZERO (graph_query.no_results "
            + "echoing from/edgeTypes/where so a typo'd free-form module is visible). Oversized delivery retains "
            + "complete node/bucket prefixes and adds a non-relaxable maxResponseSize completeness bound. "
            + "Bucket counts and expansionCount keep their producer meaning; droppedResults counts only withheld rows. "
            + "Change selectors or filters to narrow; lowering limit does not provide continuation or guarantee access to withheld rows. "
            + "There is no cursor, cache deferral or CLI equivalent, and exhaustive recovery is not guaranteed. "
            + "If no complete row or envelope fits, status query_graph.delivery_refused is not an empty answer. "
            + "Change selectors to exclude an oversized row (no input shrinks it); shorten echoed inputs for an "
            + "oversized normal envelope; correct or remove a rejected parameter for a validation refusal.";

    /** The 176 unknown-param rejection seam: the tool's exact known-key set. */
    static final Set<String> KNOWN_KEYS = Set.of(
            "from", "edgeTypes", "direction", "maxDepth", "where", "groupBy", "limit", "budget");

    private final McpRetrievalFacade facade;

    public QueryGraphTool(McpRetrievalFacade facade) {
        this.facade = Objects.requireNonNull(facade, "facade");
    }

    public String name() {
        return "query_graph";
    }

    /** The documentation refs pinned by the descriptor-fields contract test. */
    public static List<String> documentationRefs() {
        return List.of("mcp-entrypoint");
    }

    public PluginToolDescriptor descriptor() {
        return new PluginToolDescriptor("query_graph", DESCRIPTION,
                "mcp/tools/query_graph.schema.json", "mcp/tools/query_graph.schema.json",
                65_536, "FAST", List.of(), documentationRefs(), "MCP_ONLY",
                "No CLI equivalent - bounded ad-hoc graph query is MCP-only in v1.");
    }

    public Map<String, Object> handle(Map<String, Object> input) {
        Map<String, Object> values = input == null ? Map.of() : input;
        for (String key : values.keySet()) {
            if (!KNOWN_KEYS.contains(key)) {
                return reject(GraphQueryDiagnosticCodes.UNKNOWN_PARAMETER, "unknown parameter '" + key
                        + "'; allowed: " + String.join(", ", new TreeSet<>(KNOWN_KEYS)) + ".");
            }
        }

        // where: flat string→string map, keys ⊆ {kind, module}.
        Map<String, String> where = new LinkedHashMap<>();
        Object whereRaw = values.get("where");
        if (whereRaw != null) {
            if (!(whereRaw instanceof Map<?, ?> whereMap)) {
                return reject(GraphQueryDiagnosticCodes.INVALID_WHERE,
                        "'where' must be a flat object of string→string (got " + typeName(whereRaw) + ").");
            }
            for (Map.Entry<?, ?> entry : whereMap.entrySet()) {
                Object k = entry.getKey();
                Object v = entry.getValue();
                if (!(k instanceof String key)) {
                    return reject(GraphQueryDiagnosticCodes.INVALID_WHERE,
                            "'where' keys must be strings (got " + typeName(k) + ").");
                }
                if (v instanceof Map || v instanceof List) {
                    return reject(GraphQueryDiagnosticCodes.INVALID_WHERE,
                            "'where." + key + "' must be a scalar string (equality-only; no nesting/lists).");
                }
                if (v == null) {
                    return reject(GraphQueryDiagnosticCodes.INVALID_WHERE,
                            "'where." + key + "' must be a non-null scalar string (equality-only).");
                }
                if (!"kind".equals(key) && !"module".equals(key)) {
                    return reject(GraphQueryDiagnosticCodes.UNSUPPORTED_WHERE_KEY,
                            "unsupported where key '" + key + "'; allowed: kind, module.");
                }
                where.put(key, String.valueOf(v));
            }
        }

        // direction enum.
        Direction direction = Direction.OUTGOING;
        Object directionRaw = values.get("direction");
        if (directionRaw != null && !String.valueOf(directionRaw).isBlank()) {
            Direction parsed = parseDirection(String.valueOf(directionRaw));
            if (parsed == null) {
                return reject(GraphQueryDiagnosticCodes.INVALID_DIRECTION,
                        "invalid direction '" + directionRaw + "'; allowed: outgoing, incoming, both.");
            }
            direction = parsed;
        }

        // groupBy enum (cluster / other → rejected by name).
        GroupBy groupBy = null;
        Object groupByRaw = values.get("groupBy");
        if (groupByRaw != null && !String.valueOf(groupByRaw).isBlank()) {
            groupBy = parseGroupBy(String.valueOf(groupByRaw));
            if (groupBy == null) {
                return reject(GraphQueryDiagnosticCodes.UNSUPPORTED_GROUP_BY,
                        "unsupported groupBy '" + groupByRaw + "'; allowed: kind, edge-type.");
            }
        }

        Set<String> edgeTypes = new LinkedHashSet<>();
        Object edgeTypesRaw = values.get("edgeTypes");
        if (edgeTypesRaw instanceof List<?> list) {
            for (Object item : list) {
                if (item != null && !String.valueOf(item).isBlank()) {
                    edgeTypes.add(String.valueOf(item));
                }
            }
        } else if (edgeTypesRaw != null && !String.valueOf(edgeTypesRaw).isBlank()) {
            edgeTypes.add(String.valueOf(edgeTypesRaw));
        }

        GraphQueryRequest request = new GraphQueryRequest(
                string(values, "from"), edgeTypes, direction,
                integer(values, "maxDepth", 3), where, groupBy,
                integer(values, "limit", 50), integer(values, "budget", 10_000));

        GraphQueryResult result = facade.queryGraph(request);
        // Lift a service vocabulary/selector ERROR rejection into the SAME invalid_parameters envelope (D4).
        Diagnostic rejection = serviceRejection(result);
        if (rejection != null) {
            return reject(rejection.code(), rejection.message());
        }
        return toPayload(result, groupBy != null, edgeTypes, facade == null ? null : facade.edgeTypeRegistry());
    }

    /**
     * A service-side vocabulary/selector rejection surfaces as a single ERROR diagnostic carrying a
     * {@code graph_query.*} reject code (NOT one of the success payload codes). Returns it so {@link #handle}
     * can map it into the uniform {@code invalid_parameters} envelope.
     */
    static Diagnostic serviceRejection(GraphQueryResult result) {
        for (Diagnostic diagnostic : result.diagnostics()) {
            if (diagnostic.severity() == DiagnosticSeverity.ERROR && isRejectCode(diagnostic.code())) {
                return diagnostic;
            }
        }
        return null;
    }

    private static boolean isRejectCode(String code) {
        return GraphQueryDiagnosticCodes.INVALID_ARTIFACT_ID.equals(code)
                || GraphQueryDiagnosticCodes.ARTIFACT_NOT_FOUND.equals(code)
                || GraphQueryDiagnosticCodes.UNDECLARED_EDGE_TYPE.equals(code)
                || GraphQueryDiagnosticCodes.UNKNOWN_KIND.equals(code);
    }

    /**
     * The compact JSON payload, inferring the mode from the result shape (bucket mode iff buckets are
     * present). Used where the request's {@code groupBy} flag is not in scope.
     */
    public static Map<String, Object> toPayload(GraphQueryResult result) {
        return toPayload(result, !result.buckets().isEmpty());
    }

    /**
     * The compact JSON payload. {@code mode} discriminates nodes vs buckets ({@code bucketMode} reflects the
     * request's {@code groupBy} so an honest-zero aggregation still reports {@code mode:"buckets"});
     * diagnostics are emitted as compact maps. Insertion-ordered maps only (byte determinism).
     */
    public static Map<String, Object> toPayload(GraphQueryResult result, boolean bucketMode) {
        return toPayload(result, bucketMode, null, null);
    }

    /**
     * Feature 339 — as above, plus the {@code completeness} block immediately before the ACTIVE row-list
     * key ({@code nodes} or {@code buckets}; they are mode-exclusive, so adjacency has to follow whichever
     * is emitted).
     *
     * @param scope    the query's resolved edge-type scope — the requested {@code edgeTypes} when the
     *                 caller named any, else all registered types. The empty→"all" expansion happens
     *                 just below, before the fold is called — never inside the fold itself, which must
     *                 keep reading an empty set as "no types asserted" (FR-015).
     * @param registry supplies the postures; null omits the posture key.
     */
    public static Map<String, Object> toPayload(GraphQueryResult result, boolean bucketMode,
            Set<String> scope, EdgeTypeRegistry registry) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("freshness", result.freshness());
        payload.put("mode", bucketMode ? "buckets" : "nodes");
        Map<String, Object> completeness = CompletenessPayload.of(CompletenessViewMapper.toView(
                bucketMode ? result.buckets().isEmpty() : result.nodes().isEmpty(),
                queryGraphBounds(result),
                registry == null ? null : NegativeClaimPostureFold.merge(registry,
                        scope == null || scope.isEmpty() ? registry.knownTypes() : scope)));
        if (completeness != null) {
            payload.put("completeness", completeness);
        }
        if (bucketMode) {
            List<Map<String, Object>> bucketList = new ArrayList<>(result.buckets().size());
            for (RetrievalService.AggregationBucket bucket : result.buckets()) {
                Map<String, Object> b = new LinkedHashMap<>();
                b.put("key", bucket.key());
                b.put("count", bucket.count());
                bucketList.add(b);
            }
            payload.put("buckets", bucketList);
        } else {
            List<Map<String, Object>> nodeList = new ArrayList<>(result.nodes().size());
            for (RetrievalService.GraphNodeRef node : result.nodes()) {
                Map<String, Object> n = new LinkedHashMap<>();
                n.put("artifactId", node.artifactId());
                n.put("kind", node.kind());
                n.put("module", node.module());
                n.put("depth", node.depth());
                n.put("sourceLocation", node.sourceLocation());
                nodeList.add(n);
            }
            payload.put("nodes", nodeList);
        }
        payload.put("expansionCount", result.expansionCount());
        payload.put("truncated", result.truncated());
        payload.put("diagnostics", diagnosticsPayload(result.diagnostics()));
        return payload;
    }

    /**
     * Feature 339 (FR-005b) — the bound that cut this response, read from the {@code graph_query.truncated}
     * diagnostic's {@code details.bound}. That token is the engine's internal name; the wire carries the
     * INPUT the agent can change, so {@code depth} is reported as {@code maxDepth}.
     */
    private static List<CompletenessView.BoundRef> queryGraphBounds(GraphQueryResult result) {
        List<CompletenessView.BoundRef> bounds = new ArrayList<>();
        for (Diagnostic diagnostic : result.diagnostics()) {
            if (!GraphQueryDiagnosticCodes.TRUNCATED.equals(diagnostic.code())) {
                continue;
            }
            Object bound = diagnostic.details() == null ? null : diagnostic.details().get("bound");
            if (bound == null) {
                continue;
            }
            String name = switch (bound.toString()) {
                case "depth" -> "maxDepth";
                case "limit" -> "limit";
                case "budget" -> "budget";
                default -> bound.toString();
            };
            bounds.add(CompletenessViewMapper.bound(name, null));
        }
        return bounds;
    }

    private static List<Map<String, Object>> diagnosticsPayload(List<Diagnostic> diagnostics) {
        List<Map<String, Object>> out = new ArrayList<>(diagnostics.size());
        for (Diagnostic diagnostic : diagnostics) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("code", diagnostic.code());
            m.put("severity", diagnostic.severity() == null ? null : diagnostic.severity().name());
            m.put("message", diagnostic.message());
            if (!diagnostic.details().isEmpty()) {
                m.put("details", diagnostic.details());
            }
            out.add(m);
        }
        return out;
    }

    private Map<String, Object> reject(String code, String message) {
        Map<String, Object> error = new LinkedHashMap<>();
        error.put("error", "invalid_parameters");
        error.put("code", code);
        error.put("message", message);
        error.put("tool", "query_graph");
        return error;
    }

    private static Direction parseDirection(String value) {
        return switch (value.trim().toLowerCase(java.util.Locale.ROOT)) {
            case "outgoing" -> Direction.OUTGOING;
            case "incoming" -> Direction.INCOMING;
            case "both" -> Direction.BOTH;
            default -> null;
        };
    }

    private static GroupBy parseGroupBy(String value) {
        return switch (value.trim().toLowerCase(java.util.Locale.ROOT)) {
            case "kind" -> GroupBy.KIND;
            case "edge-type", "edge_type" -> GroupBy.EDGE_TYPE;
            default -> null;
        };
    }

    private static String typeName(Object value) {
        return value == null ? "null" : value.getClass().getSimpleName();
    }

    private static String string(Map<String, Object> values, String key) {
        Object value = values.get(key);
        return value == null ? null : String.valueOf(value);
    }

    private static int integer(Map<String, Object> values, String key, int fallback) {
        Object value = values.get(key);
        if (value instanceof Number number) {
            return number.intValue();
        }
        return value == null || String.valueOf(value).isBlank() ? fallback : Integer.parseInt(String.valueOf(value));
    }
}
