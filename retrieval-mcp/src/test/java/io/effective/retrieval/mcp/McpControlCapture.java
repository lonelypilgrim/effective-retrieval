package io.effective.retrieval.mcp;

import io.effective.retrieval.core.api.model.AgentNavigationResponse;
import io.effective.retrieval.core.api.model.FlowExplanationQuery;
import io.effective.retrieval.core.api.model.FlowExplanationResult;
import io.effective.retrieval.core.api.model.ImpactQuery;
import io.effective.retrieval.core.api.model.ImpactResult;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.core.runtime.trace.EntrypointTraceResult;
import io.effective.retrieval.core.runtime.trace.TableTraceResult;
import io.effective.retrieval.mcp.schema.ServedSchemas;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Feature 401 (FR-010, FR-011) — the MCP observation, L3.
 *
 * <p><b>What is observed is the object the service receives</b>, on a call through the real
 * {@link McpToolGateway} with every control key omitted. Not a source grep for the parse literal,
 * and not a re-implementation of the parse: feature 400 catalogued "a source grep beside a test that
 * re-implemented the loop" (`S19`) as its most common defect shape, and
 * {@code LexicalControlsParityTest} in {@code retrieval-tests} does exactly that today — its CLI arm
 * says it *"mirrors JavaRetrievalCli.impact()"*.
 *
 * <p>Dispatch goes through the gateway rather than through hand-constructed tools for two reasons:
 * registration and the allow-list are then under test too, and {@code traverse} has no tool class at
 * all — it is assembled inside {@code McpServerMain}, so a hand-constructed driver for it cannot be
 * written. That is also why this class lives in {@code retrieval-mcp}: the three-argument
 * {@code gatewayForTier} is package-private.
 *
 * <p><b>No index is needed.</b> Every driver below reaches the service and is captured before the
 * service decides it has nothing to answer with. A not-indexed response is a perfectly good carrier
 * for the question this asks, which is what the TOOL built, not what the corpus contains.
 */
public final class McpControlCapture {

    /** An artifact id shaped like a real one; nothing here needs it to resolve. */
    private static final String ID = "java.class:example.Greeter";

    /**
     * The driver table — minimal arguments per candidate, and nothing else.
     *
     * <p>It carries ARGUMENTS, never membership: whether a tool is in P-TOOL is decided by whether
     * the capture fires. A candidate with no entry here FAILS (FR-010), so the table cannot hide a
     * tool, only fail to try one — loudly.
     *
     * <p>{@code trace_boundary_flow} is one served name behind two control-bearing handles chosen by
     * argument shape, so it has two forms and each is observed separately. Answering for both from
     * one form would state something the run never checked.
     */
    private static final Map<String, Map<String, Object>> DRIVERS = new LinkedHashMap<>();

    static {
        DRIVERS.put("search_artifacts", Map.of("query", "Greeter"));
        DRIVERS.put("impact", Map.of("artifactId", ID));
        DRIVERS.put("explain_related", Map.of("from", ID));
        DRIVERS.put("traverse", Map.of("fromArtifactId", ID));
        DRIVERS.put("trace_boundary_flow@entrypoint", Map.of("entrypoint", ID));
        DRIVERS.put("trace_boundary_flow@table", Map.of("tableName", "orders"));
        DRIVERS.put("query_graph", Map.of("from", ID));
        DRIVERS.put("detect_smells", Map.of());
        DRIVERS.put("get_cluster_info", Map.of());
        DRIVERS.put("structural_search", Map.of("match", Map.of("kind", "java.class")));
        DRIVERS.put("search_source", Map.of("query", "greet", "projectRoot", "/tmp/er-401-no-such-root"));
        DRIVERS.put("get_test_coverage", Map.of("artifactId", ID));
        DRIVERS.put("assemble_fix_context", Map.of("artifactId", ID));
        DRIVERS.put("assemble_related_context", Map.of("prompt", "how does Greeter work"));
        DRIVERS.put("describe_artifact_structure", Map.of("artifactId", ID));
        DRIVERS.put("read_cached_result", Map.of("resultHandle", "er-401-no-such-handle"));
    }

    private McpControlCapture() {
    }

    /** The driver table, for the guard that checks no driver supplies a control key. */
    public static Map<String, Map<String, Object>> drivers() {
        return Map.copyOf(DRIVERS);
    }

    /**
     * P-TOOL-CANDIDATE — every served tool declaring at least one input key named after a
     * {@link RetrievalControls} record component. Derived from the SERVED view, never from the
     * schema files on disk: feature 398 established that a guard reading the resource asserts about
     * a document nobody serves.
     */
    public static List<String> candidates() {
        ServedSchemas seam = ServedSchemas.served();
        Set<String> controls = Set.copyOf(ControlLayers.controls());
        return seam.names().stream()
                .filter(tool -> seam.inputProperties(tool).keySet().stream().anyMatch(controls::contains))
                .toList();
    }

    /** The forms this table drives for one served tool name. */
    /** FR-010: candidates with no driver. Never skipped — the caller fails on a non-empty list. */
    public static List<String> candidatesWithoutADriver() {
        Set<String> driven = new LinkedHashSet<>();
        DRIVERS.keySet().forEach(form -> driven.add(ControlLayers.servedName(form)));
        return candidates().stream().filter(tool -> !driven.contains(tool)).toList();
    }

    /** Driver entries naming a tool that is not a candidate — a stale row, equally worth knowing. */
    public static List<String> driversForNonCandidates() {
        Set<String> candidates = Set.copyOf(candidates());
        return DRIVERS.keySet().stream()
                .filter(form -> !candidates.contains(ControlLayers.servedName(form)))
                .toList();
    }

    /** The result of driving every candidate once. */
    public record Observation(Map<String, RetrievalControls> captured, List<String> noControls) {
    }

    /**
     * Drive every driver form once and report what each landed.
     *
     * <p>A form that lands no {@link RetrievalControls} is OUT of P-TOOL and is returned by name, so
     * the golden can freeze that set (FR-016c). Publishing it without freezing it would make "this
     * tool has no record layer" and "this capture is wired to the wrong funnel" identical on paper.
     */
    public static Observation observe() {
        Capturing service = new Capturing();
        McpToolGateway gateway = McpServerMain.gatewayForTier(true, new McpRetrievalFacade(service),
                RetrievalRuntimeFactory.localDefault());

        Map<String, RetrievalControls> captured = new LinkedHashMap<>();
        List<String> noControls = new ArrayList<>();
        DRIVERS.forEach((form, args) -> {
            service.seen = null;
            try {
                gateway.invoke(ControlLayers.servedName(form), args);
            } catch (RuntimeException ignored) {
                // A tool that throws still counts: the capture fires before the failure if the
                // controls reached the service, and does not if they did not. Either answer is the
                // observation; swallowing the throw only stops one tool ending the sweep.
            }
            if (service.seen == null) {
                noControls.add(form);
            } else {
                captured.put(form, service.seen);
            }
        });
        return new Observation(Map.copyOf(captured), List.copyOf(noControls));
    }

    /**
     * Captures the {@link RetrievalControls} reaching the service, on every funnel that carries one.
     *
     * <p>Each override delegates to {@code super} so the tool still gets a real response and the
     * facade's binding-verdict rewrite runs exactly as in production.
     */
    private static final class Capturing extends RetrievalService {
        private RetrievalControls seen;

        @Override
        public AgentNavigationResponse<RankedResult> searchArtifactsForAgent(
                String query, String kindFilter, String moduleFilter, RetrievalControls controls,
                String cursor, boolean invalidTestScope, boolean invalidMinConfidence,
                boolean invalidPhase) {
            seen = controls;
            return super.searchArtifactsForAgent(query, kindFilter, moduleFilter, controls, cursor,
                    invalidTestScope, invalidMinConfidence, invalidPhase);
        }

        @Override
        public List<RankedResult> searchArtifacts(
                String query, String kindFilter, String moduleFilter, RetrievalControls controls) {
            seen = controls;
            return super.searchArtifacts(query, kindFilter, moduleFilter, controls);
        }

        @Override
        public ImpactResult impact(ImpactQuery query) {
            seen = query.controls();
            return super.impact(query);
        }

        @Override
        public FlowExplanationResult explainFlow(FlowExplanationQuery query) {
            seen = query.controls();
            return super.explainFlow(query);
        }

        // Feature 524: the MCP tools call the servedBytes overloads (the 4-argument forms delegate to them).
        @Override
        public EntrypointTraceResult traceFromEntrypoint(String entrypointId, String method,
                RetrievalControls controls, String cursor,
                java.util.function.ToIntFunction<? super EntrypointTraceResult> servedBytes) {
            seen = controls;
            return super.traceFromEntrypoint(entrypointId, method, controls, cursor, servedBytes);
        }

        @Override
        public TableTraceResult traceFromTable(String table, RetrievalControls controls, String cursor,
                java.util.function.ToIntFunction<? super TableTraceResult> servedBytes) {
            seen = controls;
            return super.traceFromTable(table, controls, cursor, servedBytes);
        }
    }
}
