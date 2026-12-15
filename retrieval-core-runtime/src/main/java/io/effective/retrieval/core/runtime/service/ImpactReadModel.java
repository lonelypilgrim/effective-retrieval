package io.effective.retrieval.core.runtime.service;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.ContinuationMetadata;
import io.effective.retrieval.core.api.model.CoordinateSource;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.GenerationFreshnessState;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.IndexDiagnosticCodes;
import io.effective.retrieval.core.api.model.ImpactHop;
import io.effective.retrieval.core.api.model.ImpactOrigin;
import io.effective.retrieval.core.api.model.ImpactQuery;
import io.effective.retrieval.core.api.model.ImpactResult;
import io.effective.retrieval.core.api.model.PageInfo;
import io.effective.retrieval.core.api.model.RangePrecision;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.api.model.RetrievalStatus;
import io.effective.retrieval.core.api.model.SourceLocation;
import io.effective.retrieval.core.api.model.SourceLocationDeriver;
import io.effective.retrieval.core.runtime.index.StructuralPlausibilityRegistry;
import io.effective.retrieval.core.runtime.shaping.ResponseEstimator;
import io.effective.retrieval.graph.snapshot.CallsFacetPolicy;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import io.effective.retrieval.graph.snapshot.ImpactTraversalResult;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Feature 327 (ROADMAP #144, stage (b) third slice) — the impact blast-radius implementation, moved
 * out of {@code RetrievalService} verbatim.
 *
 * <p>Package-private, in the same package as {@code RetrievalService}, following feature 326's
 * {@code TraverseReadModel}: no visibility concession is needed or added. Both public {@code impact}
 * overloads stay declared on the facade — 16 production and 56 test files name that surface, and
 * moving public API is not this slice's job. {@code PUBLIC_METHODS} stays 58.
 *
 * <p>The move is behaviour-preserving by construction: every statement below is the one that ran on
 * {@code RetrievalService} before this feature, with reads of state that stayed behind routed
 * through {@link ServiceCallbacks}. That is proved rather than asserted — the three <b>live</b>
 * {@code golden197/} impact envelopes ({@code impact-parity-hub}, {@code impact-honest-empty},
 * {@code impact-bothmiss-defensive}) were run green on the unchanged tree before this file existed
 * and are re-run against it afterwards, with no regeneration. The fourth case,
 * {@code impact-divergence-origin}, is rendered by a frozen enrichment oracle rather than the live
 * service and is <b>not</b> an identity proof for this extraction.
 *
 * <p>Six exclusive private members moved with the body: {@code enrichImpactHop},
 * {@code decodeImpactCursor}, {@code impactPage}, {@code serializedImpactBytes}, and the records
 * {@code CursorState} and {@code ImpactPage}. Five helpers with callers elsewhere
 * ({@code impactFreshness}, {@code resolveTableReference}, {@code snapshotIsStale},
 * {@code artifactExists}, {@code originLabel}) stayed on the facade and are reached through the
 * seam.
 */
final class ImpactReadModel {

    /**
     * The narrow seam back to state that stayed on {@code RetrievalService}.
     *
     * <p>Deliberately NOT {@code RetrievalService} itself: passing the service would point this type
     * straight back at the god object being decomposed and decouple nothing (feature 325's D3,
     * FR-006 here).
     *
     * <p>Two rules this seam inherits from 326, both of which cost that feature a sabotage run to
     * establish:
     *
     * <ul>
     *   <li><b>{@link #traceNodeBudget()} and {@link #declaredArtifactKinds()} are read PER CALL,
     *       never captured in a field.</b> Both are mutable on the facade through public fluent
     *       setters ({@code withTraceNodeBudget}, {@code withDeclaredArtifactKinds}) and this type
     *       is cached in a {@code volatile} field, so a construction-time capture would silently
     *       ignore any later call. Every existing call site sets them BEFORE first use, which is
     *       exactly why the suite would stay green:
     *       {@code ImpactTraceNodeBudgetMutabilityGuardTest} and
     *       {@code ImpactDeclaredArtifactKindsMutabilityGuardTest} impact first and mutate second
     *       because that is the only ordering that separates the two implementations.</li>
     *   <li><b>{@link #loadGraphSnapshot()} is the DIRECT store load.</b> Not
     *       {@code resolveActiveSnapshot()}, which null-guards, probes {@code Files.exists} and
     *       swallows {@code RuntimeException} into {@code null}. Routing through it would stop the
     *       catch arm in {@link #impact} from ever firing, deleting the STALE degradation that
     *       arm produces. Note this is where impact differs from traverse: impact <b>catches</b> a
     *       load failure and reports {@code retrieval.stale_generation}; it does not propagate.</li>
     * </ul>
     */
    interface ServiceCallbacks {

        /** All collaborators present. Distinct from {@code status()} being resolvable. */
        boolean isWired();

        /** The manifest-derived status. */
        RetrievalStatus status();

        /** The facade's diagnostic factory, so codes and shapes stay identical. */
        Diagnostic diagnostic(String code, DiagnosticSeverity severity, String message, String generationId);

        /** Shared with four other facade methods (five call sites — explainFlow accounts for two). */
        GenerationFreshnessState impactFreshness(RetrievalStatus status);

        /** Shared with the flow surface; renders the {@code "<blank>"} sentinel for a null origin. */
        String originLabel(String artifactId);

        /** Direct store load. See the seam rule above — never a swallowing wrapper. */
        GraphSnapshot loadGraphSnapshot();

        /** Shared with two other facade methods. */
        boolean snapshotIsStale(GraphSnapshot snapshot);

        /**
         * The legacy {@code db.table} fast path. Its return type is package-private and lives in
         * THIS package, so it crosses the seam legally — feature 325's cross-package blocker does
         * not apply here.
         */
        DatabaseTableReferenceResolver.Resolution resolveTableReference(String artifactId, int maxResults,
                String generationId);

        /** Shared with the flow surface. */
        boolean artifactExists(GraphSnapshot snapshot, String artifactId);

        /** Read per call. See the seam rule above — never captured. */
        int traceNodeBudget();

        /** Read per call. See the seam rule above — never captured. */
        Set<String> declaredArtifactKinds();

        /** The Lucene fallback behind {@code enrichImpactHop}'s snapshot-miss branch. */
        Optional<Artifact> artifactById(String artifactId);

        /** Feature 531: the indexed project root, where the diff mode runs git. */
        java.nio.file.Path projectRoot();

        /** Feature 531: the index workspace, which holds the fact cache's per-file content hashes. */
        java.nio.file.Path workspace();

        /** Feature 531: read per call, so a test-installed launcher counts every git process. */
        io.effective.retrieval.core.runtime.impact.diff.ProcessLauncher processLauncher();
    }

    private final GraphTraversalService graphTraversal;
    private final io.effective.retrieval.core.runtime.uncertainty.UncertaintyReadModel uncertaintyReadModel;
    private final ServiceCallbacks callbacks;

    ImpactReadModel(GraphTraversalService graphTraversal,
            io.effective.retrieval.core.runtime.uncertainty.UncertaintyReadModel uncertaintyReadModel,
            ServiceCallbacks callbacks) {
        this.graphTraversal = graphTraversal;
        this.uncertaintyReadModel = uncertaintyReadModel;
        this.callbacks = callbacks;
    }

    ImpactResult impact(ImpactQuery query) {
        ImpactQuery effectiveQuery = query == null
                ? new ImpactQuery(null, RetrievalControls.defaults(), null)
                : query;
        if (!effectiveQuery.singleOrigin()) {
            return multiOriginImpact(effectiveQuery);
        }
        String originId = effectiveQuery.artifactId();
        RetrievalStatus currentStatus = callbacks.status();
        String generationId = currentStatus.artifactGenerationId() == null
                ? "not-indexed"
                : currentStatus.artifactGenerationId();
        if (originId == null || originId.isBlank()) {
            return new ImpactResult(callbacks.originLabel(originId), List.of(),
                    callbacks.impactFreshness(currentStatus),
                    null, List.of(callbacks.diagnostic("impact.invalid_artifact_id", DiagnosticSeverity.WARN,
                    "Impact analysis requires a non-blank artifact ID.", generationId)));
        }
        if (!callbacks.isWired() || "NOT_INDEXED".equals(currentStatus.freshness())) {
            return new ImpactResult(originId, List.of(), GenerationFreshnessState.NOT_INDEXED,
                    null, List.of(callbacks.diagnostic("impact.not_indexed", DiagnosticSeverity.WARN,
                    "Impact analysis requires an indexed project.", generationId)));
        }

        List<Diagnostic> impactDiagnostics = new ArrayList<>();
        GenerationFreshnessState freshnessState = callbacks.impactFreshness(currentStatus);
        if (freshnessState == GenerationFreshnessState.STALE) {
            impactDiagnostics.add(callbacks.diagnostic("retrieval.stale_generation", DiagnosticSeverity.WARN,
                    "Lucene and graph generations differ.", generationId));
        }

        GraphSnapshot snapshot;
        try {
            snapshot = callbacks.loadGraphSnapshot();
        } catch (RuntimeException ex) {
            impactDiagnostics.add(callbacks.diagnostic("retrieval.stale_generation", DiagnosticSeverity.WARN,
                    "Graph snapshot is missing or unreadable.", generationId));
            return new ImpactResult(originId, List.of(), GenerationFreshnessState.STALE, null, impactDiagnostics);
        }
        if (callbacks.snapshotIsStale(snapshot) && freshnessState != GenerationFreshnessState.STALE) {
            freshnessState = GenerationFreshnessState.STALE;
            impactDiagnostics.add(callbacks.diagnostic("retrieval.stale_generation", DiagnosticSeverity.WARN,
                    "Lucene and loaded graph snapshot generations differ.", generationId));
        }
        RetrievalControls controls = effectiveQuery.controls();
        // Feature 531 (plan D2): steps 4-10 live in contribution(), shared with the multi-origin path. This path
        // maps its per-origin status back to the early returns, so its bytes do not move (FR-002).
        OriginContribution contribution = contribution(snapshot, originId, controls, generationId, settings());
        impactDiagnostics.addAll(contribution.resolutionDiagnostics());
        if (contribution.status().equals(ImpactOrigin.AMBIGUOUS)) {
            return new ImpactResult(originId, List.of(), freshnessState, null, impactDiagnostics);
        }
        originId = contribution.resolvedId();
        if (contribution.status().equals(ImpactOrigin.NOT_FOUND)) {
            return new ImpactResult(originId, List.of(), freshnessState, null, impactDiagnostics);
        }
        SourceLocation originLocation = contribution.location();
        List<String> members = contribution.members();
        ImpactTraversalResult traversal = contribution.traversal();
        impactDiagnostics.addAll(contribution.walkDiagnostics());
        List<ImpactHop> enriched = contribution.rows();
        CursorState cursorState = decodeImpactCursor(effectiveQuery.cursor(), generationId);
        impactDiagnostics.addAll(cursorState.diagnostics());
        ImpactPage page = impactPage(enriched, cursorState.offset(), controls.maxResults(),
                controls.maxResponseSize(), generationId);
        impactDiagnostics.addAll(page.diagnostics());
        if (contribution.cycleDiagnostic() != null) {
            impactDiagnostics.add(contribution.cycleDiagnostic());
        }
        // Feature 200 — honest-zero explanation: a resolved origin whose FULL pre-pagination dependent
        // set is empty (NOT page.hops(), so size-bounded/paged empties are excluded) and that is not
        // already explained by a cycle gets an INFO no_dependents diagnostic naming the origin, so an
        // agent can tell an honest zero apart from a missing-evidence empty (FR-001/FR-002).
        // Feature 337 (FR-003): an honest zero is only honest on a generation trustworthy for absence.
        // On an implausible histogram the call graph is probably gone, so "has no recorded dependents"
        // is a false statement dressed as a fact — the exact sentence this feature exists to prevent.
        // Keyed on the VERDICT, not on freshness: drift-PARTIAL says nothing about graph shape and must
        // keep emitting honest zeros (NegativeClaimSuppressionTest#driftAloneKeepsTheHonestZero).
        // Feature 345 (F1a): widened to the absence-unreliable CODE SET. This site needs nothing else —
        // it has no freshness short-circuit to admit past, so an INVALID generation already reaches
        // here. index.census_missing is deliberately NOT in that set: it reports a missing evidence
        // base, which the INVALID aggregate and UNKNOWN completeness already carry.
        boolean absenceUntrustworthy =
                StructuralPlausibilityRegistry.absenceUnreliable(currentStatus.diagnostics());
        if (absenceUntrustworthy) {
            impactDiagnostics.addAll(
                    StructuralPlausibilityRegistry.absenceUnreliableIn(currentStatus.diagnostics()));
        }
        if (enriched.isEmpty() && !traversal.budgetExhausted() && !traversal.cycleDetected() && !absenceUntrustworthy) {
            // Feature 411 (FR-011): a rolled-up zero states its scope and the references no link records.
            impactDiagnostics.add(members.isEmpty()
                    ? new Diagnostic("impact.no_dependents", DiagnosticSeverity.INFO,
                            originId + " has no recorded dependents.", List.of(originId), null, List.of(),
                            Diagnostic.GENERIC_RECOMMENDED_ACTION,
                            generationId == null || generationId.isBlank() ? "not-indexed" : generationId,
                            "core-runtime")
                    : new Diagnostic("impact.no_dependents", DiagnosticSeverity.INFO,
                            originId + " and its " + members.size() + " declared " + plural(members.size())
                                    + " have no recorded dependents. A reference to the type that no link records"
                                    + " (unresolved, ambiguous, external, or an index built with type-reference"
                                    + " links off) is not counted.",
                            List.of(originId), null, List.of(),
                            "Use search_source to find references to the type that no link records.",
                            generationId == null || generationId.isBlank() ? "not-indexed" : generationId,
                            "core-runtime"));
        }
        // Feature 083: tool-class omittedCount for the offset-cursor impact tool = total − nextOffset
        // (a single oversized hop is permanently SKIPPED, DROPPED via impact.response_item_exceeds_bound,
        // NOT counted as cursor-retrievable). CONCISE is a documented NO-OP for impact (no prose field).
        ContinuationMetadata impactContinuation = page.continuation(originId, controls);
        int impactByteEstimate = ResponseEstimator.impactBytes(page.hops());
        PageInfo impactPageInfo = new PageInfo(enriched.size(), page.hops().size(), page.hasMore(),
                enriched.size() - page.nextOffset(),
                impactContinuation == null ? null : impactContinuation.cursor(),
                impactByteEstimate, ResponseEstimator.tokens(impactByteEstimate));
        ImpactResult result = new ImpactResult(originId, page.hops(), freshnessState, impactContinuation,
                impactDiagnostics, null, impactPageInfo);
        // Feature 229 (FR-001..FR-004): the kind histogram over the FULL pre-pagination enriched set (the
        // same set composeImpactSubset reads), NOT page.hops(). Null on an empty set, so empty/cycle-only
        // paths stay byte-identical; attached only on this resolved, non-early-return path.
        result = result.withImpactedKindHistogram(
                io.effective.retrieval.core.runtime.impact.ImpactKindHistogram.build(enriched));
        // Feature 167 (US2/C-2) — attach the DOCUMENTED-SUBSET uncertainty view. I-2 (167 remediation): compose
        // over the FULL enriched hop set (NOT page.hops()), so the counts/clean/reasonSummary reflect the WHOLE
        // impact traversal — page-1 clean:true can no longer hide heuristic hops carried on later pages. This is
        // counts-only over hops already in memory (no extra snapshot reads). I-2 null-link exclusion enforced in
        // composeImpactSubset.
        io.effective.retrieval.core.runtime.uncertainty.UncertaintyBlock uncertaintyBlock =
                uncertaintyReadModel.composeImpactSubset(enriched);
        return result.withUncertainty(
                io.effective.retrieval.core.runtime.structure.UncertaintyViewMapper.toView(uncertaintyBlock))
                .withOriginLocation(originLocation);
    }

    /**
     * Feature 531 (plan D2): one origin's resolution and full pre-pagination contribution, exactly as the
     * single-origin call computes it. {@code status} is {@code RESOLVED}, {@code NOT_FOUND} or {@code AMBIGUOUS};
     * only a resolved origin carries a walk. The cycle diagnostic is kept apart because the single path emits it
     * after its page diagnostics.
     */
    record OriginContribution(String status, String resolvedId, List<Diagnostic> resolutionDiagnostics,
            SourceLocation location, List<String> members, ImpactTraversalResult traversal, List<ImpactHop> rows,
            List<Diagnostic> walkDiagnostics, Diagnostic cycleDiagnostic) {
    }

    record WalkSettings(int nodeBudget, Set<String> kinds) {}

    WalkSettings settings() {
        Set<String> kinds = callbacks.declaredArtifactKinds();
        return new WalkSettings(callbacks.traceNodeBudget(), kinds == null ? Set.of() : Set.copyOf(kinds));
    }

    OriginContribution contribution(GraphSnapshot snapshot, String requestedId, RetrievalControls controls,
            String generationId, WalkSettings settings) {
        DatabaseTableReferenceResolver.Resolution tableReference = callbacks.resolveTableReference(requestedId,
                controls.maxResults(), generationId);
        List<Diagnostic> resolution = new ArrayList<>(tableReference.diagnostics());
        if (tableReference.ambiguous()) {
            return new OriginContribution(ImpactOrigin.AMBIGUOUS, null, resolution, null, List.of(), null, List.of(),
                    List.of(), null);
        }
        String originId = tableReference.resolvedId();
        if (!callbacks.artifactExists(snapshot, originId)) {
            resolution.add(callbacks.diagnostic("impact.artifact_not_found", DiagnosticSeverity.WARN,
                    "Artifact not found: " + originId, generationId));
            return new OriginContribution(ImpactOrigin.NOT_FOUND, originId, resolution, null, List.of(), null,
                    List.of(), List.of(), null);
        }
        SourceLocation originLocation = originLocation(snapshot, originId);

        // CG2 (Feature 274, D1): the polymorphic union is the SOLE reverse-membership authority for impact
        // (replaces findImpacted's reverse expansion). IMPACT mode (BOTH directions) unions DOWN override
        // methods + their callers + M's direct callers, plus UP overridden super methods (methods-only).
        // Bounded by the node-visit budget (traceNodeBudget) + the per-request depth cap, with the cutoff
        // surfaced honestly as impact.search_budget_exhausted (FR-008/D4). FR-011: impact honors the
        // consumer's link-type scope — a {calls}-scoped consumer skips overrides expansion. (Impact's MCP/
        // CLI surface passes no link-type filter today = unrestricted, so the union expands by default.)
        // Feature 343 (FR-005/FR-006): impact is a flagship `calls` walk, so it passes a NON-NULL
        // CallsFacetPolicy built from the request's two widen controls. The policy gates `calls` hops only
        // — it is never wired into `overridesPermitted`, so the overrides-driven members the union is the
        // sole authority for are unaffected (FR-012 / SC-005).
        // Feature 411 (ROADMAP #329): an origin that declares members (a type) answers with its members'
        // dependents too, each attributed to its member. An origin that declares nothing takes the
        // single-origin call below, byte for byte (spec FR-012).
        List<String> members = declaredMembers(snapshot, originId);
        CallsFacetPolicy callsFacetPolicy = new CallsFacetPolicy(controls.includeMentions(), controls.includeMay());
        ImpactTraversalResult traversal = members.isEmpty()
                ? graphTraversal.findImpactedPolymorphic(snapshot, originId, controls.maxDepth(),
                        settings.nodeBudget(), controls.allowedLinkTypes(), controls.includeLexical(),
                        callsFacetPolicy, controls.includeImportOnly())
                : graphTraversal.findImpactedRolledUp(snapshot, originId, members, controls.maxDepth(),
                        settings.nodeBudget(), controls.allowedLinkTypes(), controls.includeLexical(),
                        callsFacetPolicy, controls.includeImportOnly());
        List<Diagnostic> walk = new ArrayList<>();
        if (!members.isEmpty()) {
            walk.add(memberRollupDiagnostic(originId, members.size(), traversal, generationId));
        }
        if (traversal.budgetExhausted()) {
            walk.add(callbacks.diagnostic("impact.search_budget_exhausted", DiagnosticSeverity.WARN,
                    "Impact blast-radius truncated at the node-visit budget for " + originId, generationId));
        }
        if (!traversal.depthFrontier().isEmpty()) {
            walk.add(depthLimitDiagnostic(originId, controls.maxDepth(), traversal.depthFrontier().size(),
                    generationId));
        }
        // Feature 197: enrichment stays over ALL hops pre-pagination, BEFORE the
        // hopDistance+artifactId sort; the snapshot local pinned above is threaded per-call (D1).
        List<ImpactHop> enriched = traversal.hops().stream()
                .map(hop -> enrichImpactHop(hop, snapshot))
                .sorted(impactOrder(settings))
                .toList();
        Diagnostic cycle = traversal.cycleDetected()
                ? callbacks.diagnostic("impact.cycle_detected", DiagnosticSeverity.WARN,
                        "Cycle detected in reverse dependency graph for " + originId, generationId)
                : null;
        return new OriginContribution(ImpactOrigin.RESOLVED, originId, resolution, originLocation, members,
                traversal, enriched, walk, cycle);
    }

    /**
     * Feature 229 (FR-005/FR-008): hop distance stays PRIMARY (blast-radius honesty — a closer dependent always
     * precedes a farther one), kindPriority is the SECONDARY tier (code/structural before known non-code, unknown in
     * the middle), artifactId the stable TERTIARY key. The tier classifier reads the runtime-injected
     * declaredArtifactKinds vocabulary (null-safe). Feature 531: the merged list sorts by the same order.
     */
    Comparator<ImpactHop> impactOrder(WalkSettings settings) {
        Set<String> declaredKinds = settings.kinds();
        return Comparator.comparingInt(ImpactHop::hopDistance)
                .thenComparingInt((ImpactHop h) -> io.effective.retrieval.core.runtime.impact.KindPriority
                        .tier(h.artifactKind(), declaredKinds))
                .thenComparing(ImpactHop::artifactId);
    }

    /** Feature 531 (T018): one memo per read model, so the span index and hashes survive across calls. */
    private final io.effective.retrieval.core.runtime.impact.diff.DiffIndexMemo diffIndexMemo =
            new io.effective.retrieval.core.runtime.impact.diff.DiffIndexMemo();

    io.effective.retrieval.core.runtime.impact.diff.DiffIndexMemo diffIndexMemo() {
        return diffIndexMemo;
    }

    private ImpactResult multiOriginImpact(ImpactQuery query) {
        return new MultiOriginImpact(this, callbacks, uncertaintyReadModel).run(query);
    }

    /**
     * Feature 512 (FR-003/FR-005): the walk stopped at {@code maxDepth} while {@code frontierNodes} artifacts at
     * that depth still had dependents it did not walk, so a larger {@code maxDepth} would add rows. INFO, not
     * WARN: the rows shown are correct, only bounded by the caller's own control. It names no frontier ids, so
     * its size does not grow with the graph.
     */
    private static Diagnostic depthLimitDiagnostic(String originId, int maxDepth, int frontierNodes,
            String generationId) {
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("maxDepth", maxDepth);
        details.put("frontierNodes", frontierNodes);
        return new Diagnostic("impact.depth_limit_reached", DiagnosticSeverity.INFO,
                "Impact walk stopped at maxDepth " + maxDepth + ": " + frontierNodes
                        + " artifact(s) at that depth have dependents not walked",
                List.of(originId), null, List.of(),
                "Raise maxDepth above " + maxDepth + " to see the dependents beyond that depth",
                generationId == null || generationId.isBlank() ? "not-indexed" : generationId,
                "core-runtime", details);
    }

    /**
     * Feature 512 (FR-001/FR-002): the resolved subject's own served location, derived exactly as
     * {@code get_artifact} derives it ({@link SourceLocationDeriver#served}). It reads the artifact through the
     * same snapshot-first, Lucene-fallback lookup the hops use. A resolved id with no stored artifact record
     * still gets a location, UNKNOWN/NONE, so the key is never silently absent on a resolved subject.
     */
    private SourceLocation originLocation(GraphSnapshot snapshot, String originId) {
        Optional<Artifact> artifact = snapshot.artifact(originId);
        if (artifact.isEmpty()) {
            artifact = callbacks.artifactById(originId);
        }
        return artifact.map(SourceLocationDeriver::served)
                .orElseGet(() -> new SourceLocation(null, null, null, RangePrecision.UNKNOWN, CoordinateSource.NONE));
    }

    /**
     * Feature 197 (FR-003, plan D1): SNAPSHOT-FIRST per impact hop — the call-scoped pinned
     * snapshot (parameter-threaded from the {@code impact()} wiring, NOT a field — cross-call
     * staleness trap, the 182 lesson) is the primary source; the Lucene lookup (now
     * {@code callbacks.artifactById}, formerly {@code artifactSearch.getById}) is the LAZY
     * snapshot-miss fallback (explicit sequential branch, never an eager {@code Optional.orElse}).
     * Deliberately NOT {@code getArtifact}: impact never had the legacy db.table resolve and
     * silently upgrading would change served bytes for legacy hop ids. The both-miss fallback bytes
     * ({@code kind="unknown"}, {@code name=artifactId}, {@code sourceLocation=null}) are preserved
     * exactly.
     */
    private ImpactHop enrichImpactHop(ImpactHop hop, GraphSnapshot snapshot) {
        Optional<Artifact> artifact = snapshot.artifact(hop.artifactId());
        if (artifact.isEmpty()) {
            artifact = callbacks.artifactById(hop.artifactId());
        }
        if (artifact.isEmpty()) {
            return new ImpactHop(hop.artifactId(), "unknown", hop.artifactId(), hop.hopDistance(),
                    hop.linkType(), null, hop.confidence(), hop.viaMember(), hop.linkSites(), hop.linkMembers(),
                    hop.linkFields());
        }
        Artifact value = artifact.get();
        return new ImpactHop(hop.artifactId(), value.kind(), value.name(), hop.hopDistance(), hop.linkType(),
                value.sourceLocation(), hop.confidence(), hop.viaMember(), hop.linkSites(), hop.linkMembers(),
                hop.linkFields());
    }

    /**
     * Feature 411 (FR-001): the origin's members are its outgoing {@code declares} targets that exist in
     * the snapshot, distinct and sorted. Selection reads the link, never a kind list, so any plugin that
     * emits {@code declares} gets the roll-up.
     */
    static List<String> declaredMembers(GraphSnapshot snapshot, String originId) {
        java.util.TreeSet<String> members = new java.util.TreeSet<>();
        for (io.effective.retrieval.core.api.model.Link link : snapshot.linksFrom(originId)) {
            if ("declares".equals(link.type()) && !link.targetId().equals(originId)
                    && snapshot.artifact(link.targetId()).isPresent()) {
                members.add(link.targetId());
            }
        }
        return List.copyOf(members);
    }

    /**
     * Feature 411 (FR-010): one INFO naming the roll-up's scope and how many members are credited with at
     * least one row after the merge. A member whose dependents all tie with the origin or a smaller member
     * id is not credited, so the count is not "members that have dependents" (diff gate).
     */
    private static Diagnostic memberRollupDiagnostic(String originId, int memberCount,
            ImpactTraversalResult traversal, String generationId) {
        int contributing = (int) traversal.hops().stream()
                .map(ImpactHop::viaMember)
                .filter(java.util.Objects::nonNull)
                .distinct()
                .count();
        return new Diagnostic("impact.member_rollup", DiagnosticSeverity.INFO,
                originId + " impact includes its " + memberCount + " declared " + plural(memberCount) + " ("
                        + contributing + " of them credited with a row).",
                List.of(originId), null, List.of(), null,
                generationId == null || generationId.isBlank() ? "not-indexed" : generationId, "core-runtime",
                java.util.Map.of("members", memberCount, "contributingMembers", contributing));
    }

    private static String plural(int count) {
        return count == 1 ? "member" : "members";
    }

    private CursorState decodeImpactCursor(String cursor, String generationId) {
        if (cursor == null || cursor.isBlank()) {
            return new CursorState(0, List.of());
        }
        // Feature 531 (FR-016): a multi-origin cursor replayed on a single-origin request names the mismatch.
        if (io.effective.retrieval.core.runtime.impact.multi.OriginCursor.isMultiCursor(cursor)) {
            return new CursorState(0, List.of(cursorMismatch(generationId)));
        }
        try {
            int offset = Integer.parseInt(new String(Base64.getDecoder().decode(cursor), StandardCharsets.UTF_8));
            if (offset < 0) {
                throw new IllegalArgumentException("offset must be non-negative");
            }
            return new CursorState(offset, List.of());
        } catch (RuntimeException ex) {
            return new CursorState(0, List.of(callbacks.diagnostic("impact.invalid_cursor", DiagnosticSeverity.WARN,
                    "Impact cursor is invalid; returning the first page.", generationId)));
        }
    }

    ImpactPage impactPage(List<ImpactHop> hops, int offset, int maxResults, int byteBound, String generationId) {
        int safeOffset = Math.min(Math.max(0, offset), hops.size());
        int end = safeOffset + Math.min(hops.size() - safeOffset, maxResults);
        List<ImpactHop> bounded = new ArrayList<>(hops.subList(safeOffset, end));
        while (!bounded.isEmpty() && serializedImpactBytes(bounded) > byteBound) {
            bounded.remove(bounded.size() - 1);
            end--;
        }
        if (bounded.isEmpty() && safeOffset < hops.size() && end == safeOffset) {
            int nextOffset = safeOffset + 1;
            return new ImpactPage(List.of(), nextOffset, nextOffset < hops.size(),
                    List.of(callbacks.diagnostic("impact.response_item_exceeds_bound", DiagnosticSeverity.WARN,
                            "A single impact result exceeded max_response_size and was skipped.", generationId)));
        }
        return new ImpactPage(List.copyOf(bounded), end, end < hops.size(), List.of());
    }

    // Feature 083 (Gate-2 Nit): single source of truth — ResponseEstimator.impactBytes — so the impact
    // response-size BOUNDING formula and the pageInfo.byteEstimate formula cannot drift.
    private int serializedImpactBytes(List<ImpactHop> hops) {
        return ResponseEstimator.impactBytes(hops);
    }

    Diagnostic cursorMismatch(String generationId) {
        return callbacks.diagnostic("impact.cursor_origin_mismatch", DiagnosticSeverity.WARN,
                "Impact cursor belongs to a different analysis or version; returning the first page.", generationId);
    }

    private record CursorState(int offset, List<Diagnostic> diagnostics) {
    }

    record ImpactPage(List<ImpactHop> hops, int nextOffset, boolean hasMore, List<Diagnostic> diagnostics) {
        ImpactPage {
            diagnostics = List.copyOf(diagnostics == null ? List.of() : diagnostics);
        }

        private ContinuationMetadata continuation(String originArtifactId, RetrievalControls controls) {
            if (!hasMore) {
                return null;
            }
            String cursor = Base64.getEncoder()
                    .encodeToString(String.valueOf(nextOffset).getBytes(StandardCharsets.UTF_8));
            return new ContinuationMetadata(cursor, nextOffset,
                    // Feature 412 (FR-002–FR-004): er's own impact subcommand, carrying page one's
                    // non-default controls so it pages the same list. FR-008: MCP impact has no
                    // link-type control, so "filter link types" is not a hint it can act on.
                    ImpactFollowupCommand.render(originArtifactId, controls, cursor),
                    List.of("lower max_depth", "raise max_results"),
                    true, List.of());
        }
    }
}
