package io.effective.retrieval.mcp.tools;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.io.InputStream;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Feature 177 (D6/D7, FR-003/FR-008/FR-010): the tier-INDEPENDENT documentation catalog backing
 * {@code get_tool_docs} (MCP) and the CLI {@code tool-docs} command. It is the ONE source both surfaces
 * read, so they cannot diverge (Principle V).
 *
 * <p>Doc source — NO new derived store (FR-004): for any registered tool it reads the rich
 * on-disk {@code mcp/tools/<tool>.schema.json} (the FULL {@code inputSchema} with per-property descriptions,
 * the {@code outputSchema}, and any {@code examples}) plus the tool's lossless rich {@code MANUAL} prose
 * (FIX 1 — the over-long tools preserve their original paragraph as {@code MANUAL}; the other tools, which
 * never carried rich prose, expose their one-sentence manual here). The catalog covers ALL 27 registered
 * tools regardless of the registered tier, so Core-only mode can still document an Advanced tool (FR-008).
 * A build-time drift guard ({@code ToolDocsCatalogDriftTest}) keeps this catalog set-equal to the
 * Advanced-tier registered surface so it can never silently fall behind again (Feature 199).
 */
public final class ToolDocsService {
    private static final ObjectMapper JSON = new ObjectMapper();

    /** Reconstruction guidance shared by the docs manual and MCP initialize instructions. */
    public static final String ROW_DEFAULTS_GUIDANCE =
            "For each array K with a sibling KDefaults in the same object, restore its rows as "
                    + "{...KDefaults, ...rawRow}. If KDefaults.location exists, use "
                    + "{...KDefaults.location, ...rawRow.location} for row.location, treating a missing raw location as empty. "
                    + "Restore outer rows before nested arrays. For grouped search, files[].artifacts uses "
                    + "page-level artifactDefaults per the search_artifacts output schema. "
                    + "For cached results, use the originating tool's output schema.";
    private static final String ROW_DEFAULTS_REFERENCE =
            "For compacted row defaults, call get_tool_docs with toolName=get_tool_docs section=manual "
                    + "or run er tool-docs get_tool_docs --section manual.";

    /**
     * Section vocabulary (D3). {@code all} is the default. Feature 269 (FR-001/FR-004/FR-007/FR-014)
     * additively adds the tool-independent {@code catalog} and {@code workflows} sections and the per-tool
     * {@code routing} section; the original five are unchanged (byte-parity oracle, FR-012).
     */
    public static final List<String> SECTIONS =
            List.of("params", "output", "manual", "examples", "all", "catalog", "workflows", "routing");

    /**
     * Feature 269: the tool-independent sections, returnable WITHOUT a {@code toolName} (FR-006). They slice
     * the single {@code mcp/tools/catalog.json} routing catalog, not a per-tool schema file.
     */
    public static final List<String> TOOL_INDEPENDENT_SECTIONS = List.of("catalog", "workflows");

    /**
     * Every registered tool name → lossless manual prose. For the 7 over-long tools this is the rich
     * paragraph preserved as {@code MANUAL} (FIX 1); for the others (which never carried richer prose than
     * their one sentence) it is that discriminating sentence — losslessly the full pre-slim manual content.
     */
    private static final Map<String, String> TOOL_MANUALS = buildManuals();

    private ToolDocsService() {
    }

    public static List<String> toolNames() {
        return List.copyOf(TOOL_MANUALS.keySet());
    }

    public static boolean isKnownTool(String toolName) {
        return TOOL_MANUALS.containsKey(toolName);
    }

    public static boolean isKnownSection(String section) {
        return SECTIONS.contains(section);
    }

    /** Feature 269 (FR-006): true for {@code catalog}/{@code workflows} — served without a {@code toolName}. */
    public static boolean isToolIndependentSection(String section) {
        return TOOL_INDEPENDENT_SECTIONS.contains(section);
    }

    /** The lossless manual prose for a known tool (FR-010). */
    public static String manual(String toolName) {
        return TOOL_MANUALS.get(toolName);
    }

    /**
     * Returns the requested documentation section for {@code toolName}. Caller MUST validate
     * {@code toolName}/{@code section} first (see {@link #isKnownTool}/{@link #isKnownSection}).
     * {@code all} → {@code {toolName, manual, params, output, examples}}.
     */
    public static Object docs(String toolName, String section) {
        // Feature 269 (FR-001/FR-004): the tool-independent routing sections slice the single
        // mcp/tools/catalog.json catalog and ignore toolName entirely — handled BEFORE any per-tool schema
        // load so they work with a null/absent toolName (FR-006).
        switch (section) {
            case "catalog":
                return RoutingCatalog.instance().catalogView();
            case "workflows":
                return RoutingCatalog.instance().workflowsView();
            default:
                // fall through to the per-tool path
        }
        // Feature 269 (FR-007): routing is per-tool; toolName is already validated by the caller.
        if ("routing".equals(section)) {
            return RoutingCatalog.instance().routingFor(toolName);
        }
        JsonNode schema = loadSchemaFile(toolName);
        switch (section) {
            case "manual":
                return manual(toolName);
            case "params":
                return params(schema);
            case "output":
                return output(schema);
            case "examples":
                return examples(schema);
            case "all":
            default:
                Map<String, Object> all = new LinkedHashMap<>();
                all.put("toolName", toolName);
                all.put("manual", manual(toolName));
                all.put("params", params(schema));
                all.put("output", output(schema));
                all.put("examples", examples(schema));
                return all;
        }
    }

    private static Object params(JsonNode schema) {
        JsonNode node = schema.path("inputSchema");
        return node.isObject() ? JSON.convertValue(node, Object.class) : Map.of("type", "object");
    }

    private static Object output(JsonNode schema) {
        if (!(schema.path("outputSchema") instanceof ObjectNode node)) {
            return Map.of("type", "object");
        }
        String description = node.path("description").asText("");
        node.put("description", description.isEmpty() ? ROW_DEFAULTS_REFERENCE
                : description + " " + ROW_DEFAULTS_REFERENCE);
        return JSON.convertValue(node, Object.class);
    }

    private static Object examples(JsonNode schema) {
        JsonNode node = schema.path("examples");
        // FR-009/data-model §5: examples absent → [] (a valid-but-empty section, NOT an error).
        return node.isArray() ? JSON.convertValue(node, Object.class) : List.of();
    }

    private static JsonNode loadSchemaFile(String toolName) {
        String ref = "mcp/tools/" + toolName + ".schema.json";
        try (InputStream input = ToolDocsService.class.getClassLoader().getResourceAsStream(ref)) {
            if (input == null) {
                return JSON.createObjectNode();
            }
            return JSON.readTree(input);
        } catch (IOException ex) {
            return JSON.createObjectNode();
        }
    }

    private static Map<String, String> buildManuals() {
        Map<String, String> manuals = new LinkedHashMap<>();
        // --- 8 Core workflow tools ---
        manuals.put("search_artifacts", SearchArtifactsTool.MANUAL); // Feature 389: one source (D3).
        manuals.put("check_facts", CheckFactsTool.MANUAL); // Feature 321.
        manuals.put("resolve_symbol", ResolveSymbolTool.MANUAL);
        manuals.put("search_source", SearchSourceTool.MANUAL);
        manuals.put("get_code_fragment", GetCodeFragmentTool.MANUAL);
        manuals.put("assemble_fix_context", AssembleFixContextTool.MANUAL);
        manuals.put("assemble_review_context", AssembleReviewContextTool.MANUAL); // Feature 212.
        manuals.put("impact",
                "Report what could break by listing the reverse-dependency callers affected if a given "
                        + "artifact changes. For a type, the answer includes the dependents of its declared "
                        + "members, each row naming the member it came through (viaMember). An empty type answer "
                        + "covers the type and its members. A reference to the type that no link records "
                        + "(unresolved, ambiguous, external, or an index built with type-reference links off) is "
                        + "not a dependent, so use search_source for those. Page with cursor; "
                        + "continuation.followupQuery is the "
                        + "same page as a runnable er CLI command carrying the non-default controls. "
                        // Feature 512 (FR-007): the subject's location, the depth disclosure, and impact's direction.
                        + "The reply names the subject's own location (originLocation); "
                        + "impact.depth_limit_reached says the walk stopped at maxDepth with dependents left; "
                        + "impact lists dependents only — for what an artifact uses, call traverse with "
                        + "direction=both or trace_boundary_flow. "
                        // Feature 531 (FR-001): the two multi-origin modes.
                        + "Several origins at once: artifactIds (at most 50) keeps each row at its nearest distance "
                        + "and names the origins it was reached from (reachedFrom); seedsFromDiff takes the origins "
                        + "from the local git diff (baseRef, default HEAD; headRef, default the working tree; "
                        + "diffPaths), and the diff block lists the changed regions that seeded nothing, with a reason.");
        manuals.put("recommend_tests", RecommendTestsTool.MANUAL);
        manuals.put("get_architecture", GetArchitectureTool.MANUAL);
        manuals.put("traverse",
                "Walk the dependency graph from an artifact (optionally to a target) returning bounded "
                        + "link paths with per-hop evidence.");
        // --- 12 Advanced tools ---
        manuals.put("trace_boundary_flow",
                "Trace a boundary flow forward from an entrypoint or reverse from a database table across "
                        + "the call graph.");
        manuals.put("explain_related",
                "Explain how one artifact relates to another as a hop-by-hop proof trace with per-hop "
                        + "file:line evidence and confidence, or (with no to) the forward flow from one "
                        + "entry. With a target, allowedLinkTypes filters every hop. A byte cut retains complete "
                        + "paths and their witnesses. An omission with zero returned paths makes no absence claim.");
        manuals.put("get_test_coverage", GetTestCoverageTool.MANUAL);
        manuals.put("validate_refactoring", ValidateRefactoringTool.MANUAL);
        manuals.put("describe_artifact_structure",
                "Compose a bounded structure packet (members, relationships, evidence) for one artifact id.");
        manuals.put("get_cluster_info",
                "List clusters, describe one cluster, or find the cluster containing an artifact (routed by "
                        + "which id is supplied).");
        manuals.put("get_plugin_info",
                "List installed plugins, their tools, or a plugin's documentation section (metadata, not code).");
        manuals.put("get_artifact", "Fetch one raw artifact record by its stable artifact id.");
        manuals.put("quality_report", "Produce a project graph-quality report for a given base ref.");
        manuals.put("manage_project_index",
                "Manage the project index lifecycle: inspect, reindex, bind, or diagnose via a required action. "
                        // Feature 194 (FR-018): document the project-root create-guard refusal codes and
                        // the force-override semantics (prose only; no schema change).
                        + "action=reindex validates the projectRoot BEFORE anything is written: a "
                        + "non-existent or file path is refused with index.root_not_found, a flag-like / "
                        + "'='-containing / filesystem-root path with index.root_suspicious, and an empty "
                        + "directory with index.root_empty_dir — each as a synchronous FAILED status whose "
                        + "diagnostics carry the code; no workspace, lock file, or job state is created, and "
                        + "a subsequent inspect reports NOT_INDEXED. force:true overrides ONLY the empty-dir "
                        + "refusal (the run then carries an index.root_empty_dir WARN as the override "
                        + "record); not_found and suspicious are never overridable. A root with no build "
                        + "file, VCS marker, or recognized source layout still indexes and carries a "
                        + "WARN-only index.root_no_project_markers (documentation-only corpora are "
                        + "supported).");
        manuals.put("manage_snapshot",
                "Export or import an index snapshot bundle at a given path via a required action.");
        // Feature 191: find_unreferenced — rich lossless manual (mode semantics, honesty caveat,
        // clean-negative meaning, cursor restart rules, descoped no_entrypoint_path pointer).
        manuals.put("find_unreferenced", FindUnreferencedTool.MANUAL);
        // Feature 236: detect_smells — rich lossless manual (the three dependency.* kinds, the unstable
        // relative-top-K + transparency metrics, typed evidence, bounded/honest envelope, 235 not_indexed).
        manuals.put("detect_smells", DetectSmellsTool.MANUAL);
        // Feature 193: explain_stack_trace — rich lossless manual (grammar v1, resolution ladder,
        // status/reason vocabulary, recommendation total order, bounds + deferral; FR-035).
        manuals.put("explain_stack_trace", ExplainStackTraceTool.MANUAL);
        // Feature 199: close the documentation gap — these 3 registered tools were previously rejected by
        // get_tool_docs. Each manual is sourced from the tool's single canonical description constant.
        manuals.put("assemble_related_context", AssembleRelatedContextTool.DESCRIPTION);
        manuals.put("read_cached_result", ReadCachedResultTool.MANUAL);
        manuals.put("get_tool_docs", GetToolDocsTool.DESCRIPTION + "\n" + ROW_DEFAULTS_GUIDANCE);
        // Feature 204: query_graph — rich lossless manual (two result shapes, four ceilings, loud reject
        // vs honest zero, determinism order).
        manuals.put("query_graph", QueryGraphTool.MANUAL);
        // Feature 272: structural_search — rich lossless manual (predicate tree, glob semantics, bounds,
        // self-validation + stable reject codes, deterministic cross-kind ordering).
        manuals.put("structural_search", StructuralSearchTool.MANUAL);
        return Map.copyOf(manuals);
    }
}
