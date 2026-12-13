package io.effective.retrieval.graph.snapshot;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * CG2 (Feature 274) — the query-time polymorphic caller/impact union over CG1 {@code overrides} edges.
 *
 * <p>The single-implementor redirect is retired (the {@code calls} edge attaches to the static interface
 * method). This service restores polymorphic recall at QUERY time: for a queried method M it expands across
 * the {@code overrides} hierarchy with a single, depth-unified, role-gated breadth-first search (spec
 * FR-005/FR-006/FR-008a/FR-008b). One traversal, two result-membership {@link Mode modes}:
 *
 * <ul>
 *   <li>{@link Mode#CALLER_ENUMERATION} (the {@code traverse} REVERSE / "who calls M" surface): result =
 *       direct callers of M ∪ callers of every method transitively overriding M (DOWN only). Override
 *       methods are traversal waypoints, NOT result members (FR-005).</li>
 *   <li>{@link Mode#IMPACT} (the {@code impact} / {@code validate_refactoring} blast radius): result = M's
 *       direct callers ∪ transitive DOWN override methods ∪ their callers ∪ transitive UP overridden super
 *       methods (methods only, NOT super callers) — BOTH directions (FR-006).</li>
 * </ul>
 *
 * <p><b>Role-gated neighbor rule (FR-008b — prevents callers-of-callers and super-method callers):</b>
 * QUERIED expands to DOWN overriders + direct callers (+ UP supers in IMPACT mode); a DOWN_OVERRIDE expands
 * to deeper overriders + its callers; an UP_SUPER expands to higher supers ONLY (calls-terminal); a CALLER
 * is terminal (no expansion). The BFS is depth-unified with an ascending-artifactId tie-break, so the set
 * admitted before a budget/depth cutoff is deterministic and the result is sorted ascending by artifactId.
 *
 * <p><b>Bound (FR-008/FR-008a):</b> reuses {@link GraphTraversalService#DEFAULT_MAX_VISITED_NODES} (node
 * budget) + a per-request {@code maxDepth} (the existing traverse depth caps). The queried node M counts as
 * the first visited node. Each first-visit of a node counts once; re-encounters (dedup) do not. Each hop
 * ({@code overrides} or {@code calls}) advances depth by one. Depth limits expansion. A denied node
 * admission sets {@link UnionResult#budgetExhausted()}.
 *
 * <p>A non-empty link scope gates both calls and overrides before the union admits a node.
 *
 * <p><b>Confidence (FR-010):</b> a pure-indirect caller (reached via ≥1 {@code overrides} hop, no direct
 * {@code calls} edge to M) is {@link Confidence#INFERRED}; a direct caller keeps its stored {@code calls}
 * confidence. The direct path is authoritative — a dual-path caller appears once with its direct confidence.
 */
public final class PolymorphicCallerUnion {

    /** The {@code overrides} link-type string CG1 emits (subtype method → overridden super method). */
    static final String OVERRIDES = "overrides";
    /** The {@code calls} link-type string (caller method → callee method). */
    static final String CALLS = "calls";

    public enum Mode { CALLER_ENUMERATION, IMPACT }

    public enum Role { QUERIED, DOWN_OVERRIDE, UP_SUPER, CALLER }

    /**
     * A union member. {@code via = "overrides"} when reached through ≥1 {@code overrides} hop; {@code "calls"}
     * for a direct caller of M. {@code confidence} is the per-member query-result confidence (FR-010).
     * {@code depth} is the BFS hop distance from the queried method M (≥1 for any member) — drives the
     * {@code impact} hopDistance surface.
     */
    public record Member(String artifactId, Role role, Confidence confidence, String via, int depth) {
    }

    /** The bounded union result. {@code nodesVisited} counts M + every first-visited node (FR-008a). */
    public record UnionResult(List<Member> members, boolean budgetExhausted, int nodesVisited,
            Map<String, List<PathStep>> callerPaths) {
        public UnionResult {
            members = List.copyOf(members == null ? List.of() : members);
            callerPaths = Map.copyOf(callerPaths == null ? Map.of() : callerPaths);
        }
    }

    /**
     * One step of a reconstructed caller path: {@code artifactId} is the node reached, {@code linkType} the
     * edge type traversed to reach it from the previous step. The path for a caller starts at the queried
     * method M and ends at the caller, passing through any {@code overrides} waypoint(s) — so the path is
     * honest about HOW the caller was reached (FR-005 / data-model TraversePath policy).
     */
    public record PathStep(String artifactId, String linkType) {
    }

    /**
     * Internal predecessor record: who reached this node ({@code fromId}), via which edge ({@code linkType})
     * and that edge's stored {@code confidence}. Drives path reconstruction + member confidence.
     */
    private record Pred(String fromId, String linkType, Confidence confidence) {
    }

    /**
     * Compute the bounded polymorphic union for {@code queriedId} under {@code mode}.
     *
     * @param maxVisitedNodes the node-visit budget (caller passes {@link GraphTraversalService#DEFAULT_MAX_VISITED_NODES}).
     * @param maxDepth the per-request depth cap (the existing traverse depth cap).
     * @param allowedLinkTypes the consumer's link-type scope; empty = unrestricted.
     */
    public UnionResult compute(GraphSnapshot snapshot, String queriedId, Mode mode, int maxDepth,
            int maxVisitedNodes, Set<String> allowedLinkTypes) {
        return compute(snapshot, queriedId, mode, maxDepth, maxVisitedNodes, allowedLinkTypes, null);
    }

    /**
     * Feature 343: the {@link CallsFacetPolicy}-aware overload. The policy gates the union's TWO
     * {@code calls}-reading loops and nothing else — {@code Mode}, {@code overridesPermitted}, the
     * DOWN_OVERRIDE loop and the UP_SUPER loop are untouched, so a dependent reachable only through
     * {@code overrides} still appears with {@code includeMay = false} (FR-012 / SC-005).
     *
     * <p>Both loops must be gated, not one. {@code directCallerConfidence} is read in {@link #assemble} to
     * OVERRIDE a node's BFS role to {@code CALLER}, so a node dropped by the neighbor loop would be
     * promoted straight back to a direct caller if the up-front loop were left unfiltered.
     *
     * <p>A {@code null} policy is the identity. Applying the gate before {@code directCallerConfidence.put}
     * and before {@code byId.putIfAbsent} keeps it ahead of {@code visited.put} and the node-visit budget,
     * so a filtered hop can never cause a false {@code impact.search_budget_exhausted}.
     */
    public UnionResult compute(GraphSnapshot snapshot, String queriedId, Mode mode, int maxDepth,
            int maxVisitedNodes, Set<String> allowedLinkTypes, CallsFacetPolicy callsFacetPolicy) {
        return compute(snapshot, queriedId, mode, maxDepth, new GraphNodeBudget(maxVisitedNodes),
                allowedLinkTypes, callsFacetPolicy);
    }

    UnionResult compute(GraphSnapshot snapshot, String queriedId, Mode mode, int maxDepth,
            GraphNodeBudget budget, Set<String> allowedLinkTypes, CallsFacetPolicy callsFacetPolicy) {
        return compute(snapshot, queriedId, mode, maxDepth, budget, allowedLinkTypes, callsFacetPolicy, true,
                Set.of());
    }

    /**
     * Feature 411: the roll-up knobs. {@code upward = false} switches off the IMPACT-mode expansion to
     * overridden super-methods, so none is visited or admitted to the budget (spec FR-005).
     * {@code excluded} drops neighbors before the visited check and the budget (FR-003, the
     * rolled-up type's origin set). {@code (true, empty)} is the identity.
     */
    UnionResult compute(GraphSnapshot snapshot, String queriedId, Mode mode, int maxDepth,
            GraphNodeBudget budget, Set<String> allowedLinkTypes, CallsFacetPolicy callsFacetPolicy,
            boolean upward, Set<String> excluded) {
        return compute(snapshot, queriedId, mode, maxDepth, budget, allowedLinkTypes, callsFacetPolicy, upward,
                excluded, null);
    }

    /**
     * Feature 512 (FR-003/FR-004): {@code frontier}, when non-null, receives each node dequeued at depth
     * {@code maxDepth} mapped to the neighbors {@link #neighborsFor} would give it, so the role gating
     * ({@code UP_SUPER} over outgoing {@code overrides}, a {@code CALLER} that does not expand) and the excluded
     * set are exactly the walk's own. Recording reads only: the budget, {@code visited} and the queue are untouched.
     */
    UnionResult compute(GraphSnapshot snapshot, String queriedId, Mode mode, int maxDepth,
            GraphNodeBudget budget, Set<String> allowedLinkTypes, CallsFacetPolicy callsFacetPolicy,
            boolean upward, Set<String> excluded, Map<String, Set<String>> frontier) {
        if (snapshot == null || queriedId == null || queriedId.isBlank() || maxDepth < 0) {
            return new UnionResult(List.of(), false, 0, Map.of());
        }
        if (!budget.admit(queriedId)) {
            return new UnionResult(List.of(), true, 0, Map.of());
        }
        boolean unrestricted = allowedLinkTypes == null || allowedLinkTypes.isEmpty();
        boolean overridesPermitted = unrestricted || allowedLinkTypes.contains(OVERRIDES);
        boolean callsPermitted = unrestricted || allowedLinkTypes.contains(CALLS);

        // visited: artifactId -> the role it was first visited as (dedup is by artifactId, FR-008a).
        Map<String, Role> visited = new HashMap<>();
        // first-visit BFS depth per node (drives the impact hopDistance surface).
        Map<String, Integer> depthByNode = new HashMap<>();
        // predecessor chain for path reconstruction + member confidence: node -> (from, linkType, edgeConf).
        Map<String, Pred> predecessor = new HashMap<>();
        // confidence of the stored `calls` edge for a direct caller of M (direct-wins, FR-010).
        Map<String, Confidence> directCallerConfidence = new HashMap<>();

        // Direct callers of M are recorded UP FRONT (before the BFS role race) so a node that BOTH overrides
        // M AND directly calls M (the super.m() / interface-typed self-delegation shape) is recognized as a
        // direct caller even if the overrides loop wins its first-visit role (DOWN_OVERRIDE). The direct call
        // path is authoritative (FR-010): such a node surfaces as a CALLER with its DIRECT confidence/via,
        // not the via-overrides INFERRED downgrade.
        if (callsPermitted && maxDepth > 0) {
            for (Link link : snapshot.linksTo(queriedId)) {
                // Feature 343: the calls-facet gate runs BEFORE the put — this map is what promotes a node back
                // to CALLER in assemble(), so gating only the neighbor loop below would let a filtered `may`
                // caller re-enter as a direct caller.
                if (CALLS.equals(link.type()) && !link.sourceId().equals(queriedId)
                        && CallsFacetPolicy.keep(callsFacetPolicy, link)) {
                    directCallerConfidence.put(link.sourceId(), link.confidence());
                }
            }
        }

        ArrayDeque<Frontier> queue = new ArrayDeque<>();
        // M counts as the first visited node (FR-008a — no off-by-one).
        visited.put(queriedId, Role.QUERIED);
        boolean budgetExhausted = false;
        queue.add(new Frontier(queriedId, 0, Role.QUERIED));

        while (!queue.isEmpty()) {
            Frontier current = queue.removeFirst();
            if (current.depth() >= maxDepth) {
                if (frontier != null) {
                    for (Neighbor n : neighborsFor(snapshot, current, mode, overridesPermitted && upward,
                            overridesPermitted, callsPermitted, callsFacetPolicy, excluded)) {
                        frontier.computeIfAbsent(current.artifactId(), id -> new java.util.LinkedHashSet<>())
                                .add(n.artifactId());
                    }
                }
                continue;
            }
            // Enqueue neighbors in a single depth-unified frontier, ordered by ascending artifactId across
            // BOTH override-method and caller neighbors (FR-008b: interleaved, not separate phases).
            List<Neighbor> neighbors = neighborsFor(snapshot, current, mode, overridesPermitted && upward,
                    overridesPermitted, callsPermitted, callsFacetPolicy, excluded);
            for (Neighbor n : neighbors) {
                if (visited.containsKey(n.artifactId())) {
                    continue; // dedup — does not re-consume budget (FR-008a)
                }
                if (!budget.admit(n.artifactId())) {
                    budgetExhausted = true;
                    break;
                }
                visited.put(n.artifactId(), n.role());
                depthByNode.put(n.artifactId(), current.depth() + 1);
                predecessor.put(n.artifactId(),
                        new Pred(current.artifactId(), n.viaLinkType(), n.confidence()));
                // (Direct callers of M were recorded up front in directCallerConfidence so the direct path
                // wins over any later INFERRED indirect reach, even for a node that also overrides M.)
                queue.addLast(new Frontier(n.artifactId(), current.depth() + 1, n.role()));
            }
            if (budgetExhausted) {
                break;
            }
        }

        return assemble(queriedId, mode, visited, depthByNode, predecessor, directCallerConfidence,
                visited.size(), budgetExhausted);
    }

    /** Build the role-gated, ascending-artifactId-ordered neighbor list for one frontier node. */
    private List<Neighbor> neighborsFor(GraphSnapshot snapshot, Frontier current, Mode mode,
            boolean upwardPermitted, boolean overridesPermitted, boolean callsPermitted,
            CallsFacetPolicy callsFacetPolicy, Set<String> excluded) {
        // TreeMap keyed by artifactId gives the FR-008b ascending-artifactId tie-break across interleaved
        // override-method and caller neighbors within this depth level.
        TreeMap<String, Neighbor> byId = new TreeMap<>();
        Role role = current.role();
        String node = current.artifactId();

        boolean expandsCalls = callsPermitted && (role == Role.QUERIED || role == Role.DOWN_OVERRIDE);
        boolean expandsDownOverrides = (role == Role.QUERIED || role == Role.DOWN_OVERRIDE)
                && overridesPermitted;
        boolean expandsUpSupers = role == Role.QUERIED && mode == Mode.IMPACT && upwardPermitted
                || role == Role.UP_SUPER && upwardPermitted;

        if (expandsDownOverrides) {
            // Incoming `overrides` edges: sourceId overrides node → sourceId is a DOWN overrider.
            for (Link link : snapshot.linksTo(node)) {
                if (OVERRIDES.equals(link.type())) {
                    byId.putIfAbsent(link.sourceId(),
                            new Neighbor(link.sourceId(), Role.DOWN_OVERRIDE, OVERRIDES, link.confidence()));
                }
            }
        }
        if (expandsCalls) {
            // Incoming `calls` edges: sourceId calls node → sourceId is a CALLER (terminal).
            for (Link link : snapshot.linksTo(node)) {
                // Feature 343: the calls-facet gate runs BEFORE putIfAbsent, hence before this node can
                // reach visited.put / the node-visit budget in compute().
                if (CALLS.equals(link.type()) && CallsFacetPolicy.keep(callsFacetPolicy, link)) {
                    byId.putIfAbsent(link.sourceId(),
                            new Neighbor(link.sourceId(), Role.CALLER, CALLS, link.confidence()));
                }
            }
        }
        if (expandsUpSupers) {
            // Outgoing `overrides` edges: node overrides targetId → targetId is an UP super method.
            for (Link link : snapshot.linksFrom(node)) {
                if (OVERRIDES.equals(link.type())) {
                    byId.putIfAbsent(link.targetId(),
                            new Neighbor(link.targetId(), Role.UP_SUPER, OVERRIDES, link.confidence()));
                }
            }
        }
        byId.keySet().removeAll(excluded);
        return new ArrayList<>(byId.values());
    }

    /** Assemble the result members per the mode's membership rule + confidence/via marking. */
    private UnionResult assemble(String queriedId, Mode mode, Map<String, Role> visited,
            Map<String, Integer> depthByNode, Map<String, Pred> predecessor,
            Map<String, Confidence> directCallerConfidence, int nodesVisited, boolean budgetExhausted) {
        List<Member> members = new ArrayList<>();
        Map<String, List<PathStep>> callerPaths = new LinkedHashMap<>();
        for (Map.Entry<String, Role> entry : visited.entrySet()) {
            String id = entry.getKey();
            Role visitedRole = entry.getValue();
            if (id.equals(queriedId)) {
                continue; // M is the query subject, never a member of its own union
            }
            // A node that directly calls M is ALWAYS a CALLER in the result (the direct call path is
            // authoritative, FR-010) — even if its BFS first-visit role was DOWN_OVERRIDE because it also
            // overrides M (the super.m() self-delegation shape). The direct role/via/confidence win.
            boolean directCaller = directCallerConfidence.containsKey(id);
            Role role = directCaller ? Role.CALLER : visitedRole;
            boolean include = switch (mode) {
                case CALLER_ENUMERATION -> role == Role.CALLER;
                case IMPACT -> role == Role.CALLER || visitedRole == Role.DOWN_OVERRIDE
                        || visitedRole == Role.UP_SUPER;
            };
            if (!include) {
                continue;
            }
            String via = directCaller ? CALLS : viaFor(id, predecessor);
            Confidence confidence = confidenceFor(id, role, directCallerConfidence, predecessor);
            members.add(new Member(id, role, confidence, via, depthByNode.getOrDefault(id, 1)));
            if (role == Role.CALLER) {
                callerPaths.put(id, directCaller ? directCallerPath(queriedId, id)
                        : pathTo(queriedId, id, predecessor));
            }
        }
        members.sort(Comparator.comparing(Member::artifactId));
        return new UnionResult(members, budgetExhausted, nodesVisited, callerPaths);
    }

    /** {@code "overrides"} when any hop on the path from M to {@code id} was an overrides hop; else {@code "calls"}. */
    private String viaFor(String id, Map<String, Pred> predecessor) {
        String cursor = id;
        while (predecessor.containsKey(cursor)) {
            Pred step = predecessor.get(cursor);
            if (OVERRIDES.equals(step.linkType())) {
                return OVERRIDES;
            }
            cursor = step.fromId();
        }
        return CALLS;
    }

    private Confidence confidenceFor(String id, Role role,
            Map<String, Confidence> directCallerConfidence, Map<String, Pred> predecessor) {
        if (role != Role.CALLER) {
            // Override/super METHODS keep their stored `overrides`-edge confidence (the inbound edge is the
            // `overrides` edge — EXACT/source-derived per CG1). CG2 assigns no new confidence (TQ-003).
            Pred pred = predecessor.get(id);
            return pred == null ? Confidence.INFERRED : pred.confidence();
        }
        // A direct caller of M (a `calls` hop straight from M) keeps its stored confidence — the direct path
        // is authoritative (FR-010); a pure-indirect caller (reached via ≥1 overrides hop) is INFERRED.
        if (directCallerConfidence.containsKey(id)) {
            return directCallerConfidence.get(id);
        }
        return Confidence.INFERRED;
    }

    /** Reconstruct the M→caller path (FR-005 / data-model TraversePath policy), through overrides waypoints. */
    private List<PathStep> pathTo(String queriedId, String callerId, Map<String, Pred> predecessor) {
        ArrayList<PathStep> reversed = new ArrayList<>();
        String cursor = callerId;
        while (predecessor.containsKey(cursor)) {
            Pred step = predecessor.get(cursor);
            reversed.add(new PathStep(cursor, step.linkType()));
            cursor = step.fromId();
        }
        // cursor is now queriedId (the BFS root); prepend it as the path origin (no inbound link).
        ArrayList<PathStep> path = new ArrayList<>();
        path.add(new PathStep(queriedId, null));
        for (int i = reversed.size() - 1; i >= 0; i--) {
            path.add(reversed.get(i));
        }
        return path;
    }

    /**
     * The authoritative single-hop path for a direct caller of M: {@code M → caller} via one {@code calls}
     * edge. Used when a node directly calls M (the direct path wins), so the reconstructed path reflects the
     * direct call rather than any {@code overrides} waypoint chain its DOWN_OVERRIDE first-visit may have left
     * in the predecessor map.
     */
    private List<PathStep> directCallerPath(String queriedId, String callerId) {
        List<PathStep> path = new ArrayList<>();
        path.add(new PathStep(queriedId, null));
        path.add(new PathStep(callerId, CALLS));
        return path;
    }

    private record Frontier(String artifactId, int depth, Role role) {
    }

    private record Neighbor(String artifactId, Role role, String viaLinkType, Confidence confidence) {
    }
}
