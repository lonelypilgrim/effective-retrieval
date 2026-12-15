package io.effective.retrieval.mcp;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.IndexingValidationSummary;
import io.effective.retrieval.core.api.model.PluginToolDescriptor;
import io.effective.retrieval.core.api.model.RetrievalStatus;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import io.effective.retrieval.mcp.trace.CallTraceConfig;
import io.effective.retrieval.mcp.trace.CallTraceRecorder;
import io.effective.retrieval.mcp.trace.TraceCensus;
import io.effective.retrieval.mcp.trace.TraceHook;
import io.effective.retrieval.mcp.trace.TraceEntry;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.mcp.tools.DiagnosticsTool;
import io.effective.retrieval.mcp.tools.ExplainRelatedTool;
import io.effective.retrieval.mcp.tools.ExportSnapshotTool;
import io.effective.retrieval.mcp.tools.ImportSnapshotTool;
import io.effective.retrieval.mcp.tools.ClusterForArtifactTool;
import io.effective.retrieval.mcp.tools.DescribeArtifactStructureTool;
import io.effective.retrieval.mcp.tools.DescribeClusterTool;
import io.effective.retrieval.mcp.tools.GetArtifactTool;
import io.effective.retrieval.mcp.tools.GetToolDocsTool;
import io.effective.retrieval.mcp.tools.ListClustersTool;
import io.effective.retrieval.mcp.tools.ImpactTool;
import io.effective.retrieval.mcp.tools.PluginMetadataTools;
import io.effective.retrieval.mcp.tools.QualityReportTool;
import io.effective.retrieval.mcp.tools.SearchArtifactsTool;
import io.effective.retrieval.mcp.tools.SwitchProjectTool;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PrintStream;
import java.io.PushbackInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

public class McpServerMain {
    /** Feature 392 pins {@code QueryGuardBounds.CEILING x 12 < MAX_FRAME_BYTES}; package-visible for that test only. */
    static final int MAX_FRAME_BYTES = 1_048_576;
    private static final ObjectMapper JSON = new ObjectMapper();

    /**
     * Feature 177 (FR-001, data-model §2): the one-sentence served {@code description} for the 7 tools that
     * are registered inline via the {@code descriptor()}/{@code mcpOnlyDescriptor()}/{@code statusDescriptor()}
     * helpers (these previously carried the {@code "Core MCP entrypoint tool <name>"} stub). The 23 other tools
     * carry their slim sentence in their own {@code *Tool.descriptor()}.
     */
    static final Map<String, String> SLIM_DESCRIPTIONS = Map.ofEntries(
            Map.entry("get_cluster_info",
                    "List clusters, describe one cluster, or find the cluster containing an artifact "
                            + "(routed by which id is supplied)."),
            Map.entry("get_plugin_info",
                    "List installed plugins, their tools, or a plugin's documentation section "
                            + "(metadata, not code)."),
            Map.entry("quality_report",
                    "Produce a project graph-quality report for a given base ref."),
            Map.entry("traverse",
                    "Walk the dependency graph from an artifact (optionally to a target) returning bounded "
                            + "link paths with per-hop evidence."),
            Map.entry("trace_boundary_flow",
                    "Trace a boundary flow forward from an entrypoint or reverse from a database table "
                            + "across the call graph."),
            Map.entry("manage_project_index",
                    "Manage the project index lifecycle: inspect, reindex, bind, diagnose, or list skip "
                            + "receipts via a required action."),
            Map.entry("manage_snapshot",
                    "Export or import an index snapshot bundle at a given path via a required action."));

    public static void main(String[] args) {
        int exitCode = serve(System.in, System.out, System.err, defaultGateway());
        if (exitCode != 0) {
            System.exit(exitCode);
        }
    }

    public static int serve(InputStream in, OutputStream out, PrintStream err, McpToolGateway gateway) {
        // Feature 370 (FR-011, FR-011b): config is resolved ONCE and the recorder is opened ONCE,
        // here, for the whole server lifetime. Constructing either per call would re-read the
        // environment, mint a fresh sessionId, pin seq at 1 and delay the header until the first
        // call -- while still passing every isolated unit test.
        CallTraceConfig traceConfig = CallTraceConfig.fromEnvironment(System::getenv);
        CallTraceRecorder recorder = traceConfig.enabled()
                ? CallTraceRecorder.open(traceConfig, System::currentTimeMillis, err,
                        // Feature 370/442: never the status supplier -- tracing performs zero
                        // status probes; see McpToolGateway.traceGenerationOrNull.
                        TraceHook.generationId(gateway::traceGenerationOrNull))
                : CallTraceRecorder.disabled();
        return serve(in, out, err, gateway, recorder);
    }

    /** Feature 370 seam: an explicit recorder, so tests can inject a clock and a destination. */
    public static int serve(InputStream in, OutputStream out, PrintStream err, McpToolGateway gateway,
                            CallTraceRecorder recorder) {
        PushbackInputStream input = in instanceof PushbackInputStream pushback ? pushback : new PushbackInputStream(in, 1);
        while (true) {
            Frame frame;
            try {
                frame = readFrame(input);
            } catch (FrameException ex) {
                // Augment-not-replace: the framed -32700 parse error still goes to the client on stdout; the
                // shutdown diagnostic is STDERR-only (constitution V — never corrupt stdout framing).
                // Feature 445 (SURF-04): that write is guarded like handleFrame's, and EOF inside a frame is named.
                String cause = ex.truncated() ? "truncated frame at EOF" : "parse/frame failure";
                try {
                    writeError(out, null, -32700, ex.getMessage(), ex.transport());
                } catch (RuntimeException writeFailure) {
                    shutdownDiagnostic(err, "write failure",
                            describe(writeFailure) + " while reporting " + cause + ": " + ex.getMessage());
                    return 1;
                }
                shutdownDiagnostic(err, cause, ex.getMessage());
                return 0;
            } catch (IOException ex) {
                shutdownDiagnostic(err, "read failure", ex.getMessage());
                return 1;
            }
            if (frame == null) {
                shutdownDiagnostic(err, "clean EOF", null);
                return 0;
            }
            try {
                handleFrame(out, frame, gateway, recorder);
            } catch (RuntimeException ex) {
                // The only RuntimeException that escapes handleFrame is the IllegalStateException from
                // writeJson on a stdout write failure (tool-invocation exceptions are already converted to a
                // framed -32603 inside handleFrame). Emit one STDERR line and exit non-zero (matching the
                // IOException read-failure sibling); never write to stdout (Principle V).
                shutdownDiagnostic(err, "write failure", ex.getMessage());
                return 1;
            }
        }
    }

    /**
     * Feature 120 (G2, FR-008/FR-009): emits EXACTLY ONE concise STDERR line naming the {@code serve}-loop
     * exit cause. STDERR ONLY — it never touches stdout, so the JSON-RPC framing the client reads is intact
     * (constitution V). Augments, never replaces, the framed wire behavior for each cause.
     */
    /** Feature 445: a write failure's message plus its root cause (e.g. "Broken pipe"), never "null". */
    private static String describe(RuntimeException failure) {
        String message = failure.getMessage() != null ? failure.getMessage() : failure.getClass().getSimpleName();
        Throwable cause = failure.getCause();
        return cause != null && cause.getMessage() != null ? message + " (" + cause.getMessage() + ")" : message;
    }

    private static void shutdownDiagnostic(PrintStream err, String cause, String detail) {
        String suffix = detail == null || detail.isBlank() ? "" : ": " + detail;
        err.println("MCP serve loop exited (" + cause + ")" + suffix);
    }

    public static McpToolGateway defaultGateway() {
        return defaultGateway(System::getenv, System.err);
    }

    /**
     * Feature 532 (plan D1): the ONE production builder reads the index-isolation settings once, here. Every other
     * builder (tests, embedded use) keeps in-process indexing. The seam takes the environment so the wiring test
     * can pin the default without mutating the process environment.
     */
    static McpToolGateway defaultGateway(java.util.function.Function<String, String> environment, PrintStream err) {
        RetrievalRuntimeFactory runtimeFactory = RetrievalRuntimeFactory.localDefault();
        return gateway(defaultFacade(environment, err, runtimeFactory), runtimeFactory);
    }

    /** The production facade {@link #defaultGateway()} serves: its index execution comes from the environment. */
    static McpRetrievalFacade defaultFacade(java.util.function.Function<String, String> environment, PrintStream err,
            RetrievalRuntimeFactory runtimeFactory) {
        return McpRetrievalFacade.withRuntimeFactory(runtimeFactory,
                io.effective.retrieval.mcp.index.IndexIsolationConfig.fromEnvironment(environment, err));
    }

    /**
     * Feature 177 (SEAM): build a gateway for an explicit tier WITHOUT mutating process env, so cross-module
     * tests (footprint, tier-registration, description-quality) can drive Core-only and Core+Advanced directly.
     */
    public static McpToolGateway gatewayForTier(boolean advanced) {
        RetrievalRuntimeFactory runtimeFactory = RetrievalRuntimeFactory.localDefault();
        return gatewayForTier(advanced, McpRetrievalFacade.withRuntimeFactory(runtimeFactory), runtimeFactory);
    }

    /**
     * Feature 177: serialize the EXACT {@code tools/list} payload the server emits for a gateway
     * ({@code {"tools": [...]}} with slimmed inputSchemas), using the same compact {@code ObjectMapper}.
     * Tests measure these real served bytes (149/172 lesson) and parse back the served descriptions.
     */
    public static byte[] serializedToolsList(McpToolGateway gateway) {
        try {
            // Feature 188 (FR-005): canonicalize map order before serialization (deny-list backstop;
            // the definition maps are LinkedHashMap/parse-order already, so this is normally a no-op).
            return JSON.writeValueAsBytes(io.effective.retrieval.core.runtime.output.MapOrderCanonicalizer
                    .canonicalize(Map.of("tools", toMcpToolDefinitions(gateway.descriptors()))));
        } catch (com.fasterxml.jackson.core.JsonProcessingException ex) {
            throw new IllegalStateException("Feature 177: tools/list serialization failed", ex);
        }
    }

    /**
     * Feature 177: the served {@code tools/list} entries (name + slim description + projected inputSchema)
     * for a gateway, for in-process assertions that need the structured definitions, not just bytes.
     */
    public static List<Map<String, Object>> servedToolDefinitions(McpToolGateway gateway) {
        return toMcpToolDefinitions(gateway.descriptors());
    }

    static McpToolGateway gatewayWithRuntimeFactory(RetrievalRuntimeFactory runtimeFactory) {
        McpRetrievalFacade facade = McpRetrievalFacade.withRuntimeFactory(runtimeFactory);
        return gateway(facade, runtimeFactory);
    }

    /**
     * Feature 177 (SEAM): build a gateway for an explicit tier over a caller-supplied runtime factory, for
     * tests that exercise Advanced-tier tools (e.g. manage_project_index) with custom plugins WITHOUT mutating
     * process env.
     */
    static McpToolGateway gatewayWithRuntimeFactory(RetrievalRuntimeFactory runtimeFactory, boolean advanced) {
        McpRetrievalFacade facade = McpRetrievalFacade.withRuntimeFactory(runtimeFactory);
        return gatewayForTier(advanced, facade, runtimeFactory);
    }

    // Back-compat overload (reflectively invoked by McpResponseFormatDispatchTest / SearchArtifactsProjection
    // WireParityTest): no runtime factory. Feature 177: these reflective fixtures exercise Advanced-tier tools
    // (get_artifact), so build the FULL Advanced surface here — this overload is test-only and is NOT the
    // production env-var read site.
    private static McpToolGateway gateway(McpRetrievalFacade facade) {
        return gatewayForTier(true, facade, null);
    }

    private static McpToolGateway gateway(McpRetrievalFacade facade, RetrievalRuntimeFactory runtimeFactory) {
        // Feature 177 (D1): the tool tier is a STARTUP env var read ONCE here. `advanced` (case-insensitive,
        // trimmed) → Core+Advanced (30); unset/blank/any-other value → Core-only (13), the smaller safe default
        // (FR-011/FR-012). There is no per-connection/per-call hook (MCP-spec compliance).
        return gatewayForTier(tierFromEnv(), facade, runtimeFactory);
    }

    /**
     * Feature 177: returns true when {@code ER_MCP_TOOL_TIER} is the documented "advanced" value
     * (case-insensitive, trimmed); unset/blank/garbage → false (Core-only default, FR-012).
     */
    private static boolean tierFromEnv() {
        return advancedTier(System.getenv("ER_MCP_TOOL_TIER"));
    }

    /** Feature 177 (D1): pure parse of the tier env value — testable without mutating process env. */
    public static boolean advancedTier(String envValue) {
        return envValue != null && "advanced".equalsIgnoreCase(envValue.trim());
    }

    /**
     * Feature 177 (SEAM): build the gateway for an explicit tier. Core tools + {@code get_tool_docs}
     * register unconditionally; the 17 Advanced tools register only when {@code advanced} is true.
     * Registration order is fixed (Core first, then Advanced) so {@code tools/list} order is deterministic.
     * Package-visible so tests can drive both tiers directly instead of mutating process env.
     */
    static McpToolGateway gatewayForTier(boolean advanced, McpRetrievalFacade facade,
                                         RetrievalRuntimeFactory runtimeFactory) {
        McpToolGateway gateway = new McpToolGateway();
        // Feature 316: connect-time index state for initialize.instructions. MUST be
        // connectTimeIndexStatus (bind-free, snapshot-free) and NOT indexStatus, which auto-binds
        // and Lucene-loads on an unbound facade — i.e. on exactly the fresh server that connects.
        gateway.installStatusSupplier(facade::connectTimeIndexStatus);
        gateway.installServedGenerationSource(facade::servedGeneration); // Feature 442: the trace label
        // Feature 383: the tool-dispatch boundary is where a call's use of a bound service ends, so
        // it is where the dispatch thread's hand-out is released. Wired once here instead of in a
        // finally at each of the thirteen read-path lookups, where the next one added would forget.
        gateway.installAfterCallHook(facade::releaseCallScopedBinding);
        PluginMetadataTools pluginMetadata = new PluginMetadataTools();
        QualityReportTool qualityReport = new QualityReportTool();
        SearchArtifactsTool searchTool = new SearchArtifactsTool(facade);
        // Feature 083/179/407: JSON mode goes through the ONE shared SearchArtifactsTool.toPayload (the CLI's
        // builder too); markdown/plain render the record. 407 moved the registration out and replaced the
        // shared "last parsed" render fields with per-call RenderControls (SearchArtifactsRegistration).
        SearchArtifactsRegistration.register(gateway, searchTool);
        if (advanced) { // Feature 177: get_artifact is Advanced-tier.
            GetArtifactTool getTool = new GetArtifactTool(facade);
            gateway.register(getTool.descriptor(), io.effective.retrieval.mcp.render.RenderDispatch.wrap(
                    getTool::handle,
                    (result, fmt) -> new io.effective.retrieval.mcp.render.GetArtifactRenderer(fmt).render(result),
                    // 130 US2: JSON mode emits the compact ArtifactRef envelope (Map), not the raw record.
                    (result, isJson) -> isJson ? GetArtifactTool.toPayload(result) : result));
        }
        // Feature 105: source-content search — a SEPARATE, subordinate lexical fallback tool (NOT folded into
        // search_artifacts ranking). Shares one SourceContentSearchService path with the CLI source-search.
        io.effective.retrieval.mcp.tools.SearchSourceTool searchSourceTool =
                new io.effective.retrieval.mcp.tools.SearchSourceTool();
        gateway.register(searchSourceTool.descriptor(), searchSourceTool::handle);
        // Feature 111: get_architecture — a deterministic, no-LLM one-call architecture overview. Shares the
        // ArchitectureOverviewService path with the CLI `architecture` command (constitution V).
        io.effective.retrieval.mcp.tools.GetArchitectureTool getArchitectureTool =
                new io.effective.retrieval.mcp.tools.GetArchitectureTool(facade);
        gateway.register(getArchitectureTool.descriptor(), getArchitectureTool::handle);
        if (advanced) { // Feature 177: get_test_coverage is Advanced-tier (recommend_tests is the Core router).
            // Feature 113: get_test_coverage — deterministic, no-LLM confidence-labeled test→production coverage.
            // Shares the TestCoverageService path with the CLI `test-coverage` command (constitution V).
            io.effective.retrieval.mcp.tools.GetTestCoverageTool getTestCoverageTool =
                    new io.effective.retrieval.mcp.tools.GetTestCoverageTool(facade);
            CoverageRegistration.register(gateway, getTestCoverageTool);
        }
        // Feature 086: assemble_fix_context — deterministic, no-LLM, evidence-backed change-context for ONE
        // java.method. Shares the FixContextService path with the CLI `fix-context` command (constitution V).
        io.effective.retrieval.mcp.tools.AssembleFixContextTool assembleFixContextTool =
                new io.effective.retrieval.mcp.tools.AssembleFixContextTool(facade);
        gateway.register(assembleFixContextTool.descriptor(), assembleFixContextTool::handle);
        if (advanced) { // Feature 212 (RC1a): assemble_review_context is Advanced-tier (review verb).
            // Deterministic, no-LLM, evidence-backed review packet shaped by a reviewer role. Shares the
            // AssembleReviewContextService path with the CLI `review-context` command (constitution V).
            io.effective.retrieval.mcp.tools.AssembleReviewContextTool assembleReviewContextTool =
                    new io.effective.retrieval.mcp.tools.AssembleReviewContextTool(facade);
            gateway.register(assembleReviewContextTool.descriptor(), assembleReviewContextTool::handle);
        }
        // Feature 180: assemble_related_context — Core-tier, registered UNCONDITIONALLY (the flagship
        // one-call front-door). Shares the RelatedContextAssembler service path with the CLI command.
        io.effective.retrieval.mcp.tools.AssembleRelatedContextTool assembleRelatedContextTool =
                new io.effective.retrieval.mcp.tools.AssembleRelatedContextTool(facade);
        gateway.register(assembleRelatedContextTool.descriptor(), assembleRelatedContextTool::handle);
        // Feature 321: check_facts — Core-tier, registered UNCONDITIONALLY. A verification surface
        // an agent cannot see is a verification surface nobody runs, which is this feature's own top
        // risk; Advanced tier would guarantee it. Shares RetrievalService.checkFacts with the CLI.
        io.effective.retrieval.mcp.tools.CheckFactsTool checkFactsTool =
                new io.effective.retrieval.mcp.tools.CheckFactsTool(facade);
        gateway.register(checkFactsTool.descriptor(), checkFactsTool::handle);
        // Feature 292: resolve_symbol — Core-tier name→id resolver. Shares the ResolveSymbolService path
        // with the CLI resolve verb; byte parity via ResolveSymbolTool.toPayload.
        io.effective.retrieval.mcp.tools.ResolveSymbolTool resolveSymbolTool =
                new io.effective.retrieval.mcp.tools.ResolveSymbolTool(facade);
        gateway.register(resolveSymbolTool.descriptor(), resolveSymbolTool::handle);
        // Feature 149: get_code_fragment — READ-ONLY source-fragment retrieval for a specific artifact.
        // Shares the SourceFragmentService path with the CLI get-fragment command (constitution V).
        io.effective.retrieval.mcp.tools.GetCodeFragmentTool getCodeFragmentTool =
                new io.effective.retrieval.mcp.tools.GetCodeFragmentTool(facade);
        gateway.register(getCodeFragmentTool.descriptor(), getCodeFragmentTool::handle);
        if (advanced) { // Feature 177: validate_refactoring is Advanced-tier.
            // Feature 151: validate_refactoring — deterministic, no-LLM pre-flight contract-safety check.
            // Shares the ValidateRefactoringService path with the CLI `validate-refactoring` command (constitution V).
            io.effective.retrieval.mcp.tools.ValidateRefactoringTool validateRefactoringTool =
                    new io.effective.retrieval.mcp.tools.ValidateRefactoringTool(facade);
            gateway.register(validateRefactoringTool.descriptor(), validateRefactoringTool::handle);
        }
        if (advanced) { // Feature 191: find_unreferenced is Advanced-tier (corpus-wide audit verb).
            // Negative search (no_test / no_incoming / orphan) over one pinned snapshot. Shares the
            // FindUnreferencedService path with the CLI `find-unreferenced` command (constitution V).
            io.effective.retrieval.mcp.tools.FindUnreferencedTool findUnreferencedTool =
                    new io.effective.retrieval.mcp.tools.FindUnreferencedTool(facade);
            gateway.register(findUnreferencedTool.descriptor(), findUnreferencedTool::handle);
        }
        if (advanced) { // Feature 236: detect_smells is Advanced-tier (project-wide structural-smell scan).
            // Bounded, deterministic dependency.cycle/hub/unstable scan over one pinned snapshot. Shares the
            // GraphSmellService path with the CLI `smells` command (constitution rule 5).
            io.effective.retrieval.mcp.tools.DetectSmellsTool detectSmellsTool =
                    new io.effective.retrieval.mcp.tools.DetectSmellsTool(facade);
            gateway.register(detectSmellsTool.descriptor(), detectSmellsTool::handle);
        }
        if (advanced) { // Feature 193: explain_stack_trace is Advanced-tier (corpus-symptom verb).
            // Deterministic stack-trace frame resolution + where-to-start recommendation. Shares the
            // StackTraceExplainService path with the CLI `explain-stack-trace` command (constitution V).
            io.effective.retrieval.mcp.tools.ExplainStackTraceTool explainStackTraceTool =
                    new io.effective.retrieval.mcp.tools.ExplainStackTraceTool(facade);
            gateway.register(explainStackTraceTool.descriptor(), explainStackTraceTool::handle);
        }
        if (advanced) { // Feature 204: query_graph is Advanced-tier (bounded ad-hoc typed graph query).
            // Bounded, closed-vocabulary reachable node-set + aggregation over the bound snapshot. Wired
            // through the bounded register path so McpResponseTruncator enforces the 65_536 ceiling. MCP-only.
            io.effective.retrieval.mcp.tools.QueryGraphTool queryGraphTool =
                    new io.effective.retrieval.mcp.tools.QueryGraphTool(facade);
            gateway.register(queryGraphTool.descriptor(), queryGraphTool::handle);
        }
        if (advanced) { // Feature 272: structural_search is Advanced-tier (predicate-tree attribute search).
            // Matches artifacts by a structured predicate tree over kind + plugin-declared structural
            // attributes. SELF-VALIDATES its nested params (the query_graph posture) so it is EXCLUDED from
            // the central flat allow-list below; the JSON-mode payload is built by the SHARED
            // StructuralSearchTool.toPayload — the SAME renderer the CLI structural-search verb uses — for
            // byte parity (FR-001/SC-005).
            io.effective.retrieval.mcp.tools.StructuralSearchTool structuralSearchTool =
                    new io.effective.retrieval.mcp.tools.StructuralSearchTool(facade);
            gateway.register(structuralSearchTool.descriptor(), structuralSearchTool::handle);
        }
        // Feature 152: recommend_tests — deterministic, no-LLM change-set test recommender.
        // Shares the RecommendTestsService path with the CLI `recommend-tests` command (constitution V).
        io.effective.retrieval.mcp.tools.RecommendTestsTool recommendTestsTool =
                new io.effective.retrieval.mcp.tools.RecommendTestsTool(facade);
        gateway.register(recommendTestsTool.descriptor(), recommendTestsTool::handle);
        if (advanced) { // Feature 177: describe_artifact_structure is Advanced-tier.
        DescribeArtifactStructureTool describeStructureTool = new DescribeArtifactStructureTool(facade);
        // Feature 230 (C2/FR-020): detailLevel is transport-only. Parse it from the raw input (default
        // standard; summary→standard; unknown→IllegalArgumentException) and thread it into BOTH the JSON
        // payload (toPayload(result, detailLevel)) and the render path (render(result, detailLevel)). The
        // dispatch adapter does not receive the input, so the describe-structure handler is wrapped inline
        // to capture detailLevel per call.
        gateway.register(describeStructureTool.descriptor(), input -> {
            io.effective.retrieval.core.api.model.DetailLevel detailLevel =
                    DescribeArtifactStructureTool.detailLevelOf(input);
            java.util.Map<String, Object> sanitized =
                    input == null ? java.util.Map.of() : new java.util.LinkedHashMap<>(input);
            sanitized.remove("detailLevel");
            return io.effective.retrieval.mcp.render.RenderDispatch.wrap(
                    describeStructureTool::handle,
                    (result, fmt) -> new io.effective.retrieval.mcp.render.DescribeArtifactStructureRenderer(fmt)
                            .render(result, detailLevel),
                    // 130 US2: JSON mode emits the compact Map payload (Rule 1 drops the per-item nulls/{}).
                    (result, isJson) -> isJson
                            ? DescribeArtifactStructureTool.toPayload(result, detailLevel) : result)
                    .apply(sanitized);
        });
        // Feature 176: get_cluster_info merges list_clusters + describe_cluster + cluster_for_artifact.
        // Routes by flat optional props: {}→list; clusterId→describe; artifactId→containing-cluster.
        ClusterForArtifactTool clusterForArtifactTool = new ClusterForArtifactTool(facade);
        DescribeClusterTool describeClusterTool = new DescribeClusterTool(facade);
        ListClustersTool listClustersTool = new ListClustersTool(facade);
        gateway.register(descriptor("get_cluster_info", "mcp/tools/get_cluster_info.schema.json",
                        List.of("clustering-retrieval", "mcp-bounded-response")),
                io.effective.retrieval.mcp.render.RenderDispatch.wrap(
                        input -> {
                            Object err = validateKnownKeys("get_cluster_info", input,
                                    CLUSTER_INFO_KEYS);
                            if (err != null) return err;
                            String clusterId = string(input, "clusterId", "");
                            String artifactId = string(input, "artifactId", "");
                            if (!clusterId.isBlank() && !artifactId.isBlank()) {
                                return invalidParameters("get_cluster_info",
                                        "clusterId and artifactId are mutually exclusive; pass at most one "
                                                + "(none→list, clusterId→describe, artifactId→containing-cluster).");
                            }
                            if (!clusterId.isBlank()) {
                                return describeClusterTool.handle(input);
                            }
                            if (!artifactId.isBlank()) {
                                return clusterForArtifactTool.handle(input);
                            }
                            return listClustersTool.handle(input);
                        },
                        (Object result, io.effective.retrieval.mcp.render.ResponseFormat fmt) ->
                                result instanceof io.effective.retrieval.core.api.model.cluster.ClusterPacket cp
                                        ? new io.effective.retrieval.mcp.render.ClusterPacketRenderer(fmt).render(cp)
                                        : String.valueOf(result),
                        (Object result, Boolean isJson) -> {
                            if (result instanceof Map) return result; // invalid_parameters envelope
                            return isJson
                                    ? io.effective.retrieval.mcp.render.ClusterPacketRenderer.toPayload(
                                            (io.effective.retrieval.core.api.model.cluster.ClusterPacket) result)
                                    : result;
                        }));
        // Feature 176: get_plugin_info merges list_plugins + list_plugin_tools + get_plugin_docs.
        // {}→list; pluginId+includeTools=true→tools; pluginId+sectionId→docs.
        gateway.register(mcpOnlyDescriptor("get_plugin_info", "mcp/tools/get_plugin_info.schema.json",
                        List.of("mcp-plugin-metadata", "mcp-bounded-response")),
                input -> {
                    Object err = validateKnownKeys("get_plugin_info", input, PLUGIN_INFO_KEYS);
                    if (err != null) return err;
                    String pluginId = string(input, "pluginId", "");
                    String sectionId = string(input, "sectionId", "");
                    boolean includeTools = bool(input, "includeTools", false);
                    if (!sectionId.isBlank() && includeTools) {
                        return invalidParameters("get_plugin_info",
                                "sectionId and includeTools are mutually exclusive; pass at most one.");
                    }
                    if (!sectionId.isBlank() && pluginId.isBlank()) {
                        return invalidParameters("get_plugin_info",
                                "sectionId requires pluginId.");
                    }
                    if (includeTools && pluginId.isBlank()) {
                        return invalidParameters("get_plugin_info",
                                "includeTools requires pluginId.");
                    }
                    if (!sectionId.isBlank()) {
                        return docsEnvelope(pluginMetadata.docsResponse(pluginId, sectionId));
                    }
                    // Feature 372 (FR-007): the roster and its discovery diagnostics come from ONE
                    // pass, so they cannot disagree and neither depends on argument evaluation order.
                    // Both keys are DECLARED but not `required` in the outputSchema: ResponseJson
                    // Rule 1 strips empty map entries, so a clean response omits `diagnostics`
                    // entirely -- and a tools-mode response omits `tools` too, since no plugin
                    // declares one today. A schema that required either would misdescribe the only
                    // bytes this tool can currently produce.
                    if (includeTools) {
                        PluginMetadataTools.ToolsResponse tools = pluginMetadata.toolsResponse(pluginId);
                        return Map.of("tools", tools.tools(), "diagnostics", tools.diagnostics());
                    }
                    PluginMetadataTools.RosterResponse roster = pluginMetadata.roster();
                    return Map.of("plugins", roster.plugins(), "diagnostics", roster.diagnostics());
                });
        gateway.register(mcpOnlyDescriptor("quality_report", "mcp/tools/quality_report.schema.json",
                        List.of("mcp-quality", "mcp-bounded-response")),
                input -> {
                    Object err = validateKnownKeys("quality_report", input, QUALITY_REPORT_KEYS);
                    if (err != null) return err;
                    // Feature 265 (FR-007/008/010): projectRoot is now OPTIONAL. An explicit root always
                    // wins (FR-008); a blank/omitted root inherits the bound/auto-bound project, mirroring
                    // the manage_project_index action=inspect facade seam. Nothing bindable → the same
                    // inspect-style not-bound envelope (never throw, never a silent cwd LOC report).
                    String pr = string(input, "projectRoot", "");
                    if (pr.isBlank()) {
                        Path bound = facade.activeRoot();
                        if (bound == null) {
                            return statusPayload(facade.indexStatus(), false);
                        }
                        return qualityReport.report(bound, string(input, "baseRef", "working-tree"));
                    }
                    // Explicit root: honored even when invalid (the report(...) guard yields the stable
                    // "Missing or invalid project_root" error); MUST NOT fall back to the bound project.
                    return qualityReport.report(Path.of(pr), string(input, "baseRef", "working-tree"));
                });
        } // end if (advanced) — describe_artifact_structure, get_cluster_info, get_plugin_info, quality_report
        gateway.register(descriptor("traverse", "mcp/tools/traverse.schema.json"),
                io.effective.retrieval.mcp.render.RenderDispatch.wrap(
                        input -> {
                            // Feature 176: traverse absorbs trace_path (target-mode path query via toArtifactId).
                            Object err = validateKnownKeys("traverse", input, TRAVERSE_KEYS);
                            if (err != null) return err;
                            return facade.traverse(buildTraverseQuery(input));
                        },
                        (Object result, io.effective.retrieval.mcp.render.ResponseFormat fmt) ->
                                result instanceof RetrievalService.TraverseResult tr
                                        ? new io.effective.retrieval.mcp.render.TraverseRenderer(fmt).render(tr)
                                        : String.valueOf(result),
                        (Object result, Boolean isJson) -> {
                            if (result instanceof Map) return result; // invalid_parameters envelope
                            return isJson
                                    ? io.effective.retrieval.mcp.render.TraverseRenderer.toPayload(
                                            (RetrievalService.TraverseResult) result,
                                            runtimeFactory == null ? null : runtimeFactory.edgeTypeRegistry())
                                    : result;
                        }));
        ImpactTool impactTool = new ImpactTool(facade);
        ImpactRegistration.register(gateway, impactTool, facade,
                runtimeFactory == null ? null : runtimeFactory.edgeTypeRegistry());
        if (advanced) { // Feature 182: explain_related (replaces explain_flow) is Advanced-tier.
        ExplainRelatedTool explainTool = new ExplainRelatedTool(facade);
        gateway.register(explainTool.descriptor(), io.effective.retrieval.mcp.render.RenderDispatch.wrapEnvelope(
                explainTool::handle,
                McpServerMain::explainRelatedRender,
                (result, isJson) -> explainRelatedPayload(result, isJson,
                        runtimeFactory == null ? null : runtimeFactory.edgeTypeRegistry())));
        // Feature 176: trace_boundary_flow merges trace_from_entrypoint + trace_from_table.
        // entrypoint→forward navigation; tableName→reverse navigation; the two are mutually exclusive.
        io.effective.retrieval.mcp.tools.TraceFromEntrypointTool traceEntrypointTool =
                new io.effective.retrieval.mcp.tools.TraceFromEntrypointTool(facade);
        io.effective.retrieval.mcp.tools.TraceFromTableTool traceTableTool =
                new io.effective.retrieval.mcp.tools.TraceFromTableTool(facade);
        gateway.register(descriptor("trace_boundary_flow", "mcp/tools/trace_boundary_flow.schema.json",
                        List.of("trace-navigation", "mcp-bounded-response")),
                io.effective.retrieval.mcp.render.RenderDispatch.wrap(
                        input -> {
                            Object err = validateKnownKeys("trace_boundary_flow", input,
                                    TRACE_BOUNDARY_FLOW_KEYS);
                            if (err != null) return err;
                            String entrypoint = string(input, "entrypoint", "");
                            String tableName = string(input, "tableName", "");
                            if (!entrypoint.isBlank() && !tableName.isBlank()) {
                                return invalidParameters("trace_boundary_flow",
                                        "entrypoint and tableName are mutually exclusive; pass exactly one "
                                                + "(entrypoint→forward, tableName→reverse).");
                            }
                            if (entrypoint.isBlank() && tableName.isBlank()) {
                                return invalidParameters("trace_boundary_flow",
                                        "exactly one of entrypoint or tableName is required.");
                            }
                            if (!entrypoint.isBlank()) {
                                return traceEntrypointTool.handle(input);
                            }
                            return traceTableTool.handle(input);
                        },
                        (result, fmt) -> traceBoundaryFlowRender(result, fmt),
                        (result, isJson) -> traceBoundaryFlowPayload(result, isJson)));
        // Feature 176: manage_project_index merges index_project + index_status + switch_project + diagnostics
        // behind a required action enum (inspect|reindex|bind|diagnose). Missing/unknown action is rejected;
        // it MUST NOT default to a destructive action (reindex).
        SwitchProjectTool switchProjectTool = new SwitchProjectTool(facade);
        gateway.register(statusDescriptor("manage_project_index", "mcp/tools/manage_project_index.schema.json"),
                input -> {
                    Object err = validateKnownKeys("manage_project_index", input, MANAGE_PROJECT_INDEX_KEYS);
                    if (err != null) return err;
                    String action = string(input, "action", "");
                    boolean hasForce = input != null && input.containsKey("force");
                    boolean hasVerbose = input != null && input.containsKey("verbose");
                    if (action.isBlank()) {
                        return invalidParameters("manage_project_index",
                                "action is required (inspect|reindex|bind|diagnose|receipts); it does not default.");
                    }
                    if (!MANAGE_PROJECT_INDEX_ACTIONS.contains(action)) {
                        return invalidParameters("manage_project_index",
                                "unknown action '" + action + "'; allowed: inspect|reindex|bind|diagnose|receipts.");
                    }
                    if (!"receipts".equals(action) && input.keySet().stream().anyMatch(RECEIPTS_ONLY_KEYS::contains)) {
                        return invalidParameters("manage_project_index",
                                "path, reason, plugin, cursor and limit are only valid with action=receipts.");
                    }
                    if (hasForce && !"reindex".equals(action)) {
                        return invalidParameters("manage_project_index",
                                "force is only valid with action=reindex.");
                    }
                    if (hasVerbose && !"inspect".equals(action)) {
                        return invalidParameters("manage_project_index",
                                "verbose is only valid with action=inspect.");
                    }
                    String projectRoot = string(input, "projectRoot", "");
                    switch (action) {
                        case "inspect": {
                            RetrievalStatus status = projectRoot.isBlank()
                                    ? facade.indexStatus()
                                    : facade.indexStatus(Path.of(projectRoot));
                            return statusPayload(status, bool(input, "verbose", false));
                        }
                        case "reindex": {
                            if (projectRoot.isBlank()) {
                                return invalidParameters("manage_project_index",
                                        "action=reindex requires projectRoot.");
                            }
                            return statusPayload(facade.indexProject(Path.of(projectRoot),
                                    bool(input, "force", false), integer(input, "freshnessTtlSeconds", 300)));
                        }
                        case "bind": {
                            if (projectRoot.isBlank()) {
                                return invalidParameters("manage_project_index",
                                        "action=bind requires projectRoot.");
                            }
                            return statusPayload(switchProjectTool.handle(input));
                        }
                        case "receipts": {
                            // Feature 533 (US3, contracts/receipts.md): the persisted generation's skip receipts.
                            if (projectRoot.isBlank()) {
                                return invalidParameters("manage_project_index",
                                        "action=receipts requires projectRoot.");
                            }
                            Object limit = input.get("limit");
                            if (limit != null && !(limit instanceof Number n && n.doubleValue() == n.longValue()
                                    && n.longValue() == n.intValue())) { // an int, never wrapped or truncated
                                return invalidParameters("manage_project_index", "limit must be an integer.");
                            }
                            return io.effective.retrieval.core.runtime.index.receipts.SkipReceiptQuery.run(
                                    Path.of(projectRoot), new io.effective.retrieval.core.runtime.index.receipts
                                            .SkipReceiptQuery.Request(nullableString(input, "path"),
                                            nullableString(input, "reason"), nullableString(input, "plugin"),
                                            nullableString(input, "cursor"),
                                            limit == null ? null : ((Number) limit).intValue()));
                        }
                        case "diagnose":
                        default:
                            return Map.of("recoveryHintTypes", new DiagnosticsTool().recoveryHintTypes());
                    }
                });
        // Feature 176: manage_snapshot merges export_snapshot + import_snapshot behind action + snapshotPath.
        ExportSnapshotTool exportSnapshotTool = new ExportSnapshotTool(facade);
        ImportSnapshotTool importSnapshotTool = new ImportSnapshotTool(facade);
        gateway.register(statusDescriptor("manage_snapshot", "mcp/tools/manage_snapshot.schema.json"),
                input -> {
                    Object err = validateKnownKeys("manage_snapshot", input, MANAGE_SNAPSHOT_KEYS);
                    if (err != null) return err;
                    String action = string(input, "action", "");
                    if (action.isBlank() || !MANAGE_SNAPSHOT_ACTIONS.contains(action)) {
                        return invalidParameters("manage_snapshot",
                                "action is required and must be export|import; it does not default.");
                    }
                    String snapshotPath = string(input, "snapshotPath", "");
                    if (snapshotPath.isBlank()) {
                        return invalidParameters("manage_snapshot", "snapshotPath is required.");
                    }
                    Map<String, Object> forwarded = new LinkedHashMap<>();
                    forwarded.put("bundlePath", snapshotPath);
                    if (input != null && input.containsKey("overwrite")) {
                        forwarded.put("overwrite", input.get("overwrite"));
                    }
                    return "export".equals(action)
                            ? exportSnapshotTool.handle(forwarded)
                            : importSnapshotTool.handle(forwarded);
                });
        } // end if (advanced) — explain_related, trace_boundary_flow,
          // manage_project_index, manage_snapshot
        // Feature 177 (FR-007): get_tool_docs is ALWAYS registered (both tiers) — it is the expansion
        // mechanism for the slimmed descriptions and must never be hidden. It documents ALL 30 tools
        // regardless of the active tier (FR-008), reading the tier-independent ToolDocsService catalog.
        GetToolDocsTool getToolDocsTool = new GetToolDocsTool();
        gateway.register(getToolDocsTool.descriptor(), getToolDocsTool::handle);
        // Feature 179 (FR-029): read_cached_result is ALWAYS registered (both tiers), like
        // get_tool_docs, so the read tool is reachable whenever deferral can occur.
        io.effective.retrieval.mcp.madd.MaddConfig maddConfig =
                io.effective.retrieval.mcp.madd.MaddConfig.defaults();
        io.effective.retrieval.mcp.madd.McpResultCache maddCache =
                new io.effective.retrieval.mcp.madd.McpResultCache(maddConfig);
        io.effective.retrieval.mcp.madd.MaddContext maddContext =
                new io.effective.retrieval.mcp.madd.MaddContext(
                        maddCache, maddConfig,
                        () -> facade.indexStatus().artifactGenerationId(),
                        () -> facade.indexStatus().graphGenerationId(),
                        facade::bindingKey);
        gateway.installMadd(maddContext);
        io.effective.retrieval.mcp.tools.ReadCachedResultTool readCachedResultTool =
                new io.effective.retrieval.mcp.tools.ReadCachedResultTool(maddContext, gateway.truncator());
        gateway.register(readCachedResultTool.descriptor(), readCachedResultTool::handle);
        return gateway;
    }

    // Feature 176: deterministic invalid_parameters envelope (matches the gateway's structured error
    // framing, I3). error=invalid_parameters + message naming the offending param(s)/allowed combos + tool.
    private static Map<String, Object> invalidParameters(String tool, String message) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("error", "invalid_parameters");
        payload.put("message", message);
        payload.put("tool", tool);
        return payload;
    }

    // Feature 176 (C2): explicit known-keys validation. Any key NOT in the allow-list (including every
    // removed snake_case alias) returns invalid_parameters — scoped to the consolidated + alias-removed
    // tools in this feature so untouched tools keep their prior lenient behavior (bounds drift).
    private static Object validateKnownKeys(String tool, Map<String, Object> input, Set<String> known) {
        if (input == null || input.isEmpty()) {
            return null;
        }
        for (String key : input.keySet()) {
            if (!known.contains(key)) {
                return invalidParameters(tool,
                        "unknown parameter '" + key + "'; allowed: " + String.join(", ", new TreeSet<>(known)) + ".");
            }
        }
        return null;
    }

    private static final Set<String> CLUSTER_INFO_KEYS = Set.of(
            "clusterId", "artifactId", "cursor", "maxResults", "maxResponseSize", "responseFormat");
    private static final Set<String> PLUGIN_INFO_KEYS = Set.of(
            "pluginId", "sectionId", "includeTools");
    private static final Set<String> QUALITY_REPORT_KEYS = Set.of("projectRoot", "baseRef");
    // Feature 266 (US3): traverse + trace_boundary_flow are MADD-supported, so deliveryPolicy is a valid
    // transport control (read centrally at maddDeliver). It is added to BOTH the inline guard set (so the real
    // handler's inline validateKnownKeys does not reject it) AND the central map, making it consistently valid
    // end-to-end (the prior omission silently rejected a MADD control on the real handler — a latent bug).
    private static final Set<String> TRAVERSE_KEYS = Set.of(
            "fromArtifactId", "toArtifactId", "maxDepth", "maxPaths", "linkTypeFilter",
            "direction", "responseFormat", "maxResponseSize", "deliveryPolicy",
            // Feature 287: opt-in to the `lexical.` cross-tier link tier (default false).
            "includeLexical");
    private static final Set<String> TRACE_BOUNDARY_FLOW_KEYS = Set.of(
            "entrypoint", "method", "tableName", "maxDepth", "cursor", "responseFormat", "maxResponseSize",
            "deliveryPolicy");
    private static final Set<String> MANAGE_PROJECT_INDEX_KEYS = Set.of(
            "action", "projectRoot", "force", "verbose", "freshnessTtlSeconds",
            // Feature 533 (contracts/receipts.md): action=receipts only.
            "path", "reason", "plugin", "cursor", "limit");
    private static final Set<String> MANAGE_PROJECT_INDEX_ACTIONS = Set.of(
            "inspect", "reindex", "bind", "diagnose", "receipts");
    private static final Set<String> RECEIPTS_ONLY_KEYS = Set.of("path", "reason", "plugin", "cursor", "limit");
    private static final Set<String> MANAGE_SNAPSHOT_KEYS = Set.of("action", "snapshotPath", "overwrite");
    private static final Set<String> MANAGE_SNAPSHOT_ACTIONS = Set.of("export", "import");

    // ===== Feature 266 (US3/FR-013..018): the CENTRAL per-tool allowed-key map =====
    // One enforcement chokepoint at callTool → gateway.invoke rejects unknown parameter keys with the SAME
    // invalid_parameters envelope across Groups A (already enforced), B (inline guards converged here), and C
    // (the previously-lenient gap list). query_graph is DELIBERATELY ABSENT: it self-rejects with its distinct
    // graph_query.unknown_parameter code (FR-015) and is the negative lenient control (RC-005). Each tool's set
    // = its actually-read top-level parameter keys (source-verified), plus the cross-cutting keys the transport
    // strips before the handler ever sees them: deliveryPolicy (every MADD-supported tool — read centrally at
    // maddDeliver), detailLevel (describe_artifact_structure — stripped by its inline wrapper), and
    // responseFormat (every RenderDispatch-wrapped tool — stripped by RenderDispatch before delegation).
    // assemble_review_context validates TOP-LEVEL keys only; nested sub-keys remain tool-parsed (lenient).
    private static final Map<String, Set<String>> CENTRAL_ALLOWED_KEYS = buildCentralAllowedKeys();

    /**
     * Feature 377 / ROADMAP {@code #264} (FR-020a/b/c) — the docs-mode envelope.
     *
     * <p>Extracted from the branch above so it is directly drivable with a <b>synthetic</b>
     * {@link PluginMetadataTools.DocsResponse} and needs no live SPI failure (arranging one is
     * unreproducible and was feature 372's round-1 Critical). Package-private, and its test lives in
     * this same package.
     *
     * <p><b>A {@link LinkedHashMap}, not the record and not {@code Map.of}, and both halves matter.</b>
     * {@code ResponseJson} Rule 1 strips empty entries from MAPS only — a record's fields are never
     * stripped, so declaring {@code diagnostics} on {@link PluginMetadataTools.PluginDocSummary} would
     * put {@code "diagnostics":[]} on every healthy response and move every docs-mode golden.
     * {@code Map.of} is order-less and {@code MapOrderCanonicalizer} sorts it by key, which would
     * reorder the four existing fields. A {@code LinkedHashMap} in record-component order plus Rule 1
     * makes a healthy response <b>byte-identical to today's</b>, so this change is invisible on the
     * healthy path and appears only when there is something an agent must know.
     */
    static Object docsEnvelope(PluginMetadataTools.DocsResponse response) {
        PluginMetadataTools.PluginDocSummary summary = response.summary();
        Map<String, Object> envelope = new LinkedHashMap<>();
        envelope.put("pluginId", summary.pluginId());
        envelope.put("sectionId", summary.sectionId());
        envelope.put("found", summary.found());
        envelope.put("content", summary.content());
        envelope.put("diagnostics", response.diagnostics());
        return envelope;
    }

    private static Map<String, Set<String>> buildCentralAllowedKeys() {
        Map<String, Set<String>> m = new java.util.LinkedHashMap<>();
        // --- Group A (already centrally enforced; the existing per-tool sets) ---
        // Group A keeps its inline validateKnownKeys guards as the effective gate; the central set REUSES each
        // tool's inline set constant so the two are identical by construction (FR-014 — no Group-A valid-call
        // behavior change). traverse/trace_boundary's inline sets were extended with deliveryPolicy (a
        // MADD control) so the central set inherits it consistently.
        m.put("get_cluster_info", CLUSTER_INFO_KEYS);
        m.put("get_plugin_info", PLUGIN_INFO_KEYS);
        m.put("quality_report", QUALITY_REPORT_KEYS);
        m.put("traverse", TRAVERSE_KEYS);
        m.put("trace_boundary_flow", TRACE_BOUNDARY_FLOW_KEYS);
        m.put("manage_project_index", MANAGE_PROJECT_INDEX_KEYS);
        m.put("manage_snapshot", MANAGE_SNAPSHOT_KEYS);
        // --- Group B (inline KNOWN_KEYS guards converged onto this central map; value checks stay in-tool) ---
        m.put("read_cached_result", Set.of("resultHandle", "delivery", "maxResponseSize", "include"));
        m.put("assemble_related_context", Set.of(
                "prompt", "seedArtifactIds", "intent", "maxArtifacts", "maxLinks", "maxEvidencePerArtifact",
                "maxResponseSize", "followUpHintLimit", "maxRelationshipPaths", "includeSourceSnippets",
                "includeRankExplanation", "detailLevel", "allowedKinds", "excludedKinds", "deliveryPolicy"));
        m.put("resolve_symbol", Set.of("name", "kind", "limit", "callerTargets", "callerPage", "responseFormat", "deliveryPolicy"));
        m.put("find_unreferenced", Set.of(
                "mode", "linkType", "kind", "module", "path", "limit", "cursor", "productionOnly",
                "deliveryPolicy"));
        m.put("explain_stack_trace", Set.of("stackTrace", "deliveryPolicy"));
        m.put("detect_smells", Set.of(
                "smellKinds", "scope", "maxFindings", "minConfidence", "cursor", "deliveryPolicy"));
        m.put("get_tool_docs", Set.of("toolName", "section"));
        // --- Group C (newly covered: the previously-lenient gap list) ---
        m.put("search_artifacts", Set.of(
                "detailLevel", "includeRankExplanation", "testScope", "kindFilter", "producerFilter",
                "requiredTokens", "prohibitedTokens", "pathFilter", "minScore", "maxResults", "maxResponseSize",
                "maxDepth", "includeFuzzyMatches", "query", "moduleFilter", "cursor", "include",
                // Feature 280: the graph-aware retrieval appendix opt-in. Allow-listed on search_artifacts
                // ONLY (FR-019); without this the post-266 centralUnknownKeyRejection rejects graphExpand
                // with invalid_parameters before the tool ever sees it.
                "graphExpand",
                // Feature 293: the interface→implementation inheritance-hop appendix opt-in (search_artifacts ONLY).
                "implExpand",
                // Feature 295: the BM25 recall floor opt-in (search_artifacts ONLY).
                "recallFloor",
                // Feature 296: the message-bundle role demoter opt-out (search_artifacts ONLY; default ON).
                "roleDemote",
                // Feature 297: the type-rollup member collapse opt-in (search_artifacts ONLY).
                "collapseMembers",
                // Feature 407: the output projection (search_artifacts ONLY; default none).
                "groupBy",
                // Feature 299: the subject-seeded graph expansion opt-in (search_artifacts ONLY).
                "subjectSeed",
                // Feature 309: member-aware subject seeding (search_artifacts ONLY). Extends subjectSeed;
                // a no-op unless subjectSeed and graph/inheritance expansion are also on.
                "memberSeed",
                // Feature 402: subject-anchor promotion (search_artifacts ONLY). Default on since 483; the same
                // trap as 310/311 below — omitting it here answers invalid_parameters before the tool runs.
                "subjectAnchor", "docSink", "bm25Tail",
                // Feature 310: the GRAPH appendix placement strategy name (search_artifacts ONLY).
                // Without this entry the central unknown-key rejection answers invalid_parameters
                // before SearchArtifactsTool is ever reached.
                "appendixPlacement",
                // Feature 311: omitting a control here fails the call with `invalid_parameters`
                // BEFORE the tool is reached, so the tool's own handling is never exercised and the
                // omission reads as a tool bug. Known trap; hit during feature 310.
                "tieBreak", "appendixWindow",
                // Feature 289: the confidence-band floor + MatchPhase exclude set (schema-declared for
                // agent discoverability; without this the central seam would reject both before the tool
                // ever sees them).
                "minConfidence", "phaseFilter",
                // Feature 343: the two calls-facet widen controls. Same trap as every entry above —
                // omitting one fails the call with `invalid_parameters` BEFORE SearchArtifactsTool is
                // reached, so a schema-only wiring reads as a tool bug at runtime.
                "includeMentions", "includeMay",
                // Feature 384: the verbose-query guard's escape hatch. Same trap again, and it caught
                // this feature: the schema declared `queryMode` and the tool parsed it, but until this
                // line existed the central unknown-key rejection answered `invalid_parameters` before
                // SearchArtifactsTool was reached — so the escape hatch would have shipped
                // undiscoverable AND unusable, advertised in the schema and refused at the gateway.
                "queryMode",
                "responseFormat", "deliveryPolicy")); // RenderDispatch-wrapped + MADD-supported; include = Feature-179.
        m.put("get_artifact", Set.of("artifactId", "responseFormat")); // RenderDispatch-wrapped.
        m.put("search_source", Set.of(
                "projectRoot", "detailLevel", "query", "maxResults", "maxResponseSize", "maxContextLines",
                "maxLineLength", "pathPrefix", "pathGlob", "extension", "include",
                "deliveryPolicy")); // MADD-supported; include = Feature-179 section-retention.
        m.put("get_architecture", Set.of("projectRoot"));
        m.put("get_test_coverage", Set.of("detailLevel", "artifactId", "projectRoot", "cursor", "deliveryPolicy"));
        m.put("assemble_fix_context", Set.of(
                "detailLevel", "artifactId", "projectRoot", "tokenBudget", "intent", "include",
                "deliveryPolicy")); // MADD-supported; include = Feature-179 section-retention.
        // assemble_review_context: TOP-LEVEL keys only (nested sub-keys remain tool-parsed/lenient).
        m.put("assemble_review_context", Set.of(
                "role", "targets", "fragments", "controls", "execution", "cursor", "projectRoot", "claims"));
        m.put("check_facts", Set.of("claims", "responseFormat"));
        m.put("get_code_fragment", Set.of("artifactId", "projectRoot", "evidenceIndex", "contextLines"));
        m.put("validate_refactoring", Set.of(
                "artifactId", "changeType", "newName", "newSignature", "newPath", "includeInferred",
                "projectRoot"));
        m.put("recommend_tests", Set.of(
                "artifactIds", "includeExtended", "maxTestsPerTier", "projectRoot", "cursor",
                "deliveryPolicy")); // MADD-supported; legacy cursor is accepted but does not resume.
        m.put("describe_artifact_structure", Set.of(
                "detailLevel", "artifactId", "maxSections", "maxItemsPerSection", "maxOutgoingLinks",
                "maxIncomingLinks", "maxResponseSize", "includeRelationships",
                "responseFormat", "deliveryPolicy")); // detailLevel stripped by wrapper; wrapped + MADD.
        m.put("impact", Set.of(
                "detailLevel", "maxResults", "maxResponseSize", "maxDepth", "artifactId", "cursor", "include",
                "responseFormat", "deliveryPolicy",
                // Feature 531: the two new origin modes and the diff-seed arguments.
                "artifactIds", "seedsFromDiff", "baseRef", "headRef", "diffPaths",
                // Feature 287: opt-in to the `lexical.` cross-tier link tier (default false).
                "includeLexical",
                // Feature 343: the two calls-facet widen controls, allow-listed on `impact` as well as on
                // `search_artifacts` — both are flagship `calls` walks and each tool has its own list, so
                // wiring only one is the FR-009/SC-007 parity gap.
                "includeMentions", "includeMay",
                // Feature 490 (FR-013a): admit import-only type-reference links (defaultWalk=exclude).
                "includeImportOnly")); // RenderDispatch-wrapped + MADD-supported; include = Feature-179.
        m.put("explain_related", Set.of(
                "from", "to", "style", "maxDepth", "allowedLinkTypes", "maxPaths", "direction",
                "responseFormat")); // RenderDispatch-wrapped.
        return Map.copyOf(m);
    }

    /**
     * Feature 266 (US3) — the set of tool names that route through the central unknown-key seam. Public so the
     * FR-017 coverage guard tests (in retrieval-mcp AND the cross-module retrieval-tests contract suite) can
     * assert the exact in-scope set (locking the contract; query_graph is deliberately absent — it keeps its
     * distinct code).
     */
    public static Set<String> centralUnknownKeyTools() {
        return CENTRAL_ALLOWED_KEYS.keySet();
    }

    /**
     * Feature 266 (US3) — the centrally-allowed key set for {@code tool}, or null if the tool is out of scope.
     * Public so the FR-016 schema-key-driven acceptance guard can assert each tool accepts every allowed key.
     */
    public static Set<String> allowedKeysFor(String tool) {
        return CENTRAL_ALLOWED_KEYS.get(tool);
    }

    /**
     * Feature 266 (US3/FR-013/FR-014/FR-016/FR-018) — the CENTRAL unknown-parameter check, run at the dispatch
     * chokepoint before {@code gateway.invoke}. Returns the {@code invalid_parameters} envelope (offending key
     * named, allowed keys sorted, tool identified) for the FIRST unknown key, in deterministic key order; or
     * null when the tool is out of scope, the arg map is empty/absent, or every key is allowed. query_graph is
     * out of scope here (it self-rejects with its own code, FR-015).
     */
    private static Map<String, Object> centralUnknownKeyRejection(String tool, Map<String, Object> arguments) {
        Set<String> allowed = CENTRAL_ALLOWED_KEYS.get(tool);
        if (allowed == null || arguments == null || arguments.isEmpty()) {
            return null;
        }
        // Deterministic: examine keys in sorted order so the FIRST reported unknown key is stable.
        for (String key : new TreeSet<>(arguments.keySet())) {
            if (!allowed.contains(key)) {
                return invalidParameters(tool,
                        "unknown parameter '" + key + "'; allowed: "
                                + String.join(", ", new TreeSet<>(allowed)) + ".");
            }
        }
        return null;
    }

    // Feature 176: trace_boundary_flow render/payload dispatch handles BOTH branch result types
    // (EntrypointTraceResult / TableTraceResult) plus the invalid_parameters Map envelope.
    private static String traceBoundaryFlowRender(Object result, io.effective.retrieval.mcp.render.ResponseFormat fmt) {
        if (result instanceof io.effective.retrieval.core.runtime.trace.EntrypointTraceResult e) {
            return new io.effective.retrieval.mcp.render.TraceFromEntrypointRenderer(fmt).render(e);
        }
        if (result instanceof io.effective.retrieval.core.runtime.trace.TableTraceResult t) {
            return new io.effective.retrieval.mcp.render.TraceFromTableRenderer(fmt).render(t);
        }
        return String.valueOf(result);
    }

    private static Object traceBoundaryFlowPayload(Object result, boolean isJson) {
        if (result instanceof Map) {
            return result; // invalid_parameters envelope
        }
        if (!isJson) {
            return result;
        }
        if (result instanceof io.effective.retrieval.core.runtime.trace.EntrypointTraceResult e) {
            return io.effective.retrieval.mcp.tools.TraceFromEntrypointTool.toPayload(e);
        }
        if (result instanceof io.effective.retrieval.core.runtime.trace.TableTraceResult t) {
            return io.effective.retrieval.mcp.tools.TraceFromTableTool.toPayload(t);
        }
        return result;
    }

    // Feature 182: explain_related render/payload dispatch handles BOTH result types — the any→any
    // ProofTrace (with to) and the forward-flow FlowExplanationResult (no to) — plus the
    // invalid_parameters Map envelope. The forward-flow case carries the former explain_flow shape.
    private static Map<String, Object> explainRelatedRender(Object result, io.effective.retrieval.mcp.render.ResponseFormat fmt) {
        if (result instanceof io.effective.retrieval.core.runtime.explain.ProofTrace trace) {
            return new RenderedProof(trace, fmt);
        }
        String text = result instanceof io.effective.retrieval.core.api.model.FlowExplanationResult flow
                ? new io.effective.retrieval.mcp.render.ExplainFlowRenderer(fmt).render(flow) : String.valueOf(result);
        return io.effective.retrieval.mcp.render.RenderDispatch.envelope(text, fmt);
    }

    private static Object explainRelatedPayload(Object result, boolean isJson,
            io.effective.retrieval.core.runtime.schema.EdgeTypeRegistry registry) {
        if (result instanceof Map) {
            return result; // invalid_parameters envelope
        }
        if (!isJson) {
            return result;
        }
        if (result instanceof io.effective.retrieval.core.runtime.explain.ProofTrace trace) {
            return ExplainRelatedTool.toPayload(trace, registry);
        }
        if (result instanceof io.effective.retrieval.core.api.model.FlowExplanationResult flow) {
            // FR-004 / SC-007: the forward-flow special case carries the former explain_flow payload verbatim.
            return io.effective.retrieval.mcp.tools.ExplainFlowTool.toPayload(flow);
        }
        return result;
    }

    private static void handleFrame(OutputStream out, Frame frame, McpToolGateway gateway,
                                    CallTraceRecorder recorder) {
        JsonNode request;
        try {
            request = JSON.readTree(frame.body());
        } catch (IOException ex) {
            writeError(out, null, -32700, "Parse error: malformed JSON", frame.transport());
            return;
        }
        JsonNode id = request.get("id");
        if (!request.isObject() || !request.path("jsonrpc").asText("").equals("2.0")
                || !request.hasNonNull("method")) {
            writeError(out, id, -32600, "Invalid JSON-RPC request", frame.transport());
            return;
        }
        String method = request.path("method").asText();
        boolean notification = id == null;
        try {
            Object result = switch (method) {
                case "initialize" -> initializeResult(gateway, recorder);
                case "notifications/initialized" -> null;
                case "tools/list" -> Map.of("tools", toMcpToolDefinitions(gateway.descriptors()));
                case "tools/call" -> callTool(request.path("params"), gateway, recorder);
                default -> throw new JsonRpcException(-32601, "Method not found: " + method);
            };
            if (!notification && !"notifications/initialized".equals(method)) {
                writeResponse(out, id, result, frame.transport());
            }
        } catch (JsonRpcException ex) {
            if (!notification) {
                writeError(out, id, ex.code(), ex.getMessage(), frame.transport());
            }
        } catch (IllegalArgumentException ex) {
            if (!notification) {
                writeError(out, id, -32602, ex.getMessage(), frame.transport());
            }
        } catch (RuntimeException ex) {
            if (!notification) {
                writeError(out, id, -32603, ex.getMessage(), frame.transport(),
                        ex instanceof io.effective.retrieval.core.runtime.index.IndexAttemptFailure attempt
                                ? attempt.diagnostic() : null);
            }
        }
    }

    private static Object callTool(JsonNode params, McpToolGateway gateway, CallTraceRecorder recorder) {
        if (!params.isObject() || !params.hasNonNull("name")) {
            throw new JsonRpcException(-32602, "Invalid params: tools/call requires name");
        }
        Map<String, Object> arguments = Map.of();
        if (params.has("arguments") && !params.path("arguments").isNull()) {
            if (!params.path("arguments").isObject()) {
                throw new JsonRpcException(-32602, "Invalid params: arguments must be an object");
            }
            arguments = JSON.convertValue(params.path("arguments"), new TypeReference<>() {
            });
        }
        String toolName = params.path("name").asText();
        // Feature 370 (FR-002, FR-008): the start timestamp is read ONLY when tracing is enabled,
        // so durationMs is the true call interval without a clock read on the disabled path.
        boolean tracing = recorder != null && recorder.enabled();
        long startedAt = tracing ? recorder.now() : 0L;
        try {
            // Feature 266 (US3): the CENTRAL unknown-parameter seam. Reject an unknown top-level key with the
            // consistent invalid_parameters envelope BEFORE gateway.invoke, for every in-scope tool (Groups
            // A+B+C). query_graph is out of scope (it self-rejects with graph_query.unknown_parameter, FR-015).
            // A valid call (all keys known) is unaffected (FR-014); an empty/absent arg map never rejects
            // (FR-018). The rejection is wrapped as a normal tool-call result (same content[].text framing).
            // Feature 370 (FR-006): an unregistered tool is also "rejected before execute" -- the
            // agent asked for something that does not exist, which is a different fact about the
            // agent than a tool that ran and failed. Recorded here; control flow is untouched, so
            // the response stays byte-identical.
            if (tracing && gateway.descriptorFor(toolName).isEmpty()) {
                // The NAME is not recorded: an unregistered name is arbitrary caller text -- it can
                // be a path, an identifier, or megabytes of anything -- and it would be the one
                // unbounded field on an entry. Counted, never recorded, exactly like an undeclared
                // parameter key (FR-013).
                TraceHook.record(recorder, true, TraceEntry.UNREGISTERED_TOOL, arguments,
                        TraceEntry.OUTCOME_REJECTED, "unknown_tool", startedAt, 0L, false,
                        gateway::traceGenerationOrNull);
                tracing = false; // already recorded; the catch arms must not record it twice
            }
            Map<String, Object> unknownKeyRejection = centralUnknownKeyRejection(toolName, arguments);
            if (unknownKeyRejection != null) {
                // FR-006: rejected BEFORE the tool ran; distinct from a tool that ran and failed.
                TraceHook.record(recorder, tracing, toolName, arguments, TraceEntry.OUTCOME_REJECTED,
                        "invalid_parameters", startedAt, 0L, false, gateway::traceGenerationOrNull);
                return wrapToolCallResult(unknownKeyRejection);
            }
            // Feature 179 (R1): the MADD byte seam. transportResult rewrites trace_path/status tools
            // AFTER the gateway returns, so the canonical object MUST be captured here (post-rewrite),
            // serialized ONCE via ResponseJson, sized, and either delivered directly (with relocated
            // hard truncation) or cached behind a handle + a small deferred envelope.
            // Feature 188 (D8/PC-1): canonicalize map ORDER here, BEFORE the MADD/truncation decision,
            // so oversize-truncated McpBoundedToolResponse previews slice already-canonical maps
            // (Jackson serializes that record natively — past the pass-0 tree walk inside toJson).
            // ResponseJson.toJson re-canonicalizes idempotently → the 179 byte-seam invariant
            // (direct == cached == full-fetch bytes) is unchanged.
            Object raw = transportResult(toolName, gateway.invoke(toolName, arguments));
            Object canonical = io.effective.retrieval.core.runtime.output.MapOrderCanonicalizer.canonicalize(raw);
            Object delivered = maddDeliver(toolName, canonical, arguments, gateway, raw);
            if (tracing) {
                // Every argument is computed INSIDE the guard: evaluating them for a disabled
                // trace would serialize the canonical result on every call of every untraced
                // server (FR-008).
                TraceHook.record(recorder, true, toolName, arguments, TraceEntry.OUTCOME_OK, null,
                        startedAt, TraceHook.serializedSize(canonical),
                        TraceHook.isDeferred(delivered), gateway::traceGenerationOrNull);
            }
            return wrapToolCallResult(delivered);
        } catch (IllegalArgumentException ex) {
            TraceHook.record(recorder, tracing, toolName, arguments, TraceEntry.OUTCOME_TOOL_ERROR,
                    "invalid_argument", startedAt, 0L, false, gateway::traceGenerationOrNull);
            throw new JsonRpcException(-32602, ex.getMessage());
        } catch (RuntimeException ex) {
            TraceHook.record(recorder, tracing, toolName, arguments, TraceEntry.OUTCOME_TOOL_ERROR,
                    "tool_exception", startedAt, 0L, false, gateway::traceGenerationOrNull);
            throw ex;
        }
    }

    /**
     * Feature 179 (R1 / FR-002–FR-010): the MADD delivery seam. For a MADD-supported tool with an
     * installed cache, apply delivery policy with the original stamp. Otherwise apply hard truncation (moved out of
     * {@code McpToolGateway.invoke}), preserving pre-MADD direct framing byte-for-byte.
     */
    private static Object maddDeliver(String toolName, Object canonical, Map<String, Object> arguments,
                                      McpToolGateway gateway, Object raw) {
        var descriptor = gateway.descriptorFor(toolName).orElse(null);
        if (descriptor == null) {
            return canonical; // unknown descriptor (e.g. status tools without a bound) — pass through.
        }
        io.effective.retrieval.mcp.madd.MaddDeliveryDecision decision =
                io.effective.retrieval.mcp.madd.MaddDeliveryDecision.isSupported(toolName)
                        ? gateway.deliveryDecision()
                        : null;
        if (decision == null) {
            // Not MADD-supported (or MADD not installed): apply the relocated hard truncation directly.
            // Canonicalization copies maps. The unflattened proof still carries its immutable trace.
            return gateway.truncator().enforce(descriptor, raw instanceof RenderedProof ? raw : canonical, arguments);
        }
        boolean autoDefault = !"get_test_coverage".equals(toolName) && gateway.maddContext().config().autoDefaultEnabled();
        Object rawPolicy = arguments == null ? null : arguments.get("deliveryPolicy");
        io.effective.retrieval.mcp.madd.DeliveryPolicy policy =
                io.effective.retrieval.mcp.madd.DeliveryPolicy.resolve(
                        rawPolicy == null ? null : String.valueOf(rawPolicy), autoDefault);
        if (raw instanceof StampedPayload page && page.stamp == null) {
            return gateway.truncator().enforce(descriptor, canonical, arguments);
        }
        return decision.deliver(toolName, canonical, descriptor, policy,
                raw instanceof StampedPayload page ? page.stamp : null);
    }

    /**
     * Wraps a tool-call result in the MCP 2024-11-05 protocol envelope.
     *
     * <p>Per spec FR-001 / FR-002, every {@code tools/call} response MUST carry the payload
     * as a JSON-serialized string inside {@code result.content[0].text}. This applies to
     * every tool without per-tool exception; CLI behavior is unaffected because CLI does not
     * go through this envelope.
     *
     * @param result the raw tool result (Map, List, scalar, or {@link McpBoundedToolResponse})
     * @return the MCP-wrapped result map: {@code {content: [{type: "text", text: <json>}]}}
     */
    private static Object wrapToolCallResult(Object result) {
        String text;
        try {
            // 130 (T016, C2 gate): compact ONLY the tool payload via the shared ResponseJson choke
            // point (Rule 3 hoist + Rule 1 null/empty omission). The outer JSON-RPC frame built by
            // writeResponse/writeJson is NEVER compacted — only this content[].text string is.
            text = ResponseJson.toJson(result);
        } catch (Throwable ex) {
            // Catch Throwable (not just Exception) so cyclic object graphs, deeply nested
            // tool results, or self-references that trigger StackOverflowError do not
            // propagate as uncaught errors and crash the server process.
            text = String.valueOf(result);
        }
        // Feature 188 (FR-005): deliberate insertion-ordered literals — Map.of iteration order is
        // per-JVM (ImmutableCollections salt), which made the frame's type/text key order vary
        // across server launches.
        Map<String, Object> item = new java.util.LinkedHashMap<>();
        item.put("type", "text");
        item.put("text", text);
        Map<String, Object> envelope = new java.util.LinkedHashMap<>();
        envelope.put("content", List.of(item));
        return envelope;
    }

    private static Object transportResult(String toolName, Object result) {
        // 053: trace_path was wrapped through RenderDispatch's jsonAdapter; with Feature 176 it is
        // absorbed into traverse. Contract/test fixtures that register facade.tracePath(...) directly
        // under a custom gateway still expect the Map envelope.
        if ("trace_path".equals(toolName) && result instanceof RetrievalService.TracePathResult trace) {
            return io.effective.retrieval.mcp.render.TracePathRenderer.toPayload(trace, null);
        }
        // Status tools may return RetrievalStatus directly when a custom gateway (e.g., contract/test
        // fixtures) registers handlers without going through the statusPayload(...) helper. Convert here
        // so the wire envelope always carries a JSON-serializable Map.
        if (("index_project".equals(toolName) || "index_status".equals(toolName)
                || "manage_project_index".equals(toolName))
                && result instanceof RetrievalStatus status) {
            return statusPayload(status);
        }
        return result;
    }

    private static List<Map<String, Object>> toMcpToolDefinitions(List<PluginToolDescriptor> descriptors) {
        return descriptors.stream()
                .map(descriptor -> {
                    Map<String, Object> tool = new LinkedHashMap<>();
                    tool.put("name", descriptor.name());
                    if (descriptor.description() != null && !descriptor.description().isBlank()) {
                        tool.put("description", descriptor.description());
                    }
                    // Feature 177 (FR-002/FR-004): serve-time projection drops human-prose `description`
                    // annotations from the inputSchema while preserving every validation-bearing keyword.
                    // Conformance: MCP types inputSchema as {type, properties?, required?}, so a
                    // root `definitions` is outside the declared type and a $ref into it dangles for
                    // any spec-faithful client. Inline it; `type` and `oneOf` are left alone.
                    tool.put("inputSchema", ToolsListRefInliner.inline(
                            stripSchemaDescriptions(loadInputSchema(descriptor.inputSchemaRef()))));
                    return tool;
                })
                .toList();
    }

    private static Object loadInputSchema(String schemaRef) {
        if (schemaRef == null || schemaRef.isBlank()) {
            return Map.of("type", "object");
        }
        try (InputStream input = McpServerMain.class.getClassLoader().getResourceAsStream(schemaRef)) {
            if (input == null) {
                return Map.of("type", "object");
            }
            JsonNode schema = JSON.readTree(input).path("inputSchema");
            if (!schema.isObject()) {
                return Map.of("type", "object");
            }
            return JSON.convertValue(schema, Object.class);
        } catch (IOException ex) {
            return Map.of("type", "object");
        }
    }

    /**
     * Feature 177 (FR-002/FR-004, FIX 2): deterministic serve-time projection that removes the human-prose
     * {@code "description"} ANNOTATION from a JSON-Schema tree while preserving every validation-bearing
     * keyword ({@code type}/{@code enum}/{@code required}/property names/{@code items}/{@code default}/etc.).
     *
     * <p>Annotation vs. property name: a {@code "description"} key is stripped only when it sits in ANNOTATION
     * position — i.e. it is NOT a child of a {@code properties} map. When walking a {@code properties} object we
     * recurse into its child VALUES (each child key is a parameter NAME, never an annotation), so a legitimate
     * parameter literally named {@code description} (e.g. {@code properties.description = {type:string}})
     * SURVIVES the projection. JSON-Schema {@code description} is a non-validating annotation, so dropping it
     * never changes which instances validate (SC-006). Rebuilds into {@code LinkedHashMap} preserving sibling
     * insertion order → byte-deterministic output.
     */
    static Object stripSchemaDescriptions(Object schema) {
        if (schema instanceof Map<?, ?> map) {
            Map<String, Object> out = new LinkedHashMap<>();
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                String key = String.valueOf(entry.getKey());
                Object value = entry.getValue();
                // Drop a `description` annotation (a sibling key whose value is a prose string) — but NEVER a
                // `description` key that is itself a parameter name; those live one level down under `properties`
                // and are reached via the `properties` recursion below, not here.
                if ("description".equals(key) && value instanceof String) {
                    continue;
                }
                if ("properties".equals(key) && value instanceof Map<?, ?> properties) {
                    // Each child key here is a PARAMETER NAME; preserve the keys verbatim and only project
                    // each parameter's VALUE schema (so a param named "description" is preserved).
                    Map<String, Object> projectedProps = new LinkedHashMap<>();
                    for (Map.Entry<?, ?> prop : properties.entrySet()) {
                        projectedProps.put(String.valueOf(prop.getKey()), stripSchemaDescriptions(prop.getValue()));
                    }
                    out.put(key, projectedProps);
                } else {
                    out.put(key, stripSchemaDescriptions(value));
                }
            }
            return out;
        }
        if (schema instanceof List<?> list) {
            List<Object> out = new java.util.ArrayList<>(list.size());
            for (Object element : list) {
                out.add(stripSchemaDescriptions(element));
            }
            return out;
        }
        return schema;
    }

    private static RetrievalService.TraverseQuery buildTraverseQuery(java.util.Map<String, Object> input) {
        // Feature 176 (FR-013): canonical camelCase keys only; snake_case aliases removed.
        // maxDepth defaults to 0 here so the service can detect "caller did not override" and apply
        // the C3 target-mode depth-20 envelope; the service clamps 0 → TRAVERSE_DEFAULT_MAX_DEPTH.
        String from = string(input, "fromArtifactId", "");
        String to = string(input, "toArtifactId", "");
        int depth = intOrDefault(input, "maxDepth", 0);
        int maxPaths = intOrDefault(input, "maxPaths",
                RetrievalService.TRAVERSE_DEFAULT_MAX_PATHS);
        java.util.Set<String> linkFilter = stringSet(input, "linkTypeFilter");
        String dirRaw = string(input, "direction", "forward");
        RetrievalService.TraverseDirection dir;
        try {
            dir = RetrievalService.TraverseDirection.valueOf(dirRaw.toUpperCase(java.util.Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            dir = RetrievalService.TraverseDirection.FORWARD;
        }
        boolean includeLexical = bool(input, "includeLexical", false);
        return new RetrievalService.TraverseQuery(from,
                to.isBlank() ? null : to, depth, maxPaths, linkFilter, dir, includeLexical);
    }

    @SuppressWarnings("unchecked")
    private static java.util.Set<String> stringSet(java.util.Map<String, Object> input, String primaryKey) {
        Object raw = input == null ? null : input.get(primaryKey);
        if (raw instanceof java.util.Collection<?> c) {
            java.util.Set<String> out = new java.util.LinkedHashSet<>();
            for (Object o : c) {
                if (o != null) out.add(o.toString());
            }
            return out;
        }
        return java.util.Set.of();
    }

    private static int intOrDefault(java.util.Map<String, Object> input,
                                    String primaryKey, int defaultValue) {
        Object raw = input == null ? null : input.get(primaryKey);
        if (raw instanceof Number n) return n.intValue();
        if (raw instanceof String s && !s.isBlank()) {
            try { return Integer.parseInt(s.trim()); }
            catch (NumberFormatException ignored) { return defaultValue; }
        }
        return defaultValue;
    }


    private static final int DIAGNOSTICS_CAP = 30;

    /** Feature 134: action tools (index_project/switch_project) and the custom-gateway fallback keep the
     *  FULL payload; only the index_status handler opts into the concise default. */
    private static Map<String, Object> statusPayload(RetrievalStatus status) {
        return statusPayload(status, true);
    }

    /**
     * Feature 134: {@code verbose=false} (the index_status default) returns a CONCISE payload — the status
     * scalars + {@code diagnosticCount} + a compact {@code summaryCounts} object — omitting the heavy
     * {@code diagnostics[]} samples and the verbose {@code validationSummary}. {@code verbose=true} restores
     * the pre-134 full payload. Routine status polls were 16-17 KB because the full detail was always
     * embedded; this extends the 083 concise/verbose ergonomics to the status surface.
     */
    static Map<String, Object> statusPayload(RetrievalStatus status, boolean verbose) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("state", status.state() == null ? status.freshness() : status.state());
        payload.put("projectRoot", status.projectRoot());
        payload.put("jobId", status.jobId());
        payload.put("artifactGenerationId", status.artifactGenerationId());
        payload.put("graphGenerationId", status.graphGenerationId());
        payload.put("freshness", status.freshness());
        payload.put("requestedAt", status.requestedAt() == null ? null : status.requestedAt().toString());
        payload.put("startedAt", status.startedAt() == null ? null : status.startedAt().toString());
        payload.put("completedAt", status.completedAt() == null ? null : status.completedAt().toString());
        payload.put("queuePosition", status.queuePosition());
        payload.put("timeInStateSeconds", status.timeInStateSeconds());
        List<Diagnostic> allDiagnostics = status.diagnostics();
        payload.put("diagnosticCount", allDiagnostics.size());
        // Feature 345 (T040, FR-026 conditional clause): first-class OUTSIDE the verbose branch, because
        // concise omits diagnostics[] entirely — a violation that lived only there would leave a routine
        // poll showing freshness INVALID and a count, with no way to learn what the violation was. Null
        // (an explicit key) when no verdict exists; the key names are pinned here and the CLI reuses
        // this exact projection.
        payload.put("coverageViolation",
                io.effective.retrieval.mcp.render.CoverageViolationPayload.of(allDiagnostics));
        // Feature 345 (T061, FR-019/FR-022/FR-026/FR-038): UNCONDITIONAL and OUTSIDE the verbose branch
        // and the `terminal` gate below. Both projections publish a non-empty absent form (the literal
        // UNKNOWN) rather than null, because the shared Rule-1 pass strips nulls and an omitted key
        // reads as "fine" — the one rendering of UNKNOWN that SC-009 forbids.
        payload.put("completeness",
                io.effective.retrieval.mcp.render.CompletenessPayload.of(status.completeness()));
        payload.put("censusSummary",
                io.effective.retrieval.mcp.render.CensusSummaryPayload.of(status.censusSummary()));
        boolean terminal = "SUCCEEDED".equals(status.state());
        if (verbose) {
            payload.put("diagnostics", filteredDiagnosticPayloads(allDiagnostics));
            payload.put("validationSummary", terminal ? validationSummaryPayload(status.validationSummary()) : null);
        } else {
            payload.put("summaryCounts", terminal ? summaryCountsPayload(status.validationSummary()) : null);
        }
        return payload;
    }

    /**
     * Feature 134: the compact scalar counts an operator needs from a routine status poll. Null when there
     * is no terminal validation summary. The nullable graph/dropped link counts (legacy manifest) are
     * stored as-is (the Map tolerates nulls; the wire path compacts them away).
     */
    private static Map<String, Object> summaryCountsPayload(IndexingValidationSummary summary) {
        if (summary == null) {
            return null;
        }
        Map<String, Object> counts = new LinkedHashMap<>();
        counts.put("artifactCount", summary.artifactCount());
        counts.put("artifactKindCount", summary.artifactKindCounts().size());
        counts.put("generatedLinkCount", summary.generatedLinkCount());
        counts.put("graphLinkCount", summary.graphLinkCount());
        counts.put("droppedLinkCount", summary.droppedLinkCount());
        counts.put("elapsedMillis", summary.elapsedMillis());
        counts.put("activePluginCount", summary.activePlugins().size());
        counts.put("truncated", summary.truncated());
        return counts;
    }

    /**
     * Filters diagnostics per FR-009: retain all ERROR-severity entries (oldest first),
     * then fill remaining slots up to {@link #DIAGNOSTICS_CAP} with WARN-severity entries.
     * INFO diagnostics are always excluded from the payload.
     */
    private static List<Map<String, Object>> filteredDiagnosticPayloads(List<Diagnostic> diagnostics) {
        List<Diagnostic> errors = diagnostics.stream()
                .filter(d -> d.severity() == io.effective.retrieval.core.api.model.DiagnosticSeverity.ERROR)
                .toList();
        List<Diagnostic> warns = diagnostics.stream()
                .filter(d -> d.severity() == io.effective.retrieval.core.api.model.DiagnosticSeverity.WARN)
                .toList();
        List<Diagnostic> filtered = new java.util.ArrayList<>();
        filtered.addAll(errors.stream().limit(DIAGNOSTICS_CAP).toList());
        int remaining = DIAGNOSTICS_CAP - filtered.size();
        if (remaining > 0) {
            filtered.addAll(warns.stream().limit(remaining).toList());
        }
        return filtered.stream()
                .map(McpServerMain::diagnosticPayload)
                .toList();
    }

    private static Map<String, Object> diagnosticPayload(Diagnostic diagnostic) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("code", truncate(diagnostic.code(), 128));
        payload.put("severity", diagnostic.severity());
        payload.put("message", truncate(diagnostic.message(), 512));
        payload.put("affectedArtifactIds", diagnostic.affectedArtifactIds().stream()
                .limit(100)
                .map(value -> truncate(value, 512))
                .toList());
        payload.put("sourceLocation", truncate(diagnostic.sourceLocation(), 4096));
        payload.put("recommendedAction", truncate(diagnostic.recommendedAction(), 512));
        payload.put("generationId", truncate(diagnostic.generationId(), 128));
        payload.put("producer", truncate(diagnostic.producer(), 128));
        // Feature 345 (T040): a blanket `details` key here is REFUTED, not deferred. `details` is a
        // free-form map any plugin populates, and this repo's own fixture proves the hazard is real —
        // ValidationSummaryEntrypointTest indexes a diagnostic whose details carry a secret token and a
        // private key and asserts the served payload does not contain them. There is no redaction on
        // this path, so publishing every diagnostic's details would ship a credential leak. The coverage
        // violation's structured details still reach the wire, through the key-ALLOW-LISTED
        // `coverageViolation` object, whose contents come from one core-owned producer.
        return payload;
    }

    private static Map<String, Object> validationSummaryPayload(IndexingValidationSummary summary) {
        if (summary == null) {
            return null;
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("generationId", truncate(summary.generationId(), 128));
        payload.put("artifactGenerationId", truncate(summary.artifactGenerationId(), 128));
        payload.put("graphGenerationId", truncate(summary.graphGenerationId(), 128));
        payload.put("freshness", summary.freshness().name());
        payload.put("elapsedMillis", summary.elapsedMillis());
        payload.put("activePlugins", summary.activePlugins().stream()
                .limit(100)
                .map(value -> truncate(value, 128))
                .toList());
        payload.put("artifactCount", summary.artifactCount());
        payload.put("artifactKindCounts", integerMap(summary.artifactKindCounts(), 100, 128));
        // Feature 112: unambiguous link totals. generated = producer-emitted; graph = navigable snapshot
        // (null only for a legacy manifest); dropped = generated - graph (null when graph is null).
        payload.put("generatedLinkCount", summary.generatedLinkCount());
        payload.put("graphLinkCount", summary.graphLinkCount());
        payload.put("droppedLinkCount", summary.droppedLinkCount());
        payload.put("linkCountReason", summary.linkCountReason());
        payload.put("linkTypeCounts", integerMap(summary.linkTypeCounts(), 100, 128));
        payload.put("diagnosticCounts", integerMap(summary.diagnosticCounts(), 100, 128));
        payload.put("diagnosticSummaries", summary.diagnosticSummaries().stream()
                .limit(100)
                .map(McpServerMain::diagnosticSummaryPayload)
                .toList());
        payload.put("pluginStatuses", summary.pluginStatuses().stream()
                .limit(100)
                .map(McpServerMain::pluginStatusPayload)
                .toList());
        payload.put("rootOriginCounts", integerMap(summary.rootOriginCounts(), 100, 128));
        payload.put("truncated", summary.truncated());
        payload.put("truncation", truncationPayload(summary.truncation()));
        payload.put("followUpHints", summary.followUpHints().stream()
                .limit(10)
                .map(value -> truncate(value, 256))
                .toList());
        return payload;
    }

    private static Map<String, Object> diagnosticSummaryPayload(
            io.effective.retrieval.core.api.model.DiagnosticSummary summary
    ) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("code", truncate(summary.code(), 128));
        payload.put("sampledCount", summary.sampledCount());
        payload.put("omittedCount", summary.omittedCount());
        payload.put("totalCount", summary.totalCount());
        return payload;
    }

    private static Map<String, Object> pluginStatusPayload(IndexingValidationSummary.PluginStatusSummary status) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("pluginId", truncate(status.pluginId(), 128));
        payload.put("version", truncate(status.version(), 128));
        payload.put("runStatus", truncate(status.runStatus(), 64));
        payload.put("artifactCount", status.artifactCount());
        payload.put("linkCount", status.linkCount());
        payload.put("diagnosticCount", status.diagnosticCount());
        return payload;
    }

    private static Map<String, Object> truncationPayload(IndexingValidationSummary.Truncation truncation) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("maxItems", truncation.maxItems());
        payload.put("originalItems", truncation.originalItems());
        payload.put("returnedItems", truncation.returnedItems());
        payload.put("omittedItems", truncation.omittedItems());
        payload.put("reason", truncate(truncation.reason(), 128));
        return payload;
    }

    private static Map<String, Integer> integerMap(Map<String, Integer> values, int maxItems, int maxKeyLength) {
        Map<String, Integer> payload = new LinkedHashMap<>();
        values.entrySet().stream().limit(maxItems).forEach(entry ->
                payload.merge(truncate(entry.getKey(), maxKeyLength), entry.getValue(), Integer::sum));
        return payload;
    }

    private static String truncate(String value, int maxLength) {
        if (value == null || value.length() <= maxLength) {
            return value;
        }
        return value.substring(0, maxLength);
    }

    /**
     * Feature 316: the initialize result, with {@code instructions} last (Feature 188 key order
     * extended, not replaced). A null gateway — or one with no status supplier, or a supplier that
     * fails — renders doctrine plus an explicit "unavailable" line, never a fabricated state, and
     * never an error frame.
     *
     * <p>Feature 381: plus the per-session index census taken from THIS attempt. The single-argument
     * {@code initializeResult(McpToolGateway)} overload that used to carry 316's contract was left
     * with NO production caller once dispatch moved to this signature, and feature 372's FR-009 rule
     * — a method with no production caller is DELETED, not corrected — applies to a method this
     * feature itself orphaned. Its javadoc is the paragraph above; nothing else was lost, because
     * nothing called it.
     *
     * <p><strong>Why the census is emitted here and not inside the gateway.</strong> The plan pinned
     * the emission site to {@code McpToolGateway.statusOrNull()}, and feature 370's
     * {@code TraceLayeringTest} forbids exactly that: {@code McpToolGateway} is shared with the CLI,
     * so a capture point there would record command-line invocations as agent calls. That guard is
     * kept intact. This site satisfies FR-003a all the same, because what FR-003a forbids is
     * deriving the census from {@code cachedStatusOrNull()} — a CACHE that {@code statusOrNull}
     * leaves untouched both when the supplier is absent and when it throws, so a failed attempt is
     * indistinguishable there from an attempt that never happened. The RETURN VALUE of
     * {@code statusOrNull} carries the attempt's own outcome exactly: a status naming a generation,
     * a status naming none, or {@code null} for absent-threw-or-null. The three map onto the three
     * states, and a session that never reaches this method emits no line at all.
     *
     * <p>Zero additional probes: the supplier is invoked once, by this method, for
     * {@code instructions} — the census reads what that call returned and asks for nothing.
     */
    static Map<String, Object> initializeResult(McpToolGateway gateway, CallTraceRecorder recorder) {
        RetrievalStatus observed = gateway == null ? null : gateway.statusOrNull();
        if (recorder != null && recorder.enabled()) {
            // Gated BEFORE the mapping and before the clock: feature 370's FR-008 says the disabled
            // path does no work, and "some work, once" is still work nobody asked for. The recorder
            // owns the at-most-once token and swallows its own write failures (FR-002, FR-016), so
            // a census that cannot be written leaves the record valid and simply censusless.
            recorder.recordCensus(TraceCensus.fromAttempt(observed));
        }
        return initializeResult(gateway, observed);
    }

    private static Map<String, Object> initializeResult(McpToolGateway gateway,
                                                        RetrievalStatus observed) {
        // Feature 188 (FR-005): deliberate insertion order (Map.of order is per-JVM).
        Map<String, Object> serverInfo = new LinkedHashMap<>();
        serverInfo.put("name", "effective-retrieval");
        serverInfo.put("version", "0.1.0-SNAPSHOT");
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("protocolVersion", "2024-11-05");
        result.put("serverInfo", serverInfo);
        result.put("capabilities", Map.of("tools", Map.of("listChanged", false)));
        result.put("instructions", AgentInstructions.text(observed));
        return result;
    }

    private static Frame readFrame(PushbackInputStream in) throws IOException {
        int first = readFirstMessageByte(in);
        if (first < 0) {
            return null;
        }
        if (first == '{') {
            return readJsonLineFrame(in, first);
        }
        in.unread(first);
        return readContentLengthFrame(in);
    }

    private static int readFirstMessageByte(InputStream in) throws IOException {
        int value;
        do {
            value = in.read();
        } while (value == '\r' || value == '\n');
        return value;
    }

    private static Frame readJsonLineFrame(InputStream in, int first) throws IOException {
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        body.write(first);
        while (true) {
            int value = in.read();
            if (value < 0 || value == '\n') {
                break;
            }
            body.write(value);
            if (body.size() > MAX_FRAME_BYTES) {
                throw new FrameException("Parse error: frame exceeds maximum message size", Transport.JSON_LINE);
            }
        }
        return new Frame(body.toByteArray(), Transport.JSON_LINE);
    }

    private static Frame readContentLengthFrame(InputStream in) throws IOException {
        String headers = readHeaders(in);
        if (headers == null) {
            return null;
        }
        int contentLength = -1;
        for (String line : headers.split("\\r?\\n")) {
            int separator = line.indexOf(':');
            if (separator < 0) {
                continue;
            }
            if ("content-length".equalsIgnoreCase(line.substring(0, separator).trim())) {
                try {
                    contentLength = Integer.parseInt(line.substring(separator + 1).trim());
                } catch (NumberFormatException ex) {
                    throw new FrameException("Parse error: invalid Content-Length", Transport.CONTENT_LENGTH);
                }
            }
        }
        if (contentLength < 0) {
            throw new FrameException("Parse error: missing Content-Length", Transport.CONTENT_LENGTH);
        }
        if (contentLength > MAX_FRAME_BYTES) {
            throw new FrameException("Parse error: frame exceeds maximum Content-Length", Transport.CONTENT_LENGTH);
        }
        byte[] body = in.readNBytes(contentLength);
        if (body.length != contentLength) { // readNBytes returns short only at EOF
            throw new FrameException("Parse error: incomplete frame body", Transport.CONTENT_LENGTH, true);
        }
        return new Frame(body, Transport.CONTENT_LENGTH);
    }

    private static String readHeaders(InputStream in) throws IOException {
        ByteArrayOutputStream header = new ByteArrayOutputStream();
        int previous3 = -1;
        int previous2 = -1;
        int previous1 = -1;
        while (true) {
            int value = in.read();
            if (value < 0) {
                if (header.size() == 0) {
                    return null;
                }
                if (!completeLinesAreHeaders(header.toString(StandardCharsets.UTF_8))) {
                    // Not a header block cut short; falling through to the body read would mislabel it truncated.
                    throw new FrameException("Parse error: malformed headers", Transport.CONTENT_LENGTH);
                }
                throw new FrameException("Parse error: truncated headers", Transport.CONTENT_LENGTH, true);
            }
            header.write(value);
            if (previous3 == '\r' && previous2 == '\n' && previous1 == '\r' && value == '\n') {
                byte[] bytes = header.toByteArray();
                return new String(bytes, 0, bytes.length - 4, StandardCharsets.UTF_8);
            }
            if (previous1 == '\n' && value == '\n') {
                byte[] bytes = header.toByteArray();
                return new String(bytes, 0, bytes.length - 2, StandardCharsets.UTF_8);
            }
            previous3 = previous2;
            previous2 = previous1;
            previous1 = value;
            if (header.size() > 8192) {
                throw new FrameException("Parse error: MCP headers exceed maximum size", Transport.CONTENT_LENGTH);
            }
        }
    }

    /**
     * Feature 445: EOF arrived before the header terminator. The input is a truncated header block only if every
     * line completed so far has the {@code name: value} shape; a line such as {@code hello} or {@code [1]} is
     * garbage on the wrong transport, not a frame cut short.
     */
    private static boolean completeLinesAreHeaders(String partial) {
        int end = partial.lastIndexOf('\n');
        if (end < 0) {
            return true;
        }
        for (String line : partial.substring(0, end).split("\\r?\\n")) {
            if (line.indexOf(':') <= 0) {
                return false;
            }
        }
        return true;
    }

    private static void writeResponse(OutputStream out, JsonNode id, Object result, Transport transport) {
        // Feature 188 (FR-005): conventional, deterministic JSON-RPC frame order (Map.of is per-JVM).
        Map<String, Object> frame = new LinkedHashMap<>();
        frame.put("jsonrpc", "2.0");
        frame.put("id", JSON.convertValue(id, Object.class));
        frame.put("result", result);
        writeJson(out, frame, transport);
    }

    private static void writeError(OutputStream out, JsonNode id, int code, String message, Transport transport) {
        writeError(out, id, code, message, transport, null);
    }

    private static void writeError(OutputStream out, JsonNode id, int code, String message, Transport transport,
            Object data) {
        Object responseId = id == null || id.isMissingNode() || id.isNull() ? null : JSON.convertValue(id, Object.class);
        writeJson(out, new JsonRpcErrorResponse("2.0", responseId,
                new JsonRpcError(code, message == null ? "JSON-RPC error" : message, data)), transport);
    }

    private static void writeJson(OutputStream out, Object value, Transport transport) {
        try {
            // Feature 188 (FR-005): order-canonicalize every frame tree written to the transport
            // (deny-list backstop for Map.of/HashMap-built method results, e.g. plugin metadata).
            // Lossless and order-only — frames are still NEVER compacted (130 gate C2). Records
            // (JsonRpcErrorResponse) pass through untouched.
            byte[] body = JSON.writeValueAsBytes(
                    io.effective.retrieval.core.runtime.output.MapOrderCanonicalizer.canonicalize(value));
            if (transport == Transport.CONTENT_LENGTH) {
                byte[] header = ("Content-Length: " + body.length + "\r\n\r\n").getBytes(StandardCharsets.UTF_8);
                out.write(header);
            }
            out.write(body);
            if (transport == Transport.JSON_LINE) {
                out.write('\n');
            }
            out.flush();
        } catch (IOException ex) {
            throw new IllegalStateException("MCP stdio write failure", ex);
        }
    }

    // Feature 177: the served description is the per-tool slim sentence (SLIM_DESCRIPTIONS), not the old
    // "Core MCP entrypoint tool <name>" stub. A missing entry would be a wiring bug, so resolve eagerly.
    private static String slimDescription(String name) {
        String description = SLIM_DESCRIPTIONS.get(name);
        if (description == null || description.isBlank()) {
            throw new IllegalStateException("Feature 177: missing slim description for inline tool '" + name + "'");
        }
        return description;
    }

    private static PluginToolDescriptor descriptor(String name, String schemaRef) {
        return new PluginToolDescriptor(name, slimDescription(name), schemaRef, schemaRef,
                65_536, "FAST", List.of(), List.of("mcp-entrypoint"), "SUPPORTED", "");
    }

    // Feature 176: SUPPORTED descriptor with custom documentationRefs (merged tools that carry a
    // plugin-domain documentation grouping rather than the bare mcp-entrypoint tag).
    private static PluginToolDescriptor descriptor(String name, String schemaRef, List<String> documentationRefs) {
        return new PluginToolDescriptor(name, slimDescription(name), schemaRef, schemaRef,
                65_536, "FAST", List.of(), documentationRefs, "SUPPORTED", "");
    }

    /**
     * Descriptor for status-class tools ({@code index_project}, {@code index_status}).
     * Uses a larger {@code maxResponseSize} of 262,144 bytes to accommodate large
     * validation summaries and diagnostic payloads without triggering truncation.
     */
    private static PluginToolDescriptor statusDescriptor(String name, String schemaRef) {
        return new PluginToolDescriptor(name, slimDescription(name), schemaRef, schemaRef,
                262_144, "FAST", List.of(), List.of("mcp-entrypoint"), "SUPPORTED", "");
    }

    private static PluginToolDescriptor mcpOnlyDescriptor(String name, String schemaRef, List<String> documentationRefs) {
        return new PluginToolDescriptor(name, slimDescription(name), schemaRef, schemaRef,
                65_536, "FAST", List.of(), documentationRefs, "MCP_ONLY",
                "No CLI equivalent in feature 034 MCP tool-surface reconciliation.");
    }

    private static String string(Map<String, Object> input, String key, String fallback) {
        Object value = input == null ? null : input.get(key);
        return value == null || String.valueOf(value).isBlank() ? fallback : String.valueOf(value);
    }

    /** Feature 533: the raw string, or null when absent; never collapses a blank to a default. */
    private static String nullableString(Map<String, Object> input, String key) {
        Object value = input == null ? null : input.get(key);
        return value == null ? null : String.valueOf(value);
    }

    private static boolean bool(Map<String, Object> input, String key, boolean fallback) {
        Object value = input == null ? null : input.get(key);
        return value == null ? fallback : Boolean.parseBoolean(String.valueOf(value));
    }

    private static int integer(Map<String, Object> input, String key, int fallback) {
        Object value = input == null ? null : input.get(key);
        if (value == null || String.valueOf(value).isBlank()) {
            return fallback;
        }
        if (value instanceof Number number) {
            return number.intValue();
        }
        return Integer.parseInt(String.valueOf(value));
    }

    private static String requiredString(Map<String, Object> input, String primaryKey, String aliasKey) {
        String value = string(input, primaryKey, string(input, aliasKey, ""));
        if (value.isBlank()) {
            throw new IllegalArgumentException("Missing required argument: " + primaryKey);
        }
        return value;
    }

    private enum Transport {
        CONTENT_LENGTH,
        JSON_LINE
    }

    private record Frame(byte[] body, Transport transport) {
    }

    private record JsonRpcErrorResponse(String jsonrpc, Object id, JsonRpcError error) {
    }

    private record JsonRpcError(int code, String message,
            @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
            Object data) {
    }

    private static final class JsonRpcException extends RuntimeException {
        private final int code;

        private JsonRpcException(int code, String message) {
            super(message);
            this.code = code;
        }

        private int code() {
            return code;
        }
    }

    private static final class FrameException extends RuntimeException {
        private final Transport transport;
        private final boolean truncated;

        private FrameException(String message, Transport transport) {
            this(message, transport, false);
        }

        /** {@code truncated}: EOF arrived inside the frame (feature 445), as opposed to a malformed complete one. */
        private FrameException(String message, Transport transport, boolean truncated) {
            super(message);
            this.transport = transport == null ? Transport.CONTENT_LENGTH : transport;
            this.truncated = truncated;
        }

        private boolean truncated() {
            return truncated;
        }

        private Transport transport() {
            return transport;
        }
    }
}
