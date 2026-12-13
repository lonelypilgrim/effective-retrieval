package io.effective.retrieval.core.runtime.service;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.GraphQueryDiagnosticCodes;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.IndexDiagnosticCodes;
import io.effective.retrieval.core.api.model.RetrievalStatus;
import io.effective.retrieval.core.runtime.index.StructuralPlausibilityRegistry;
import io.effective.retrieval.core.runtime.schema.EdgeTypeRegistry;
import io.effective.retrieval.core.runtime.service.RetrievalService.Direction;
import io.effective.retrieval.core.runtime.service.RetrievalService.GraphQueryRequest;
import io.effective.retrieval.core.runtime.service.RetrievalService.GraphQueryResult;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Feature 329 (ROADMAP #144, stage (b) fifth slice) — the {@code query_graph} validation, clamping
 * and diagnostic shell, moved off {@code RetrievalService} where it was the last 150 lines of the
 * file.
 *
 * <h2>What this is NOT</h2>
 *
 * It is <b>not</b> "the graph query". {@link GraphQueryEngine} already existed and already owned
 * traversal and aggregation; it is untouched by this extraction and is still constructed per call
 * from the loaded snapshot. What moved is the shell around it: the not-indexed short-circuit,
 * selector validation, edge-type and kind vocabulary validation, the three bound clamps, the
 * snapshot load, selector existence, and the two result-assembly paths.
 *
 * <h2>The two vocabularies are read per call, and that is load-bearing</h2>
 *
 * {@code edgeTypeRegistry} and {@code declaredArtifactKinds} both have public setters on the facade
 * ({@code withEdgeTypeRegistry}, {@code withDeclaredArtifactKinds}). Neither may be captured into a
 * field here: the facade caches this collaborator in a lazy {@code volatile} field, so a captured
 * vocabulary would answer with a stale set for the rest of the process — and
 * {@code withDeclaredArtifactKinds} assigns a fresh {@code Set.copyOf}, so the failure is silent
 * staleness rather than a visible tear. Feature 327 measured 46 tests staying green under exactly
 * that defect. {@code QueryGraphEdgeTypeRegistryMutabilityGuardTest} and
 * {@code QueryGraphDeclaredArtifactKindsMutabilityGuardTest} are the guards, and they work only
 * because the instance is cached.
 *
 * <h2>Ten arms, nine golden cells</h2>
 *
 * {@code golden329/} pins the returned {@link GraphQueryResult} for every arm that produces a
 * terminal envelope. Arm 1 (null-request defaults) is input normalization that falls through into a
 * later arm, so it has no cell of its own.
 */
final class GraphQueryReadModel {

    /** Ceiling on traversal hops (FR/D6). A requested maxDepth above this is clamped + diagnosed. */
    static final int GRAPH_QUERY_MAX_DEPTH_CEILING = 8;

    /** Ceiling on returned node / bucket count (FR/D6). */
    static final int GRAPH_QUERY_LIMIT_CEILING = 1000;

    /** Ceiling on visited/enumerated NODES (FR/D6; consistent with findPathWithin's maxVisitedNodes). */
    static final int GRAPH_QUERY_BUDGET_CEILING = 100_000;

    /**
     * The narrow seam back to the state that stayed on {@code RetrievalService}.
     *
     * <p>Getters-only: unlike {@code StoredIndexLoader.ServiceHooks}, this surface writes nothing.
     * The raw {@code freshness} field is deliberately absent — it is unobservable in the returned
     * envelope (every arm that reports {@code reportedFreshness} is reachable only when
     * {@code isWired()} is true, and the unwired arm hardcodes {@code "NOT_INDEXED"}), so a callback
     * for it could never be discharged by a test.
     */
    interface ServiceCallbacks {

        /** All five collaborators present. The unwired arm's first disjunct. */
        boolean isWired();

        /** The manifest-derived status; supplies both the reported freshness and the generation id. */
        RetrievalStatus status();

        /** Read per call — the facade setter can swap it between calls. Nullable. */
        EdgeTypeRegistry edgeTypeRegistry();

        /** Read per call — the facade setter assigns a fresh {@code Set.copyOf}. Nullable. */
        Set<String> declaredArtifactKinds();

        /** Direct store load — never a swallowing wrapper, which would hide the arm-7 message. */
        GraphSnapshot loadGraphSnapshot();
    }

    private final ServiceCallbacks callbacks;

    GraphQueryReadModel(ServiceCallbacks callbacks) {
        this.callbacks = callbacks;
    }

    GraphQueryResult queryGraph(GraphQueryRequest request) {
        GraphQueryRequest req = request == null
                ? new GraphQueryRequest(null, Set.of(), Direction.OUTGOING, 3, Map.of(), null, 50, 10_000)
                : request;
        RetrievalStatus currentStatus = callbacks.status();
        String generationId = currentStatus.artifactGenerationId() == null
                ? "not-indexed" : currentStatus.artifactGenerationId();
        boolean wired = callbacks.isWired();
        // The pre-extraction expression was `isWired() ? currentStatus.freshness() : freshness`,
        // reading the RAW facade field on the false branch. That branch is unreachable in the
        // returned envelope: when !isWired() the very next `if` fires and returns a HARDCODED
        // "NOT_INDEXED", so `reportedFreshness` is never consumed. Sourcing it from status()
        // unconditionally is therefore behaviour-identical, and it is why the seam has no
        // `freshness()` operation — such a callback could never be discharged by any test.
        // The golden329/ corpus, captured from the unchanged tree, is the check on that reasoning.
        String reportedFreshness = currentStatus.freshness();

        // Not-indexed FIRST (before vocabulary validation): a bare facade-default service (null registries,
        // no bound snapshot) hits this and never reaches the null-guarded vocabulary checks.
        if (!wired || "NOT_INDEXED".equals(currentStatus.freshness())) {
            return new GraphQueryResult("NOT_INDEXED", List.of(), List.of(), 0, false,
                    List.of(graphQueryDiagnostic(GraphQueryDiagnosticCodes.NOT_INDEXED, DiagnosticSeverity.WARN,
                            "query_graph requires an indexed project.", generationId, Map.of())));
        }

        // Selector validation (D9): from is required UNLESS groupBy is set (whole-graph aggregation).
        boolean blankFrom = req.fromArtifactId() == null || req.fromArtifactId().isBlank();
        if (blankFrom && req.groupBy() == null) {
            return graphQueryReject(GraphQueryDiagnosticCodes.INVALID_ARTIFACT_ID,
                    "query_graph requires a non-blank 'from' artifact id (unless groupBy is set).",
                    reportedFreshness, generationId);
        }

        // Vocabulary validation against the injected registries (null-guarded — see field doc).
        // Both reads go through the seam on EVERY call; capturing either would go stale silently.
        EdgeTypeRegistry edgeTypeRegistry = callbacks.edgeTypeRegistry();
        if (!req.edgeTypes().isEmpty() && edgeTypeRegistry != null) {
            for (String edgeType : new java.util.TreeSet<>(req.edgeTypes())) {
                if (!edgeTypeRegistry.isKnownType(edgeType)) {
                    return graphQueryReject(GraphQueryDiagnosticCodes.UNDECLARED_EDGE_TYPE,
                            "edge type '" + edgeType + "' is not declared; allowed: declared registry types or "
                                    + "manual.* (known: " + edgeTypeRegistry.knownTypes() + ").",
                            reportedFreshness, generationId);
                }
            }
        }
        String whereKind = req.where().get("kind");
        Set<String> declaredArtifactKinds = callbacks.declaredArtifactKinds();
        if (whereKind != null && declaredArtifactKinds != null
                && !declaredArtifactKinds.contains(whereKind)) {
            return graphQueryReject(GraphQueryDiagnosticCodes.UNKNOWN_KIND,
                    "where.kind '" + whereKind + "' is not a declared artifact kind; allowed: "
                            + declaredArtifactKinds + ".",
                    reportedFreshness, generationId);
        }

        // Clamp the three numeric bounds to their ceilings, emitting graph_query.clamped per clamped param.
        List<Diagnostic> diagnostics = new ArrayList<>();
        // Feature 337 (FR-003): the implausibility caveat travels with EVERY response on an implausible
        // generation, not only with empty ones. A non-empty node set is still evidence, but the agent
        // must know the graph it was drawn from may be missing a whole edge family — otherwise a
        // partial answer reads as a complete one. Added here so both the aggregation and node-set arms
        // carry it; the empty arms below then SUBSTITUTE it for their absence claim rather than
        // duplicating it.
        List<Diagnostic> statusDiagnostics = currentStatus.diagnostics();
        // Feature 345 (F1a): widened to the absence-unreliable CODE SET, like impact and for the same
        // reason — this surface's only screen is NOT_INDEXED, so nothing has to be admitted first.
        boolean implausible = StructuralPlausibilityRegistry.absenceUnreliable(statusDiagnostics);
        if (implausible) {
            diagnostics.addAll(StructuralPlausibilityRegistry.absenceUnreliableIn(statusDiagnostics));
        }
        int maxDepth = clampGraphQuery("maxDepth", req.maxDepth() <= 0 ? 3 : req.maxDepth(),
                GRAPH_QUERY_MAX_DEPTH_CEILING, generationId, diagnostics);
        int limit = clampGraphQuery("limit", req.limit() <= 0 ? 50 : req.limit(),
                GRAPH_QUERY_LIMIT_CEILING, generationId, diagnostics);
        int budget = clampGraphQuery("budget", req.budget() <= 0 ? 10_000 : req.budget(),
                GRAPH_QUERY_BUDGET_CEILING, generationId, diagnostics);

        GraphSnapshot snapshot;
        try {
            snapshot = callbacks.loadGraphSnapshot();
        } catch (RuntimeException ex) {
            return new GraphQueryResult(reportedFreshness, List.of(), List.of(), 0, false,
                    List.of(graphQueryDiagnostic(GraphQueryDiagnosticCodes.NOT_INDEXED, DiagnosticSeverity.WARN,
                            "Graph snapshot is missing or unreadable.", generationId, Map.of())));
        }

        // Selector existence (node-set + from-scoped aggregation). For whole-graph aggregation (from null)
        // there is no selector to check.
        if (!blankFrom && !snapshot.exists(req.fromArtifactId())) {
            return graphQueryReject(GraphQueryDiagnosticCodes.ARTIFACT_NOT_FOUND,
                    "artifact not found: " + req.fromArtifactId() + ".",
                    reportedFreshness, generationId);
        }

        GraphQueryEngine engine = new GraphQueryEngine(snapshot);
        if (req.groupBy() != null) {
            GraphQueryEngine.AggregationOutcome agg = engine.aggregate(
                    blankFrom ? null : req.fromArtifactId(), req.edgeTypes(), req.direction(),
                    maxDepth, req.where(), req.groupBy(), limit, budget);
            diagnostics.addAll(graphQueryBoundDiagnostics(agg.truncatedBound(), agg.omittedCount(),
                    agg.expansionCount(), "group(s)", generationId));
            if (agg.buckets().isEmpty() && !implausible) {
                diagnostics.add(graphQueryNoResults(req, maxDepth, generationId));
            }
            return new GraphQueryResult(reportedFreshness, List.of(), agg.buckets(),
                    agg.expansionCount(), agg.truncatedBound() != null, diagnostics);
        }

        GraphQueryEngine.NodeSetOutcome outcome = engine.reachableNodeSet(
                req.fromArtifactId(), req.edgeTypes(), req.direction(), maxDepth, req.where(), limit, budget);
        diagnostics.addAll(graphQueryBoundDiagnostics(outcome.truncatedBound(), outcome.omittedCount(),
                outcome.expansionCount(), "node(s)", generationId));
        if (outcome.nodes().isEmpty() && !implausible) {
            diagnostics.add(graphQueryNoResults(req, maxDepth, generationId));
        }
        return new GraphQueryResult(reportedFreshness, outcome.nodes(), List.of(),
                outcome.expansionCount(), outcome.truncatedBound() != null, diagnostics);
    }

    private int clampGraphQuery(String parameter, int requested, int ceiling, String generationId,
                                List<Diagnostic> diagnostics) {
        if (requested <= ceiling) {
            return requested;
        }
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("parameter", parameter);
        details.put("requested", requested);
        details.put("ceiling", ceiling);
        diagnostics.add(graphQueryDiagnostic(GraphQueryDiagnosticCodes.CLAMPED, DiagnosticSeverity.INFO,
                parameter + " " + requested + " clamped to ceiling " + ceiling, generationId, details));
        return ceiling;
    }

    private List<Diagnostic> graphQueryBoundDiagnostics(String truncatedBound, int omittedCount,
                                                        int expansionCount, String unit, String generationId) {
        if (truncatedBound == null) {
            return List.of();
        }
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("bound", truncatedBound);
        details.put("omittedCount", omittedCount);
        details.put("expansionCount", expansionCount);
        return List.of(graphQueryDiagnostic(GraphQueryDiagnosticCodes.TRUNCATED, DiagnosticSeverity.WARN,
                "result truncated by " + truncatedBound + "; " + omittedCount + " " + unit + " omitted",
                generationId, details));
    }

    private Diagnostic graphQueryNoResults(GraphQueryRequest req, int maxDepth, String generationId) {
        // Feature 337 (FR-003): both call sites are now guarded by !implausible, so this factory is
        // only reached on a generation trustworthy for absence. The caveat is added unconditionally at
        // the top of queryGraph instead, so a NON-empty result carries it too.
        String fromLabel = req.fromArtifactId() == null || req.fromArtifactId().isBlank()
                ? "the whole graph" : req.fromArtifactId();
        String edgeLabel = req.edgeTypes().isEmpty() ? "all edge types"
                : new java.util.TreeSet<>(req.edgeTypes()).toString();
        String whereLabel = req.where().isEmpty() ? "{}"
                : new java.util.TreeMap<>(req.where()).toString();
        String message = "no results from " + fromLabel + " via " + edgeLabel
                + " within depth " + maxDepth + " matching where" + whereLabel;
        return graphQueryDiagnostic(GraphQueryDiagnosticCodes.NO_RESULTS, DiagnosticSeverity.INFO,
                message, generationId, Map.of());
    }

    private GraphQueryResult graphQueryReject(String code, String message, String freshnessLabel,
                                              String generationId) {
        return new GraphQueryResult(freshnessLabel, List.of(), List.of(), 0, false,
                List.of(graphQueryDiagnostic(code, DiagnosticSeverity.ERROR, message, generationId, Map.of())));
    }

    private Diagnostic graphQueryDiagnostic(String code, DiagnosticSeverity severity, String message,
                                            String generationId, Map<String, Object> details) {
        return new Diagnostic(code, severity, message, List.of(), null, List.of(),
                "Inspect the query_graph request, vocabulary, bounds, or index freshness.",
                generationId == null || generationId.isBlank() ? "not-indexed" : generationId,
                GraphQueryDiagnosticCodes.PRODUCER, details);
    }
}
