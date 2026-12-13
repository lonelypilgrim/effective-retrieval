package io.effective.retrieval.graph.snapshot;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.ImpactHop;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.plugin.LexicalLinkTypes;
import io.effective.retrieval.core.api.plugin.LinkFieldProjection;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;

public class GraphTraversalService {

    /**
     * Feature 512 (FR-003/FR-004): whether the impact walks record their depth frontier. Always on in
     * production; the package-private constructor turns it off so a test can prove the detector changes no
     * row, cycle flag or budget figure.
     */
    private final boolean detectDepthFrontier;

    /**
     * Feature 529: the accepted served-field declarations. Each impact hop carries its crossed link's projection as
     * {@code linkFields}; {@link LinkFieldProjection#NONE} for a service built without the registry.
     */
    private final LinkFieldProjection linkFieldProjection;

    public GraphTraversalService() {
        this(true, LinkFieldProjection.NONE);
    }

    /** Feature 529: a service whose impact hops carry the served fields {@code linkFieldProjection} accepts. */
    public GraphTraversalService(LinkFieldProjection linkFieldProjection) {
        this(true, linkFieldProjection);
    }

    GraphTraversalService(boolean detectDepthFrontier) {
        this(detectDepthFrontier, LinkFieldProjection.NONE);
    }

    private GraphTraversalService(boolean detectDepthFrontier, LinkFieldProjection linkFieldProjection) {
        this.detectDepthFrontier = detectDepthFrontier;
        this.linkFieldProjection = linkFieldProjection == null ? LinkFieldProjection.NONE : linkFieldProjection;
    }

    /** Feature 529: the projection traverse and explain_related read for the same links (one source of truth). */
    public LinkFieldProjection linkFieldProjection() {
        return linkFieldProjection;
    }

    /**
     * Feature 123: generous default node-visit budget for {@link #findPath} / {@code trace_path}. With the
     * global visited set added to {@link #findPathWithin}, the search is O(V+E) and never approaches this
     * bound on a real corpus (OpenMRS ≈ 38k nodes), so it is a pure safety net for an unforeseen
     * pathological snapshot, not the mechanism that makes the search fast.
     */
    public static final int DEFAULT_MAX_VISITED_NODES = 100_000;

    public Optional<GraphPath> findPath(GraphSnapshot snapshot, String startId, String targetId, int maxDepth) {
        return findPathWithin(snapshot, startId, targetId, maxDepth, DEFAULT_MAX_VISITED_NODES).path();
    }

    /**
     * Bounded shortest-path BFS (feature 123). A global {@code visited} set (marked at enqueue) makes the
     * search O(V+E) — each node expanded at most once — which is behaviour-preserving for shortest-path BFS:
     * the first arrival at any node (and at the target) is via a shortest path, and the FIFO/{@code linksFrom}
     * ordering keeps tie-breaks identical to the prior per-path code, so every pair that has a path returns
     * the byte-identical path. The {@code maxVisitedNodes} budget bounds an unforeseen pathological snapshot
     * and lets a capped search be reported honestly ({@link PathSearchResult#budgetExhausted}) rather than
     * hanging. Deterministic: no wall-clock dependence.
     */
    public PathSearchResult findPathWithin(GraphSnapshot snapshot, String startId, String targetId,
            int maxDepth, int maxVisitedNodes) {
        // Defense-in-depth: blank IDs would otherwise hit the startId.equals(targetId)
        // self-loop branch below and synthesize a GraphPath with an empty-string node,
        // which the caller's TraceHop layer materializes as a hop with all-empty fields
        // (bug F). Upstream callers also validate, but this guard keeps the contract
        // tight at the lowest layer.
        if (snapshot == null
                || startId == null || startId.isBlank()
                || targetId == null || targetId.isBlank()
                || maxDepth < 0) {
            return PathSearchResult.empty();
        }
        if (startId.equals(targetId)) {
            // Trivial self-path is returned before any budget logic: from==to always resolves.
            return PathSearchResult.found(new GraphPath(List.of(startId), List.of()), 1);
        }
        if (maxVisitedNodes <= 0) {
            // Cannot even mark the start node without exceeding the budget.
            return PathSearchResult.budgetExhausted(0);
        }

        // Feature 055 T017: adjacency-driven via interface. Per-step
        // snapshot.linksFrom(id) is O(degree); replaces 054's
        // linksBySource pre-built side-map (which forced full O(linkCount)
        // up front for every traversal call).
        // Feature 123: visited is GLOBAL (not per-path); start counts toward the budget.
        Set<String> visited = new LinkedHashSet<>();
        visited.add(startId);
        ArrayDeque<PathCandidate> queue = new ArrayDeque<>();
        queue.add(new PathCandidate(List.of(startId), List.of()));
        while (!queue.isEmpty()) {
            PathCandidate candidate = queue.removeFirst();
            if (candidate.edges().size() >= maxDepth) {
                continue;
            }
            String last = candidate.artifactIds().getLast();
            for (Link link : snapshot.linksFrom(last)) {
                // Feature 490 (W3): the path search is always unrestricted, so a default-excluded link is no
                // step of a path.
                if (!DefaultWalkPolicy.counts(link, false)) {
                    continue;
                }
                String next = link.targetId();
                // Target-equality return stays ordered BEFORE the visited-skip and budget check, so a
                // target reached on a sibling edge (or at the budget boundary) is still returned and the
                // found-path bytes match the prior code exactly (feature 123 implementation trap).
                if (next.equals(targetId)) {
                    List<String> artifactIds = new ArrayList<>(candidate.artifactIds());
                    artifactIds.add(next);
                    List<Link> edges = new ArrayList<>(candidate.edges());
                    edges.add(link);
                    return PathSearchResult.found(new GraphPath(artifactIds, edges), visited.size());
                }
                if (visited.contains(next)) {
                    continue;
                }
                if (visited.size() >= maxVisitedNodes) {
                    // Adding another distinct node would exceed the budget: stop honestly.
                    return PathSearchResult.budgetExhausted(visited.size());
                }
                visited.add(next);
                List<String> artifactIds = new ArrayList<>(candidate.artifactIds());
                artifactIds.add(next);
                List<Link> edges = new ArrayList<>(candidate.edges());
                edges.add(link);
                queue.addLast(new PathCandidate(artifactIds, edges));
            }
        }
        return PathSearchResult.noPath(visited.size());
    }

    // Feature 123: forwardPaths/reversePaths (and the private all-simple-paths paths() helper below) are a
    // TEST-ONLY helper — no production caller (production trace_path uses findPath; traverse uses its own
    // capped BFS). They enumerate ALL simple paths and are intentionally left unbounded; the ~4 golden
    // tests that use them do so at small depth (1/2/8) on tiny fixtures, so there is no perf risk. Do not
    // wire these into a production path without adding the same visited-set/budget bound as findPathWithin.
    public List<List<String>> forwardPaths(GraphSnapshot snapshot, String startId, String targetId, int maxHops) {
        if (snapshot == null) {
            return List.of();
        }
        return paths(snapshot::neighborsOut, startId, targetId, maxHops);
    }

    public List<List<String>> reversePaths(GraphSnapshot snapshot, String startId, String targetId, int maxDepth) {
        if (snapshot == null) {
            return List.of();
        }
        return paths(snapshot::neighborsIn, startId, targetId, maxDepth);
    }

    /**
     * CG2 (Feature 274, D1): the {@code impact} blast radius with the polymorphic union layered on.
     *
     * <p>The general reverse-dependency walk ({@link #findImpacted} — every reverse link type:
     * {@code reads}/{@code writes}/{@code queries_entity}/… AND {@code calls}) is PRESERVED so the impact
     * contract is unchanged for non-polymorphic dependents. ON TOP of that, the {@link PolymorphicCallerUnion}
     * IMPACT-mode closure ADDS the polymorphic members the plain reverse walk misses: transitive DOWN
     * override METHODS + their callers, and UP overridden super METHODS (methods-only, FR-006) — reached via
     * the {@code overrides} hierarchy. The two member sets are UNIONED and deduped by artifactId (FR-009):
     * the polymorphic union is the SOLE authority for the {@code overrides}-driven members (no parallel
     * legacy overrides walk exists — {@code findImpacted} never crossed {@code overrides} specially).
     * The union's provenance is retained when the same member is reached by the general walk.
     *
     * <p>Both walks share a distinct-node budget and the same depth cap. A denied admission in either
     * walk sets {@link ImpactTraversalResult#budgetExhausted()}. {@code cycleDetected} is preserved
     * from the plain reverse walk. Both walks honor a non-empty {@code allowedLinkTypes} scope before
     * admitting a node.
     */
    public ImpactTraversalResult findImpactedPolymorphic(GraphSnapshot snapshot, String originId, int maxDepth,
            int maxVisitedNodes, java.util.Set<String> allowedLinkTypes) {
        return findImpactedPolymorphic(snapshot, originId, maxDepth, maxVisitedNodes, allowedLinkTypes, false);
    }

    /**
     * Feature 287 (FR-020): the {@code includeLexical}-aware overload — this is the production {@code
     * impact} call path (via {@code RetrievalService}). The polymorphic union itself never crosses a
     * `lexical.*` edge (it only ever follows the literal {@code overrides}/{@code calls} type strings,
     * {@link PolymorphicCallerUnion}); only the preserved general reverse-dependency walk (the
     * {@link #findImpactedScoped} {@code base} below) can, so {@code includeLexical} is threaded to it
     * only.
     */
    public ImpactTraversalResult findImpactedPolymorphic(GraphSnapshot snapshot, String originId, int maxDepth,
            int maxVisitedNodes, java.util.Set<String> allowedLinkTypes, boolean includeLexical) {
        return findImpactedPolymorphic(snapshot, originId, maxDepth, maxVisitedNodes, allowedLinkTypes,
                includeLexical, null);
    }

    /**
     * Feature 343 (FR-005/FR-006): the {@code CallsFacetPolicy}-aware overload — the production
     * {@code impact} call path. A non-null policy drops labelled {@code method-ref} / {@code may}
     * {@code calls} hops AT THE EDGE, before enqueue and before the union's node budget, so a dropped hop
     * consumes neither depth nor budget and can never be reported as
     * {@code impact.search_budget_exhausted}. A {@code null} policy is the identity — every pre-343
     * caller keeps its exact behaviour.
     */
    public ImpactTraversalResult findImpactedPolymorphic(GraphSnapshot snapshot, String originId, int maxDepth,
            int maxVisitedNodes, java.util.Set<String> allowedLinkTypes, boolean includeLexical,
            CallsFacetPolicy callsFacetPolicy) {
        return findImpactedPolymorphic(snapshot, originId, maxDepth, maxVisitedNodes, allowedLinkTypes,
                includeLexical, callsFacetPolicy, false);
    }

    /**
     * Feature 490 (FR-013a, W1): the {@code includeDefaultExcluded}-aware overload — the production {@code impact}
     * path. Unrestricted, the general walk skips a link {@link DefaultWalkPolicy} marks default-excluded (an
     * import-only type-reference) unless the caller widens ({@code includeImportOnly}). A scope naming
     * the link's type admits it either way. Every other overload passes {@code false}.
     */
    public ImpactTraversalResult findImpactedPolymorphic(GraphSnapshot snapshot, String originId, int maxDepth,
            int maxVisitedNodes, java.util.Set<String> allowedLinkTypes, boolean includeLexical,
            CallsFacetPolicy callsFacetPolicy, boolean includeDefaultExcluded) {
        if (snapshot == null || originId == null || originId.isBlank() || maxDepth < 0) {
            return new ImpactTraversalResult(List.of(), false, false, 0);
        }
        GraphNodeBudget budget = new GraphNodeBudget(maxVisitedNodes);
        if (!budget.admit(originId)) {
            return new ImpactTraversalResult(List.of(), false, true, 0);
        }
        Map<String, Set<String>> frontier = detectDepthFrontier ? new LinkedHashMap<>() : null;
        ImpactTraversalResult walk = polymorphicWalk(snapshot, originId, maxDepth, budget, allowedLinkTypes,
                includeLexical, callsFacetPolicy, null, includeDefaultExcluded, frontier);
        return new ImpactTraversalResult(walk.hops(), walk.cycleDetected(), budget.exhausted(),
                budget.nodesVisited(), walk.leafRows(), depthFrontier(frontier, walk.hops(), Set.of(originId)));
    }

    /**
     * Feature 512 (FR-003): the frontier nodes whose next step would add a row. {@code frontier} maps each node
     * an impact walk dequeued at depth {@code maxDepth} to the neighbors that walk's own rule would take next. A
     * node is kept when one of those neighbors is neither a row of the reply nor in the origin set, so the kept
     * set is non-empty exactly when the reply would gain a row with {@code maxDepth} one higher (budget aside).
     */
    private static Set<String> depthFrontier(Map<String, Set<String>> frontier, List<ImpactHop> rows,
            Set<String> originSet) {
        if (frontier == null || frontier.isEmpty()) {
            return Set.of();
        }
        Set<String> rowIds = new java.util.HashSet<>(rows.size() * 2);
        for (ImpactHop row : rows) {
            rowIds.add(row.artifactId());
        }
        Set<String> kept = new java.util.TreeSet<>();
        for (Map.Entry<String, Set<String>> node : frontier.entrySet()) {
            for (String candidate : node.getValue()) {
                if (!rowIds.contains(candidate) && !originSet.contains(candidate)) {
                    kept.add(node.getKey());
                    break;
                }
            }
        }
        return kept;
    }

    /**
     * Feature 411 (ROADMAP #329): {@code impact} on an origin that declares members. The answer is the
     * merge of one {@link #polymorphicWalk} per element of the origin set ({@code originId}, then
     * {@code memberIds} distinct and ascending), all sharing ONE node budget (spec FR-008/FR-008a).
     *
     * <p>Each element walk differs from a single-origin walk in two ways only. It never crosses a link
     * whose source is an origin-set element (FR-003): that link is internal to the type, and a path
     * through another element is always longer than that element's own walk. And its polymorphic
     * union does not expand upward to overridden super-methods (FR-005): those are what the type
     * depends on, not its dependents. A super-method a permitted incoming link reaches is still a hop.
     *
     * <p>Merge (FR-006/FR-007): each dependent once, at its smallest distance; ties keep the first
     * element in order (the origin, then the smallest member id); a hop reached through a member
     * carries that member as {@link ImpactHop#viaMember()}. {@code cycleDetected} is the OR of the
     * element walks' flags (FR-009). With no members this is exactly {@link #findImpactedPolymorphic}.
     */
    public ImpactTraversalResult findImpactedRolledUp(GraphSnapshot snapshot, String originId,
            java.util.Collection<String> memberIds, int maxDepth, int maxVisitedNodes,
            Set<String> allowedLinkTypes, boolean includeLexical, CallsFacetPolicy callsFacetPolicy) {
        return findImpactedRolledUp(snapshot, originId, memberIds, maxDepth, maxVisitedNodes, allowedLinkTypes,
                includeLexical, callsFacetPolicy, false);
    }

    /** Feature 490 (FR-013a, W2): {@link #findImpactedRolledUp} with the default-excluded widen control. */
    public ImpactTraversalResult findImpactedRolledUp(GraphSnapshot snapshot, String originId,
            java.util.Collection<String> memberIds, int maxDepth, int maxVisitedNodes,
            Set<String> allowedLinkTypes, boolean includeLexical, CallsFacetPolicy callsFacetPolicy,
            boolean includeDefaultExcluded) {
        List<String> members = memberIds == null ? List.of() : memberIds.stream()
                .filter(id -> id != null && !id.isBlank())
                .map(String::trim)
                .filter(id -> !id.equals(originId))
                .distinct()
                .sorted()
                .toList();
        if (members.isEmpty() || snapshot == null || originId == null || originId.isBlank() || maxDepth < 0) {
            return findImpactedPolymorphic(snapshot, originId, maxDepth, maxVisitedNodes, allowedLinkTypes,
                    includeLexical, callsFacetPolicy, includeDefaultExcluded);
        }
        Set<String> originSet = new java.util.HashSet<>(members);
        originSet.add(originId);
        List<String> elements = new ArrayList<>(members.size() + 1);
        elements.add(originId);
        elements.addAll(members);
        GraphNodeBudget budget = new GraphNodeBudget(maxVisitedNodes);
        java.util.Map<String, ImpactHop> merged = new java.util.HashMap<>();
        // Feature 492 (research R4): the merged ids whose kept row is a leaf row, so an unmarked row from a later
        // element at the same distance replaces it (the walk's tie rule holds for the roll-up too).
        Set<String> mergedLeafRows = new java.util.HashSet<>();
        boolean cycleDetected = false;
        Map<String, Set<String>> frontier = detectDepthFrontier ? new LinkedHashMap<>() : null;
        for (String element : elements) {
            // FR-008a: no other walk reaches an origin-set element, so a refused element means the budget
            // is full, and every later element would be refused too.
            if (!budget.admit(element)) {
                break;
            }
            ImpactTraversalResult walk = polymorphicWalk(snapshot, element, maxDepth, budget, allowedLinkTypes,
                    includeLexical, callsFacetPolicy, originSet, includeDefaultExcluded, frontier);
            cycleDetected |= walk.cycleDetected();
            String via = element.equals(originId) ? null : element;
            for (ImpactHop hop : walk.hops()) {
                // No walk yields an origin-set element (FR-003 drops those links inside both walks), so
                // the merge needs no filter of its own; sabotage S1 confirmed a filter here was dead.
                ImpactHop kept = merged.get(hop.artifactId());
                boolean leafRow = walk.leafRows().contains(hop.artifactId());
                if (kept == null || hop.hopDistance() < kept.hopDistance()
                        || hop.hopDistance() == kept.hopDistance() && !leafRow
                                && mergedLeafRows.contains(hop.artifactId())) {
                    merged.put(hop.artifactId(), new ImpactHop(hop.artifactId(), hop.artifactKind(), hop.name(),
                            hop.hopDistance(), hop.linkType(), hop.sourceLocation(), hop.confidence(), via,
                            hop.linkSites(), hop.linkMembers(), hop.linkFields()));
                    if (leafRow) {
                        mergedLeafRows.add(hop.artifactId());
                    } else {
                        mergedLeafRows.remove(hop.artifactId());
                    }
                }
            }
        }
        List<ImpactHop> hops = new ArrayList<>(merged.values());
        hops.sort(Comparator.comparingInt(ImpactHop::hopDistance).thenComparing(ImpactHop::artifactId));
        // Feature 512 (US2 scenario 6): filtered against the MERGED rows, so a neighbor another element reached
        // adds nothing at depth + 1 and does not fire.
        return new ImpactTraversalResult(hops, cycleDetected, budget.exhausted(), budget.nodesVisited(),
                mergedLeafRows, depthFrontier(frontier, hops, originSet));
    }

    /**
     * One element walk: the polymorphic union plus the general reverse walk, on a budget that has
     * already admitted {@code originId}. {@code rollUpOriginSet} is {@code null} for a single-origin
     * {@code impact} (today's behaviour, byte for byte) and the origin set inside a roll-up, which
     * switches off the union's upward expansion and keeps both walks off origin-set links.
     * The returned budget fields are unused; callers read the shared budget.
     */
    private ImpactTraversalResult polymorphicWalk(GraphSnapshot snapshot, String originId, int maxDepth,
            GraphNodeBudget budget, Set<String> allowedLinkTypes, boolean includeLexical,
            CallsFacetPolicy callsFacetPolicy, Set<String> rollUpOriginSet, boolean includeDefaultExcluded,
            Map<String, Set<String>> frontier) {
        boolean rollUp = rollUpOriginSet != null;
        Set<String> excluded = rollUp ? rollUpOriginSet : Set.of();
        // (1) the polymorphic union (IMPACT mode) is the AUTHORITY for the overrides-driven members — it
        // marks each with via=overrides/calls + the per-member confidence (FR-006/FR-010/D6). A member
        // reached through the `overrides` hierarchy MUST carry via=overrides + INFERRED (RC-006) even
        // though its own immediate incoming edge is a plain `calls` — so the union marking WINS over the
        // general-walk edge for these members.
        PolymorphicCallerUnion.UnionResult union = new PolymorphicCallerUnion().compute(snapshot, originId,
                PolymorphicCallerUnion.Mode.IMPACT, maxDepth, budget, allowedLinkTypes,
                callsFacetPolicy, !rollUp, excluded, frontier);
        Set<String> seen = new LinkedHashSet<>();
        List<ImpactHop> hops = new ArrayList<>();
        for (PolymorphicCallerUnion.Member member : union.members()) {
            if (member.artifactId().equals(originId) || !seen.add(member.artifactId())) {
                continue;
            }
            // artifactKind/name/sourceLocation enrich at the consumer (ImpactReadModel.enrichImpactHop).
            // Feature 529: a union member carries no Link (nor linkSites), so it has no served fields either; the
            // union models only calls/overrides, so a declared-type dependent arrives through the general walk.
            hops.add(new ImpactHop(member.artifactId(), "", "", Math.max(1, member.depth()), member.via(),
                    null, member.confidence(), null, null, null, null));
        }
        // (2) the preserved general reverse-dependency walk (all reverse link types) fills in the NON-call/
        // non-overrides dependents the union does not model (reads/writes/queries_entity/configured_as/…),
        // deduped against the union members (the union marking is authoritative for shared members).
        // FR-011: a {calls}-scoped consumer (non-empty allowedLinkTypes lacking a link type) does NOT see
        // dependents reached via a forbidden reverse edge — the general walk's hops are filtered to the
        // permitted link types so the {calls}-scope is not silently widened (parity with the union gate).
        ImpactTraversalResult base = findImpactedScoped(snapshot, originId, maxDepth, allowedLinkTypes,
                includeLexical, callsFacetPolicy, budget, excluded, includeDefaultExcluded, frontier);
        // Feature 492: a base row the union marked is the union's, so it is not a leaf row.
        Set<String> leafRows = new java.util.HashSet<>();
        for (ImpactHop hop : base.hops()) {
            if (seen.add(hop.artifactId())) {
                hops.add(hop);
                if (base.leafRows().contains(hop.artifactId())) {
                    leafRows.add(hop.artifactId());
                }
            }
        }
        hops.sort(Comparator.comparingInt(ImpactHop::hopDistance).thenComparing(ImpactHop::artifactId));
        return new ImpactTraversalResult(hops, base.cycleDetected(), false, 0, leafRows);
    }

    /**
     * The legacy unscoped reverse walk. Feature 343: this overload passes a {@code null}
     * {@link CallsFacetPolicy} — no calls-facet filtering whatsoever. That is deliberate and is the whole
     * reason the seam is a nullable policy rather than two booleans: {@code ReviewContextAssembler} and
     * {@code GraphSmellService} both arrive here, and neither {@code assemble_review_context} nor
     * {@code detect_smells} is a flagship {@code calls} walk. Do not "helpfully" default a policy in.
     */
    public ImpactTraversalResult findImpacted(GraphSnapshot snapshot, String originId, int maxDepth) {
        return findImpactedScoped(snapshot, originId, maxDepth, null, false, null);
    }

    /**
     * Feature 280 (research R3): thin PUBLIC scoped overload — the reverse-dependency walk restricted to
     * {@code allowedLinkTypes}. Purely additive: it delegates to the existing private
     * {@link #findImpactedScoped} with no behaviour change to the 3-arg {@link #findImpacted} or its
     * callers. A non-empty {@code allowedLinkTypes} crosses ONLY edges of those types (enforced at the
     * edge, FR-011); {@code null}/empty crosses all reverse edge types (legacy behaviour). The graph-aware
     * retrieval reranker calls this with {@code maxDepth=1, allowedLinkTypes=SCOPED_LINK_TYPES} for a
     * reverse, depth-1, framework-scoped expansion.
     */
    public ImpactTraversalResult findImpacted(GraphSnapshot snapshot, String originId, int maxDepth,
            Set<String> allowedLinkTypes) {
        return findImpactedScoped(snapshot, originId, maxDepth, allowedLinkTypes, false, null);
    }

    /**
     * Feature 343 (FR-005/FR-006): the {@code CallsFacetPolicy}-aware scoped overload — the production
     * {@code search_artifacts} graph-expansion call path. A {@code null} policy is the identity.
     */
    public ImpactTraversalResult findImpacted(GraphSnapshot snapshot, String originId, int maxDepth,
            Set<String> allowedLinkTypes, CallsFacetPolicy callsFacetPolicy) {
        return findImpactedScoped(snapshot, originId, maxDepth, allowedLinkTypes, false, callsFacetPolicy);
    }

    /**
     * Feature 287 (FR-020): the {@code includeLexical}-aware overload. When {@code allowedLinkTypes} is
     * null/empty (the unrestricted walk) and {@code includeLexical} is false, edges whose type starts
     * with {@link LexicalLinkTypes#NAMESPACE} are excluded — the `lexical.` cross-tier tier stays
     * quarantined by default. When {@code allowedLinkTypes} is non-empty (scoped), behaviour is
     * unchanged: a consumer that explicitly names a `lexical.*` type in its scope already opts in
     * (scoped-opt-in symmetry with the traverse chokepoint, FR-021).
     */
    public ImpactTraversalResult findImpacted(GraphSnapshot snapshot, String originId, int maxDepth,
            Set<String> allowedLinkTypes, boolean includeLexical) {
        return findImpactedScoped(snapshot, originId, maxDepth, allowedLinkTypes, includeLexical, null);
    }

    /**
     * The reverse-dependency walk, optionally scoped to a set of permitted link types. When
     * {@code allowedLinkTypes} is {@code null}/empty the walk crosses ALL reverse edge types (the legacy
     * {@link #findImpacted} behaviour). When non-empty, the walk crosses ONLY edges whose type is permitted
     * — so a {@code {calls}}-scoped consumer is never silently widened across a forbidden edge (FR-011);
     * the scope is enforced AT THE EDGE during traversal (not post-filtered on the final hop), so a
     * dependent reachable only by crossing a forbidden edge upstream is correctly excluded.
     */
    private ImpactTraversalResult findImpactedScoped(GraphSnapshot snapshot, String originId, int maxDepth,
            Set<String> allowedLinkTypes, boolean includeLexical, CallsFacetPolicy callsFacetPolicy) {
        return findImpactedScoped(snapshot, originId, maxDepth, allowedLinkTypes, includeLexical,
                callsFacetPolicy, null, Set.of(), false, null);
    }

    // The legacy overloads pass no budget. Impact shares one admission set with the union while
    // this walk keeps its own visited set for distance and captures eligible edges for cycle reporting.
    // Feature 411: {@code excluded} (empty outside a roll-up) holds the origin set; a link from one of
    // its elements is internal to the rolled-up type and is skipped before the cycle check and budget.
    private ImpactTraversalResult findImpactedScoped(GraphSnapshot snapshot, String originId, int maxDepth,
            Set<String> allowedLinkTypes, boolean includeLexical, CallsFacetPolicy callsFacetPolicy,
            GraphNodeBudget budget, Set<String> excluded, boolean includeDefaultExcluded,
            Map<String, Set<String>> frontier) {
        if (snapshot == null || originId == null || maxDepth < 0) {
            return new ImpactTraversalResult(List.of(), false);
        }
        boolean unrestricted = allowedLinkTypes == null || allowedLinkTypes.isEmpty();
        if (maxDepth == 0) {
            // Feature 512: at depth 0 the origin itself is the frontier.
            recordFrontier(snapshot, originId, allowedLinkTypes, unrestricted, includeLexical, callsFacetPolicy,
                    excluded, includeDefaultExcluded, frontier);
            return new ImpactTraversalResult(List.of(), false);
        }

        ArrayDeque<PendingImpactHop> queue = new ArrayDeque<>();
        Set<String> visited = new LinkedHashSet<>();
        // Feature 492 (research R4, the exact leaf rule): unscoped, a `defaultWalk: leaf` link adds its source
        // as a row at d + 1 and never enqueues it, so `visited`, the queue and `scanned` are exactly what they
        // are without leaf links. `leafHops` holds each such source's first (smallest) leaf distance;
        // `unmarkedRows` today's rows, one per dequeued id.
        Map<String, PendingImpactHop> leafHops = new LinkedHashMap<>();
        Map<String, ImpactHop> unmarkedRows = new LinkedHashMap<>();
        ScannedDirectedGraph scanned = new ScannedDirectedGraph();
        visited.add(originId);
        scanReverse(snapshot, new PendingImpactHop(originId, 0, null, null, null, null, null), allowedLinkTypes,
                unrestricted, includeLexical, callsFacetPolicy, budget, excluded, includeDefaultExcluded, visited,
                queue, leafHops, scanned);

        while (!queue.isEmpty()) {
            PendingImpactHop current = queue.removeFirst();
            unmarkedRows.put(current.artifactId(), current.toHop());
            if (current.distance() >= maxDepth) {
                // Feature 512 (FR-003/FR-004): what the next ring would take from here, through the very gate
                // scanReverse applies. Reads only: no budget admission, and visited, the queue, leafHops and
                // the cycle graph are untouched, so rows, the cycle flag and the budget are unchanged.
                recordFrontier(snapshot, current.artifactId(), allowedLinkTypes, unrestricted, includeLexical,
                        callsFacetPolicy, excluded, includeDefaultExcluded, frontier);
                continue;
            }
            scanReverse(snapshot, current, allowedLinkTypes, unrestricted, includeLexical, callsFacetPolicy, budget,
                    excluded, includeDefaultExcluded, visited, queue, leafHops, scanned);
        }

        // Row selection: the unmarked row unless a leaf hop is strictly closer (a tie keeps the unmarked row).
        // `leafRows` is every id whose served row is a leaf row, including one that beat a farther unmarked row,
        // so the roll-up merge can still prefer another element's unmarked row at that distance.
        List<ImpactHop> hops = new ArrayList<>(unmarkedRows.size() + leafHops.size());
        Set<String> leafRows = new java.util.HashSet<>();
        for (ImpactHop unmarked : unmarkedRows.values()) {
            PendingImpactHop leaf = leafHops.get(unmarked.artifactId());
            if (leaf != null && leaf.distance() < unmarked.hopDistance()) {
                hops.add(leaf.toHop());
                leafRows.add(leaf.artifactId());
            } else {
                hops.add(unmarked);
            }
        }
        for (PendingImpactHop leaf : leafHops.values()) {
            if (!unmarkedRows.containsKey(leaf.artifactId())) {
                hops.add(leaf.toHop());
                leafRows.add(leaf.artifactId());
            }
        }
        hops.sort(Comparator.comparingInt(ImpactHop::hopDistance).thenComparing(ImpactHop::artifactId));
        return new ImpactTraversalResult(hops, scanned.hasCycle(), false, 0, leafRows);
    }

    /**
     * One ring of the reverse walk: the incoming links of {@code current} (the origin at distance 0, or a dequeued
     * node), gated at the edge, each admitted source enqueued at {@code current.distance() + 1}. Feature 492: an
     * unscoped leaf link records its source in {@code leafHops} instead (unless it is visited or already there,
     * or the budget refuses it), and adds no cycle edge.
     */
    private void scanReverse(GraphSnapshot snapshot, PendingImpactHop current, Set<String> allowedLinkTypes,
            boolean unrestricted, boolean includeLexical, CallsFacetPolicy callsFacetPolicy, GraphNodeBudget budget,
            Set<String> excluded, boolean includeDefaultExcluded, Set<String> visited,
            ArrayDeque<PendingImpactHop> queue, Map<String, PendingImpactHop> leafHops,
            ScannedDirectedGraph scanned) {
        int next = current.distance() + 1;
        for (Link link : sortedLinks(snapshot.linksTo(current.artifactId()))) {
            if (!admitsReverse(link, allowedLinkTypes, unrestricted, includeLexical, callsFacetPolicy, excluded,
                    includeDefaultExcluded)) {
                continue;
            }
            String sourceId = link.sourceId();
            if (unrestricted && DefaultWalkPolicy.leaf(link)) {
                // Visited means an unmarked row at a distance no greater than `next` already exists or will.
                if (!visited.contains(sourceId) && !leafHops.containsKey(sourceId)
                        && (budget == null || budget.admit(sourceId))) {
                    leafHops.put(sourceId, PendingImpactHop.of(sourceId, next, link, linkFieldProjection));
                }
                continue;
            }
            if (!visited.contains(sourceId) && (budget == null || budget.admit(sourceId))) {
                visited.add(sourceId);
                queue.addLast(PendingImpactHop.of(sourceId, next, link, linkFieldProjection));
            }
            // Excluded sources were skipped above; capture both first admissions and revisits,
            // never a denied endpoint. Reaching a node twice alone is not evidence of a cycle.
            if (visited.contains(sourceId)) {
                scanned.addEdge(sourceId, current.artifactId());
            }
        }
    }

    /**
     * The reverse walk's edge gate, shared by {@link #scanReverse} and {@link #recordFrontier} so the walk and the
     * depth-frontier detector cannot disagree on which link the next ring would cross (feature 512, FR-004).
     */
    private static boolean admitsReverse(Link link, Set<String> allowedLinkTypes, boolean unrestricted,
            boolean includeLexical, CallsFacetPolicy callsFacetPolicy, Set<String> excluded,
            boolean includeDefaultExcluded) {
        if (!unrestricted && !allowedLinkTypes.contains(link.type())) {
            return false; // forbidden reverse edge — not in this consumer's scope (FR-011)
        }
        // Feature 287 (FR-020): in the UNRESTRICTED branch only, a `lexical.*` edge is excluded unless
        // includeLexical opts in. A SCOPED consumer that explicitly named a `lexical.*` type already
        // passed the check above (scoped-opt-in symmetry) — no additional gate in that branch.
        if (unrestricted && !includeLexical && link.type().startsWith(LexicalLinkTypes.NAMESPACE)) {
            return false;
        }
        // Feature 490 (FR-013a): likewise unrestricted only, a default-excluded link (an import-only
        // type-reference) is skipped unless the caller widened. A scope naming its type admits it.
        if (unrestricted && !DefaultWalkPolicy.counts(link, includeDefaultExcluded)) {
            return false;
        }
        // Feature 343 (FR-005/FR-006): the calls-facet gate, in the same at-the-edge band as the two
        // skips above and BEFORE the enqueue, so a dropped hop consumes no depth.
        if (!CallsFacetPolicy.keep(callsFacetPolicy, link)) {
            return false;
        }
        // Feature 411: a link from an origin-set element is internal to the rolled-up type.
        return !excluded.contains(link.sourceId());
    }

    /**
     * Feature 512 (FR-003): records the sources the next ring would take from {@code nodeId}, a node at depth
     * {@code maxDepth}. A leaf link's source counts too, since it would become a leaf row. A no-op when the
     * detector is off ({@code frontier == null}).
     */
    private static void recordFrontier(GraphSnapshot snapshot, String nodeId, Set<String> allowedLinkTypes,
            boolean unrestricted, boolean includeLexical, CallsFacetPolicy callsFacetPolicy, Set<String> excluded,
            boolean includeDefaultExcluded, Map<String, Set<String>> frontier) {
        if (frontier == null) {
            return;
        }
        for (Link link : snapshot.linksTo(nodeId)) {
            if (admitsReverse(link, allowedLinkTypes, unrestricted, includeLexical, callsFacetPolicy, excluded,
                    includeDefaultExcluded)) {
                frontier.computeIfAbsent(nodeId, id -> new LinkedHashSet<>()).add(link.sourceId());
            }
        }
    }

    /** Links sorted by sourceId (ascending) — the deterministic enqueue order parity with {@code sorted}. */
    private List<Link> sortedLinks(Iterable<Link> links) {
        List<Link> list = new ArrayList<>();
        for (Link link : links) {
            list.add(link);
        }
        list.sort(Comparator.comparing(Link::sourceId).thenComparing(Link::type));
        return list;
    }

    private List<List<String>> paths(Function<String, Iterable<String>> neighbors,
                                      String startId, String targetId, int maxDepth) {
        if (startId == null || startId.isBlank()
                || targetId == null || targetId.isBlank()
                || maxDepth < 0) {
            return List.of();
        }
        List<List<String>> result = new ArrayList<>();
        ArrayDeque<List<String>> queue = new ArrayDeque<>();
        queue.add(List.of(startId));
        while (!queue.isEmpty()) {
            List<String> path = queue.removeFirst();
            String last = path.get(path.size() - 1);
            if (last.equals(targetId)) {
                result.add(path);
                continue;
            }
            if (path.size() - 1 >= maxDepth) {
                continue;
            }
            for (String next : neighbors.apply(last)) {
                if (!path.contains(next)) {
                    List<String> extended = new ArrayList<>(path);
                    extended.add(next);
                    queue.addLast(extended);
                }
            }
        }
        return result;
    }

    /**
     * Feature 055 T017: per-target lazy link lookup via
     * {@code snapshot.linksTo(targetId)}. Replaces 054's full-scan
     * linksByTarget side-map. O(degree) per call.
     */
    private Optional<Link> impactLink(GraphSnapshot snapshot, String targetId, String sourceId) {
        for (Link link : snapshot.linksTo(targetId)) {
            if (link.sourceId().equals(sourceId)) {
                return Optional.of(link);
            }
        }
        return Optional.empty();
    }

    private String linkType(Link link) {
        return link == null ? "unknown" : link.type();
    }

    private Confidence confidence(Link link) {
        return link == null ? Confidence.HEURISTIC : link.confidence();
    }

    private List<String> sorted(Iterable<String> artifactIds) {
        List<String> list = new ArrayList<>();
        for (String id : artifactIds) {
            list.add(id);
        }
        list.sort(Comparator.naturalOrder());
        return list;
    }

    private record PathCandidate(List<String> artifactIds, List<Link> edges) {
    }

    /**
     * Feature 490 (R6): {@code linkSites} is the crossed link's site kinds, or null when it carries none. Feature 492
     * (R5): {@code linkMembers} likewise, the crossed link's {@code members}. Feature 529: {@code linkFields} is the
     * crossed link's served fields under the service's projection, or null.
     */
    private record PendingImpactHop(String artifactId, int distance, String linkType, Confidence confidence,
            List<String> linkSites, List<String> linkMembers, Map<String, Object> linkFields) {
        static PendingImpactHop of(String artifactId, int distance, Link link, LinkFieldProjection projection) {
            return new PendingImpactHop(artifactId, distance, link.type(), link.confidence(),
                    DefaultWalkPolicy.sitesOf(link), DefaultWalkPolicy.membersOf(link), projection.project(link));
        }

        ImpactHop toHop() {
            return new ImpactHop(artifactId, "", "", distance, linkType, null, confidence, null, linkSites,
                    linkMembers, linkFields);
        }
    }
}
