package io.effective.retrieval.core.runtime.service;

import io.effective.retrieval.graph.snapshot.DefaultWalkPolicy;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.RetrievalStatus;
import io.effective.retrieval.core.api.model.SearchDiagnosticCodes;
import io.effective.retrieval.core.api.model.ChainDiagnosticCodes;
import io.effective.retrieval.core.api.model.IndexDiagnosticCodes;
import io.effective.retrieval.core.api.plugin.LexicalLinkTypes;
import io.effective.retrieval.core.api.plugin.LinkFieldProjection;
import io.effective.retrieval.core.runtime.index.StructuralPlausibilityRegistry;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Feature 326 (ROADMAP #144, stage (b) second slice) — the bounded graph-traversal implementation,
 * moved out of {@code RetrievalService} verbatim.
 *
 * <p>Unlike feature 325's {@code AgentSearchReadModel}, this type is <b>package-private</b>. It
 * lives in the same package as {@code RetrievalService}, so it needs no visibility concession at
 * all — the pattern {@code GraphQueryEngine} already follows in this package. Feature 325 recorded
 * that its own composer was {@code public} "only because Java has no modifier that expresses
 * 'visible inside this module'"; this slice declines to add a third such concession, and relocates
 * the composer to delete the other two.
 *
 * <p>The move is behaviour-preserving by construction: every statement below is the one that ran on
 * {@code RetrievalService} before this feature, with reads of state that stayed behind routed
 * through {@link ServiceCallbacks}. That is proved, not asserted — {@code golden326/} holds eleven
 * traverse envelopes captured from the unchanged implementation before a line of this file existed,
 * and {@code TraverseEnvelopeByteIdentityTest} compares against them byte-for-byte.
 *
 * <p>The public {@code traverse} / {@code traverseWithSnapshot} entry points, the four
 * {@code TRAVERSE_*} constants and every public nested {@code Traverse*} type stay declared on the
 * facade: 8 production and 33 test files name them, and moving public API is not this slice's job.
 */
final class TraverseReadModel {

    /**
     * The narrow seam back to the state that stayed on {@code RetrievalService}.
     *
     * <p>Deliberately NOT {@code RetrievalService} itself: passing the service would point this type
     * straight back at the god object being decomposed and decouple nothing (feature 325's D3, and
     * FR-007 here).
     *
     * <p>Two operations carry a rule that a reader would otherwise get wrong:
     *
     * <ul>
     *   <li>{@link #traceNodeBudget()} MUST be invoked per call. The underlying field is mutable via
     *       the public {@code withTraceNodeBudget(int)} setter, and this read model is cached in a
     *       {@code volatile} field on the facade, so capturing the budget at construction would
     *       silently ignore every later change. It would also pass the entire suite: all three
     *       existing call sites set the budget before the first traverse.
     *       {@code TraceNodeBudgetMutabilityGuardTest} sets it after.
     *   <li>{@link #loadGraphSnapshot()} MUST be the direct store load. It must NOT be implemented
     *       with {@code resolveActiveSnapshot()}, which null-guards, probes {@code Files.exists} and
     *       swallows {@code RuntimeException} into {@code null} — that would convert a propagated
     *       load failure into a null snapshot and silently skip {@code whyNot} classification.
     *       {@code TraverseSnapshotLoadFailureGuardTest} pins the propagation.
     * </ul>
     */
    interface ServiceCallbacks {

        /** All five collaborators present. Distinct from {@code status()} being resolvable. */
        boolean isWired();

        /** The manifest-derived status; its {@code freshness()} is NOT the raw field below. */
        RetrievalStatus status();

        /** The raw {@code freshness} field — a different vocabulary from {@code status().freshness()}. */
        String freshness();

        /** Shared with {@code tracePath}'s freshness short-circuit, so it stays on the facade. */
        List<String> freshnessDiagnostics();

        /** The load-time drift flag. */
        boolean driftDetectedOnLoad();

        /** Direct store load. See the class-level rule above — never a swallowing wrapper. */
        GraphSnapshot loadGraphSnapshot();

        /** Read per call. See the class-level rule above — never captured. */
        int traceNodeBudget();

        /** The artifact fetch, exposed rather than a rendered location, so {@code buildPath} moves verbatim. */
        Optional<Artifact> artifactById(String artifactId);

        /** Feature 529: the served-field projection of the service's walker; none for a harness without one. */
        default LinkFieldProjection linkFieldProjection() {
            return LinkFieldProjection.NONE;
        }
    }

    private final ServiceCallbacks callbacks;

    TraverseReadModel(ServiceCallbacks callbacks) {
        this.callbacks = callbacks;
    }

    RetrievalService.TraverseWithSnapshot traverseWithSnapshot(RetrievalService.TraverseQuery query) {
        RetrievalService.TraverseQuery q = query == null ? RetrievalService.TraverseQuery.defaults() : query;
        if (q.fromArtifactId() == null || q.fromArtifactId().isBlank()) {
            String currentFreshness = callbacks.isWired() ? callbacks.status().freshness() : callbacks.freshness();
            return new RetrievalService.TraverseWithSnapshot(
                    new RetrievalService.TraverseResult(currentFreshness, List.of(), false, List.of("traverse.invalid_artifact_id")),
                    null);
        }
        boolean targetMode = q.toArtifactId() != null && !q.toArtifactId().isBlank();
        // Feature 176 (C3): in target (path-query) mode reproduce trace_path's depth-20 search
        // envelope when the caller did not override maxDepth (q.maxDepth()<=0 → default applies).
        int requestedDepth = (targetMode && q.maxDepth() <= 0) ? RetrievalService.TRAVERSE_MAX_DEPTH_CAP : q.maxDepth();
        int maxDepth = clampTraverse(requestedDepth, RetrievalService.TRAVERSE_MAX_DEPTH_CAP, RetrievalService.TRAVERSE_DEFAULT_MAX_DEPTH);
        int maxPaths = clampTraverse(q.maxPaths(), RetrievalService.TRAVERSE_MAX_PATHS_CAP, RetrievalService.TRAVERSE_DEFAULT_MAX_PATHS);
        if (!callbacks.isWired()) {
            return new RetrievalService.TraverseWithSnapshot(
                    new RetrievalService.TraverseResult(callbacks.freshness(), List.of(), false, callbacks.freshnessDiagnostics()), null);
        }
        RetrievalStatus s = callbacks.status();
        if ("NOT_INDEXED".equals(s.freshness())) {
            return new RetrievalService.TraverseWithSnapshot(
                    new RetrievalService.TraverseResult("NOT_INDEXED", List.of(), false, List.of(SearchDiagnosticCodes.NOT_INDEXED)), null);
        }
        // Feature 060 C1 / T014: read-through under PARTIAL-with-drift.
        // Other PARTIAL causes (index.partial_index / index.incompatible_index)
        // still short-circuit because the snapshot may not be loadable.
        // Feature 337 (D7/FR-003): implausibility joins the drift READ-THROUGH arm rather than the
        // short-circuit. The comment above states the principle this follows — the short-circuit exists
        // "because the snapshot may not be loadable", and an implausible generation loads fine; it is the
        // graph SHAPE that is suspect. Short-circuiting would return an empty path list for EVERY query
        // against such a generation, suppressing true positives in the name of honesty and leaving
        // retrieval.stale_generation as the only stated reason — exactly the masking SC-009 detects.
        // A generation that is ALSO missing its snapshot is handled by the catch below, NOT by
        // pre-screening this condition on status codes. That distinction is load-bearing and was got
        // wrong once: status() emits retrieval.stale_generation for a mere generation MISMATCH as well
        // as for an absent snapshot, so any pre-screen keyed on it short-circuits generations that
        // would have walked perfectly well. See the catch for the full rationale.
        boolean implausible = StructuralPlausibilityRegistry.implausible(s.diagnostics());
        // Feature 345 (F1): an INVALID generation satisfied every condition of the early return below,
        // so traverse short-circuited it to an empty path list whose single stated reason was
        // retrieval.stale_generation — a false statement about a generation that is current and merely
        // incomplete. Keyed on the DEMOTER set, not on 337's absence-unreliable set: index.census_missing
        // is deliberately outside the latter, and keying on it would leave the FR-037 shape still taking
        // the early return, i.e. F1 surviving its own fix on a second code.
        boolean invalidDemoted = StructuralPlausibilityRegistry.demotesToInvalid(s.diagnostics());
        if (!"FRESH".equals(s.freshness()) && !callbacks.driftDetectedOnLoad() && !implausible
                && !invalidDemoted) {
            return new RetrievalService.TraverseWithSnapshot(
                    new RetrievalService.TraverseResult(s.freshness(), List.of(), false, List.of("retrieval.stale_generation")), null);
        }
        GraphSnapshot snapshot;
        try {
            snapshot = callbacks.loadGraphSnapshot();
        } catch (RuntimeException ex) {
            // Feature 337: the read-through above is deliberately NOT pre-screened by inspecting status
            // codes. status() emits retrieval.stale_generation for a mere generation MISMATCH as well as
            // for a missing snapshot, so screening on it would short-circuit a generation whose snapshot
            // loads perfectly well — returning zero paths for every query and destroying "presence
            // survives, absence does not" (plan D7). The load is attempted, and only a real failure
            // degrades.
            //
            // The catch is scoped to the implausible arm on purpose: TraverseSnapshotLoadFailureGuardTest
            // pins that a load failure PROPAGATES on every other path, and impact/query_graph each carry
            // their own catch. Without this, an implausible generation that also lost its snapshot would
            // throw out of traverse() and explain_related() rather than degrade.
            //
            // Feature 345: widened in the SAME change as the admission above. Admitting an INVALID
            // generation past the read-through guard without widening this catch converts a coverage
            // demotion into a THROW for every generation that also lost its snapshot.
            if (!implausible && !invalidDemoted) {
                throw ex;
            }
            // Built from the reasons ACTUALLY present. retrieval.stale_generation belongs to today's
            // 337 arm only: a demoter-only degrade that asserted staleness would reinstate F1 inside
            // the catch that was widened to fix it.
            List<String> degraded = new ArrayList<>();
            if (implausible) {
                degraded.add("retrieval.stale_generation");
                degraded.add(IndexDiagnosticCodes.IMPLAUSIBLE_HISTOGRAM);
            } else if (invalidDemoted && genuinelyStale(s)) {
                // Feature 345 (final review round 3, I3): a generation can be stale AND coverage-violating.
                // INVALID wins the aggregate (FR-035), but the LOSING demoter keeps its diagnostic — and
                // the read surface is where an agent looks. Read from the status rather than inferred from
                // the aggregate, which by construction can only show the winner.
                degraded.add("retrieval.stale_generation");
            }
            degraded.addAll(StructuralPlausibilityRegistry.demoterCodesIn(s.diagnostics()));
            return new RetrievalService.TraverseWithSnapshot(
                    new RetrievalService.TraverseResult(s.freshness(), List.of(), false,
                            List.copyOf(degraded)), null);
        }
        Set<String> linkFilter = q.linkTypeFilter() == null ? Set.of()
                : q.linkTypeFilter().stream().filter(t -> t != null && !t.isBlank())
                        .collect(java.util.stream.Collectors.toUnmodifiableSet());
        RetrievalService.TraverseDirection direction = q.direction() == null ? RetrievalService.TraverseDirection.FORWARD : q.direction();
        // One extra path distinguishes a result-count cutoff from an exact fit.
        BfsResult bfs = bfsPaths(snapshot, q.fromArtifactId(), q.toArtifactId(),
                maxDepth, maxPaths + 1, linkFilter, direction, targetMode, q.includeLexical());
        boolean truncated = bfs.budgetExhausted() || bfs.paths().size() > maxPaths;
        List<RetrievalService.TraversePath> paths = bfs.paths().size() > maxPaths
                ? List.copyOf(bfs.paths().subList(0, maxPaths)) : bfs.paths();
        CallerMetadata callers = reverseCallerMetadata(snapshot, q.fromArtifactId(), direction,
                targetMode, maxDepth, linkFilter);
        // Feature 060 C1 / T014: surface the drift diagnostic when read-through
        // happened under PARTIAL-with-drift so callers know the read may be incomplete.
        // Feature 337: an implausible generation reports its own freshness (PARTIAL), never "FRESH" —
        // it was read through, not certified.
        String reportedFreshness =
                callbacks.driftDetectedOnLoad() || implausible || invalidDemoted ? s.freshness() : "FRESH";
        List<String> diagnostics = new ArrayList<>();
        if (callbacks.driftDetectedOnLoad()) {
            diagnostics.add(ChainDiagnosticCodes.GENERATION_DRIFT);
        }
        // Feature 337 (FR-003): carried on the WALKED result, so an empty path list is accompanied by
        // the reason it cannot be read as graph absence. Both codes appear when both causes hold.
        if (implausible) {
            diagnostics.add(IndexDiagnosticCodes.IMPLAUSIBLE_HISTOGRAM);
        }
        // Feature 345 (final review round 3, I3): the losing demoter keeps its diagnostic here too. Safe
        // to carry onto a WALKED result only because ExplainRelatedFormatter's staleness short-circuit is
        // guarded by the demoter set in the SAME change — unguarded, this code would convert a completed
        // walk into a freshness why-not there.
        if (!implausible && invalidDemoted && genuinelyStale(s)) {
            diagnostics.add("retrieval.stale_generation");
        }
        // Feature 345: the demoter code(s) ride the WALKED result for the same reason — otherwise an
        // agent reading an empty path list on an INVALID generation has no stated reason at all.
        diagnostics.addAll(StructuralPlausibilityRegistry.demoterCodesIn(s.diagnostics()));
        if (bfs.budgetExhausted()) {
            diagnostics.add("trace.search_budget_exhausted");
        }
        // Feature 254: classify an EMPTY result ONCE over the pinned snapshot (FR-001/R2). This is the
        // single shared seam BOTH facades route through; the four pre-load short-circuits above return
        // before the snapshot is loaded, so whyNot is structurally absent on freshness/invalid paths.
        io.effective.retrieval.core.runtime.explain.TraverseWhyNot whyNot = null;
        if (paths.isEmpty() && snapshot != null) {
            whyNot = io.effective.retrieval.core.runtime.explain.TraverseWhyNotClassifier
                    .classify(q, new RetrievalService.TraverseResult(reportedFreshness, paths, truncated,
                            List.copyOf(diagnostics)), snapshot)
                    .orElse(null);
            // Feature 345 (final review round 3, I2/C1): FR-033 requires the SUPPRESSION MESSAGE to carry
            // the census figure, and traverse had no message at all — its only carrier was a bare code
            // string, so the numerator/denominator were absent from the whole payload. Worse, the
            // classifier's rule-4 fallback states "No path was found ... within the searched bounds",
            // which is an assertion about the GRAPH; on a generation whose own extractors contributed
            // nothing that assertion is exactly the absence-as-fact claim 337 exists to suppress.
            // Keyed on the ONE absence-unreliable predicate FR-033 names, never on a second coverage-only
            // path — a second suppression path is what FR-033 forbids building.
            if (StructuralPlausibilityRegistry.absenceUnreliableByCode(diagnostics)) {
                whyNot = absenceNotTrustworthy(s);
            }
        }
        return new RetrievalService.TraverseWithSnapshot(
                new RetrievalService.TraverseResult(reportedFreshness, paths, truncated, List.copyOf(diagnostics), whyNot,
                        callers.confidences(), callers.via(),
                        // Feature 339: the requested scope, so the completeness block reports the posture
                        // of the types this walk could traverse rather than of the whole registry.
                        q.linkTypeFilter() == null ? java.util.Set.of() : q.linkTypeFilter()),
                snapshot);
    }

    /**
     * Feature 345 (final review round 3, I3) — do this status's generations ACTUALLY differ?
     *
     * <p>Asked of the diagnostics rather than of the aggregate, because the aggregate can only ever show
     * the WINNER of FR-035's total order: {@code INVALID} outranks {@code STALE}, so a generation that is
     * both reads as {@code INVALID} and the staleness survives in nothing else.
     *
     * <p><b>And asked of the generation IDS as well, which is the load-bearing half.</b> The comment at
     * the read-through guard above spells out why: {@code status()} emits
     * {@code retrieval.stale_generation} for an ABSENT SNAPSHOT exactly as it does for a real generation
     * mismatch, and those are different facts. On the absent-snapshot path the ids agree, the degrade
     * already states its own reason, and carrying a staleness claim there would publish "Lucene and graph
     * generations differ" about generations that do not — the same false statement F1 removed, arriving
     * through the fix for a different finding. Both existing degrade cells go red on the looser form,
     * which is how this distinction was found rather than argued.
     */
    private static boolean genuinelyStale(RetrievalStatus status) {
        boolean claimed = status.diagnostics() != null && status.diagnostics().stream()
                .anyMatch(d -> d != null && "retrieval.stale_generation".equals(d.code()));
        return claimed && !java.util.Objects.equals(
                status.artifactGenerationId(), status.graphGenerationId());
    }

    /**
     * Feature 345 (final review round 3) — traverse's index-claim why-not, replacing a graph claim.
     *
     * <p>The message is built from the served status's diagnostics, so it states the ACTUAL violation
     * kind and carries the census figure (FR-033). It is deliberately the same builder
     * {@code ExplainRelatedFormatter} uses: two literal copies of a sentence about the same verdict is
     * precisely how the two surfaces would drift into disagreeing about one generation.
     */
    private static io.effective.retrieval.core.runtime.explain.TraverseWhyNot absenceNotTrustworthy(
            RetrievalStatus status) {
        String message = StructuralPlausibilityRegistry.absenceUnreliableMessage(status.diagnostics(),
                "An empty result therefore cannot be read as 'no path exists'.");
        return new io.effective.retrieval.core.runtime.explain.TraverseWhyNot(
                io.effective.retrieval.core.runtime.explain.TraverseWhyNot.ABSENCE_NOT_TRUSTWORTHY,
                message != null ? message
                        : "This generation carries a verdict that makes an absence claim untrustworthy, "
                                + "so an empty result cannot be read as 'no path exists'.",
                "Re-index the project (index --force) and retry; treat this empty result as unknown, "
                        + "not as proof that no path exists.");
    }

    private record CallerMetadata(Map<String, Confidence> confidences, Map<String, String> via) {}

    private CallerMetadata reverseCallerMetadata(GraphSnapshot snapshot, String fromId,
            RetrievalService.TraverseDirection direction, boolean targetMode, int maxDepth, Set<String> linkFilter) {
        if (direction != RetrievalService.TraverseDirection.REVERSE || targetMode) {
            return new CallerMetadata(Map.of(), Map.of());
        }
        // The reverse discovery walk already enumerates the eligible routes with their real edges.
        // The union supplies direct/indirect caller metadata without manufacturing another path.
        var union = new io.effective.retrieval.graph.snapshot.PolymorphicCallerUnion();
        var result = union.compute(snapshot, fromId,
                io.effective.retrieval.graph.snapshot.PolymorphicCallerUnion.Mode.CALLER_ENUMERATION,
                maxDepth, callbacks.traceNodeBudget(), linkFilter);
        Map<String, Confidence> confidences = new java.util.LinkedHashMap<>();
        Map<String, String> via = new java.util.LinkedHashMap<>();
        for (var member : result.members()) {
            confidences.put(member.artifactId(), member.confidence());
            via.put(member.artifactId(), member.via());
        }
        return new CallerMetadata(confidences, via);
    }

    /** Feature 176 (C3): bfsPaths result + whether the target-mode node budget was exhausted. */
    private record BfsResult(List<RetrievalService.TraversePath> paths, boolean budgetExhausted) {}

    private static int clampTraverse(int v, int hi, int defaultValue) {
        if (v <= 0) return defaultValue;
        return Math.min(v, hi);
    }

    /**
     * Feature 287 (FR-021): the {@code includeLexical}-aware walk. When {@code linkFilter} is empty
     * (the unrestricted walk) and {@code includeLexical} is false, a `lexical.*` edge is excluded from
     * path enumeration — the tier stays quarantined by default. When {@code linkFilter} is non-empty
     * (scoped) and explicitly names a `lexical.*` type, that type is eligible regardless of
     * {@code includeLexical} (scoped-opt-in symmetry with the impact chokepoint, FR-020).
     */
    private BfsResult bfsPaths(GraphSnapshot snapshot, String fromId, String toId,
                                        int maxDepth, int maxPaths,
                                        Set<String> linkFilter, RetrievalService.TraverseDirection direction,
                                        boolean populateEvidence, boolean includeLexical) {
        boolean targetSet = toId != null && !toId.isBlank();
        // The caller has already applied freshness/load rules. A known self path needs no edge work;
        // missing ids fall through so their existing budget diagnostics and why-not remain unchanged.
        if (targetSet && fromId.equals(toId) && snapshot != null && snapshot.exists(fromId)) {
            return new BfsResult(List.of(buildPath(new TraverseCandidate(List.of(fromId), List.of()),
                    populateEvidence)), false);
        }
        TargetWorkBudget work = targetSet ? new TargetWorkBudget(callbacks.traceNodeBudget()) : null;
        if (work != null && !work.admitCandidate()) {
            return new BfsResult(List.of(), true);
        }
        List<RetrievalService.TraversePath> results = new ArrayList<>();
        java.util.Deque<TraverseCandidate> queue = new java.util.ArrayDeque<>();
        queue.add(new TraverseCandidate(List.of(fromId), List.of()));
        boolean budgetExhausted = false;
        while (!queue.isEmpty() && results.size() < maxPaths) {
            TraverseCandidate candidate = queue.removeFirst();
            String last = candidate.artifactIds.getLast();
            if (targetSet && last.equals(toId) && !fromId.equals(toId)) {
                results.add(buildPath(candidate, populateEvidence));
                continue;
            }
            // After a cutoff, keep already admitted target paths without opening more adjacency.
            if (budgetExhausted || candidate.edges.size() >= maxDepth) {
                continue;
            }
            scan:
            for (Iterable<Link> adjacency : adjacency(snapshot, last, direction)) {
                for (Iterator<Link> edges = adjacency.iterator(); edges.hasNext();) {
                    if (work != null && !work.inspectEdge()) {
                        budgetExhausted = true;
                        break scan;
                    }
                    Link link = edges.next();
                    if (!linkEligible(link, linkFilter, includeLexical)) {
                        continue;
                    }
                    String next = last.equals(link.sourceId()) ? link.targetId() : link.sourceId();
                    if (candidate.artifactIds.contains(next)) {
                        continue;
                    }
                    if (work != null && !work.admitCandidate()) {
                        budgetExhausted = true;
                        break scan;
                    }
                    List<String> nextIds = new ArrayList<>(candidate.artifactIds);
                    nextIds.add(next);
                    List<Link> nextEdges = new ArrayList<>(candidate.edges);
                    nextEdges.add(link);
                    TraverseCandidate extended = new TraverseCandidate(nextIds, nextEdges);
                    if (!targetSet) {
                        results.add(buildPath(extended, false));
                        if (results.size() >= maxPaths) {
                            break scan;
                        }
                    }
                    queue.addLast(extended);
                }
            }
        }
        return new BfsResult(results, budgetExhausted);
    }

    private static List<Iterable<Link>> adjacency(GraphSnapshot snapshot, String nodeId,
            RetrievalService.TraverseDirection direction) {
        return switch (direction) {
            case FORWARD -> List.of(snapshot.linksFrom(nodeId));
            case REVERSE -> List.of(snapshot.linksTo(nodeId));
            case BOTH -> List.of(snapshot.linksFrom(nodeId), snapshot.linksTo(nodeId));
        };
    }

    private static boolean linkEligible(Link link, Set<String> scope, boolean includeLexical) {
        // Feature 490 (W5): unscoped, a default-excluded link is not walked; a scope naming its type admits it.
        return scope.isEmpty()
                ? (includeLexical || !link.type().startsWith(LexicalLinkTypes.NAMESPACE))
                        && DefaultWalkPolicy.counts(link, false)
                : scope.contains(link.type());
    }

    private static final class TargetWorkBudget {
        private int candidates;
        private long edgeReads;

        private TargetWorkBudget(int limit) {
            candidates = limit;
            edgeReads = 16L * limit;
        }

        private boolean admitCandidate() {
            return candidates-- > 0;
        }

        private boolean inspectEdge() {
            return edgeReads-- > 0;
        }
    }

    private RetrievalService.TraversePath buildPath(TraverseCandidate cand, boolean populateEvidence) {
        double totalConfidence = cand.edges.isEmpty() ? 1.0
                : cand.edges.stream().mapToDouble(this::confidenceWeight)
                        .reduce(1.0, (a, b) -> a * b);
        // Feature 176 (Option A): in target (path-query) mode, populate per-node sourceLocations
        // (mirroring traceHops) and per-edge linkReasons so the absorbed trace_path evidence is
        // preserved. Discovery mode passes populateEvidence=false → empty lists → zero drift.
        List<String> sourceLocations = List.of();
        List<String> linkReasons = List.of();
        if (populateEvidence) {
            sourceLocations = cand.artifactIds.stream()
                    .map(id -> callbacks.artifactById(id).map(Artifact::sourceLocation).orElse(""))
                    .map(loc -> loc == null ? "" : loc)
                    .toList();
            linkReasons = cand.edges.stream()
                    .map(Link::reason)
                    .map(reason -> reason == null ? "" : reason)
                    .toList();
        }
        // Feature 490 (R6): the crossed links' site kinds, only when at least one edge carries them.
        List<List<String>> sites = cand.edges.stream().map(DefaultWalkPolicy::sitesOf).toList();
        List<List<String>> linkSites = sites.stream().allMatch(java.util.Objects::isNull) ? null
                : sites.stream().map(edge -> edge == null ? List.<String>of() : edge).toList();
        // Feature 529: the crossed links' served fields, likewise only when at least one edge projects.
        LinkFieldProjection projection = callbacks.linkFieldProjection();
        List<Map<String, Object>> fields = cand.edges.stream().map(projection::project).toList();
        List<Map<String, Object>> linkFields = fields.stream().allMatch(java.util.Objects::isNull) ? null
                : fields.stream().map(edge -> edge == null ? Map.<String, Object>of() : edge).toList();
        return new RetrievalService.TraversePath(List.copyOf(cand.artifactIds),
                cand.edges.stream().map(Link::type).toList(),
                cand.edges.size(), totalConfidence, sourceLocations, linkReasons, linkSites, linkFields, List.copyOf(cand.edges));
    }

    private double confidenceWeight(Link link) {
        return switch (link.confidence()) {
            case EXACT -> 1.0;
            case INFERRED -> 0.8;
            case HEURISTIC -> 0.6;
            case MANUAL -> 0.9;
        };
    }


    private record TraverseCandidate(List<String> artifactIds, List<Link> edges) {}
}
