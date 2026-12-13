package io.effective.retrieval.core.runtime.service;

import io.effective.retrieval.graph.snapshot.DefaultWalkPolicy;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.plugin.LexicalLinkTypes;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Feature 204 (D2/D15/E5) — package-private bounded BFS + aggregation helper for
 * {@link RetrievalService#queryGraph}. Operates ONLY on the snapshot's allowed per-node accessors
 * ({@code linksFrom}/{@code linksTo}, walked via {@link #neighborLinks} for BOTH typed and untyped
 * hops — see the Feature 287 fold below — and {@code artifacts()} for whole-graph aggregation) — it
 * NEVER calls {@code linksUnboundedScan} (statically audited; this file is on that audit's forbidden
 * list, D15).
 *
 * <p><b>Determinism (D7)</b>: the BFS visited set uses a {@link LinkedHashSet}; the final node set is
 * sorted by (depth asc, artifactId asc); aggregation buckets are sorted by (count desc, key asc). No
 * {@code HashSet}/{@code HashMap} iteration order leaks to the output.
 *
 * <p><b>Bounds</b>: {@code budget} caps visited/enumerated NODES; {@code maxDepth} caps hops;
 * {@code limit} caps the returned node/bucket count. The {@code reachable set} EXCLUDES the origin
 * (depth 0) — it is the set reachable FROM the origin (depths 1..maxDepth). Each bound that cuts the
 * result is reported via the {@code truncatedBound} field + {@code omittedCount}.
 *
 * <p><b>Lexical tier quarantine (Feature 287 REVISE fold, FR-025/AC-018)</b>: {@code query_graph} is a
 * gated unrestricted walk surface exactly like impact/traverse/explain_flow. When the caller's
 * {@code edgeTypes} scope is EMPTY ("all declared edge types" / the unrestricted branch), every
 * {@code lexical.*} link (see {@link LexicalLinkTypes#NAMESPACE}) is excluded from both the node-set
 * BFS and the KIND/EDGE_TYPE aggregation, in EVERY link-reading spot in this file
 * ({@link #neighborLinks}, {@link #aggregateWholeGraph}). There is no separate opt-in flag for
 * {@code query_graph} (it carries no {@code RetrievalControls}) — the opt-in mechanism IS naming the
 * {@code lexical.*} type explicitly in {@code edgeTypes} (mirrors the FR-020/FR-021 scoped-opt-in
 * symmetry: a non-empty scope that names the type already passes the existing allow-list check).
 */
final class GraphQueryEngine {

    private final GraphSnapshot snapshot;

    GraphQueryEngine(GraphSnapshot snapshot) {
        this.snapshot = snapshot;
    }

    /** Outcome of a bounded reachable-node-set BFS. */
    record NodeSetOutcome(List<RetrievalService.GraphNodeRef> nodes, int expansionCount,
                          String truncatedBound, int omittedCount) {}

    /** Outcome of a bounded aggregation. */
    record AggregationOutcome(List<RetrievalService.AggregationBucket> buckets, int expansionCount,
                              String truncatedBound, int omittedCount) {}

    /**
     * Bounded BFS from {@code fromArtifactId} producing the deduplicated reachable node SET (depths
     * 1..maxDepth, origin excluded). A node enters the result only if it satisfies {@code where}
     * (kind/module equality). Stops on visited count == budget (truncated=budget), result size > limit
     * (truncated=limit), or a frontier discovered beyond maxDepth (truncated=depth). Bound precedence:
     * budget &gt; limit &gt; depth.
     */
    NodeSetOutcome reachableNodeSet(String fromArtifactId, Set<String> edgeTypes,
                                    RetrievalService.Direction direction, int maxDepth,
                                    Map<String, String> where, int limit, int budget) {
        LinkedHashSet<String> visited = new LinkedHashSet<>();
        visited.add(fromArtifactId);
        Deque<String> frontier = new ArrayDeque<>();
        Deque<Integer> depths = new ArrayDeque<>();
        frontier.add(fromArtifactId);
        depths.add(0);

        // Discovered result nodes, keyed by id → depth (LinkedHashMap: deterministic accumulation).
        Map<String, Integer> resultDepths = new LinkedHashMap<>();
        int expansionCount = 0;
        String truncatedBound = null;
        boolean depthTruncated = false;
        int limitOmitted = 0;

        while (!frontier.isEmpty()) {
            if (visited.size() >= budget) {
                truncatedBound = "budget";
                break;
            }
            String current = frontier.removeFirst();
            int depth = depths.removeFirst();
            expansionCount++;
            if (depth >= maxDepth) {
                // Anything beyond maxDepth is a depth-frontier we will not expand. Detect whether there is
                // at least one un-visited neighbor (→ depth truncation) without enqueuing it.
                if (!depthTruncated && hasUnvisitedNeighbor(current, edgeTypes, direction, visited)) {
                    depthTruncated = true;
                }
                continue;
            }
            for (String next : neighborIds(current, edgeTypes, direction)) {
                if (next.equals(fromArtifactId) || !visited.add(next)) {
                    continue;
                }
                if (visited.size() > budget) {
                    // The node we just admitted pushed visited past budget — drop it and stop.
                    visited.remove(next);
                    truncatedBound = "budget";
                    break;
                }
                int nextDepth = depth + 1;
                frontier.add(next);
                depths.add(nextDepth);
                if (matchesWhere(next, where)) {
                    if (resultDepths.size() >= limit) {
                        limitOmitted++;
                    } else {
                        resultDepths.put(next, nextDepth);
                    }
                }
            }
            if (truncatedBound != null) {
                break;
            }
        }

        // Bound precedence: budget already wins if set. Else limit (if any omitted), else depth.
        if (truncatedBound == null) {
            if (limitOmitted > 0) {
                truncatedBound = "limit";
            } else if (depthTruncated) {
                truncatedBound = "depth";
            }
        }
        // omittedCount is exact for limit truncation; for depth/budget truncation it is reported as 0
        // (the omitted frontier is unbounded by design — the diagnostic names the bound, not an exact count).
        int omittedCount = "limit".equals(truncatedBound) ? limitOmitted : 0;

        List<RetrievalService.GraphNodeRef> nodes = new ArrayList<>(resultDepths.size());
        for (Map.Entry<String, Integer> entry : resultDepths.entrySet()) {
            nodes.add(nodeRef(entry.getKey(), entry.getValue()));
        }
        nodes.sort(Comparator.comparingInt(RetrievalService.GraphNodeRef::depth)
                .thenComparing(RetrievalService.GraphNodeRef::artifactId));
        return new NodeSetOutcome(nodes, expansionCount, truncatedBound, omittedCount);
    }

    /**
     * Bounded aggregation. {@code groupBy=KIND} counts distinct artifacts per kind; {@code groupBy=EDGE_TYPE}
     * counts distinct edges (by {@code Link.id}) per type. Scope = the from-scoped bounded reachable set/edges
     * (reuse the BFS) when {@code fromArtifactId} present; else a budget-bounded {@code artifacts()} iteration
     * (whole-graph). Buckets sorted (count desc, key asc), capped at {@code limit}. NEVER calls
     * {@code linksUnboundedScan}.
     */
    AggregationOutcome aggregate(String fromArtifactId, Set<String> edgeTypes,
                                 RetrievalService.Direction direction, int maxDepth,
                                 Map<String, String> where, RetrievalService.GroupBy groupBy,
                                 int limit, int budget) {
        return fromArtifactId == null
                ? aggregateWholeGraph(edgeTypes, where, groupBy, limit, budget)
                : aggregateFromScoped(fromArtifactId, edgeTypes, direction, maxDepth, where, groupBy, limit, budget);
    }

    private AggregationOutcome aggregateWholeGraph(Set<String> edgeTypes, Map<String, String> where,
                                                   RetrievalService.GroupBy groupBy, int limit, int budget) {
        Map<String, Long> counts = new LinkedHashMap<>();
        Set<String> countedEdges = new LinkedHashSet<>();
        int nodesEnumerated = 0;
        int edgesExamined = 0;
        boolean budgetTruncated = false;
        for (Artifact artifact : snapshot.artifacts()) {
            if (nodesEnumerated >= budget) {
                budgetTruncated = true;
                break;
            }
            nodesEnumerated++;
            if (!matchesWhere(artifact, where)) {
                continue;
            }
            if (groupBy == RetrievalService.GroupBy.KIND) {
                counts.merge(artifact.kind(), 1L, Long::sum);
            } else {
                for (Link link : snapshot.linksFrom(artifact.id())) {
                    edgesExamined++;
                    if (!edgeTypes.isEmpty() && !edgeTypes.contains(link.type())) {
                        continue;
                    }
                    // Feature 287 REVISE fold: the unrestricted (empty edgeTypes) branch quarantines the
                    // lexical.* tier by default, mirroring impact/traverse (FR-025/AC-018). An explicit
                    // edgeTypes naming of a lexical.* type already passed the check above and is unaffected.
                    if (edgeTypes.isEmpty() && (link.type().startsWith(LexicalLinkTypes.NAMESPACE)
                            || !DefaultWalkPolicy.counts(link, false))) {
                        continue; // Feature 490 (W7): a default-excluded link likewise, unless edgeTypes names it.
                    }
                    if (countedEdges.add(link.id())) {
                        counts.merge(link.type(), 1L, Long::sum);
                    }
                }
            }
        }
        int expansionCount = groupBy == RetrievalService.GroupBy.KIND ? nodesEnumerated : edgesExamined;
        return cappedBuckets(counts, limit, expansionCount, budgetTruncated ? "budget" : null);
    }

    private AggregationOutcome aggregateFromScoped(String fromArtifactId, Set<String> edgeTypes,
                                                   RetrievalService.Direction direction, int maxDepth,
                                                   Map<String, String> where, RetrievalService.GroupBy groupBy,
                                                   int limit, int budget) {
        Map<String, Long> counts = new LinkedHashMap<>();
        Set<String> countedEdges = new LinkedHashSet<>();
        LinkedHashSet<String> visited = new LinkedHashSet<>();
        visited.add(fromArtifactId);
        Deque<String> frontier = new ArrayDeque<>();
        Deque<Integer> depths = new ArrayDeque<>();
        frontier.add(fromArtifactId);
        depths.add(0);
        int nodesVisited = 0;
        int edgesExamined = 0;
        boolean budgetTruncated = false;

        while (!frontier.isEmpty()) {
            if (visited.size() >= budget) {
                budgetTruncated = true;
                break;
            }
            String current = frontier.removeFirst();
            int depth = depths.removeFirst();
            nodesVisited++;
            // KIND counts every distinct node reachable (depths 1..maxDepth) that matches where; the origin
            // (depth 0) is excluded from the reachable set, consistent with the node-set semantics.
            if (depth >= 1 && groupBy == RetrievalService.GroupBy.KIND && matchesWhere(current, where)) {
                snapshot.artifact(current).ifPresent(a -> counts.merge(a.kind(), 1L, Long::sum));
            }
            if (depth >= maxDepth) {
                continue;
            }
            for (Link link : neighborLinks(current, edgeTypes, direction)) {
                edgesExamined++;
                String next = otherEndpoint(current, link, direction);
                if (groupBy == RetrievalService.GroupBy.EDGE_TYPE && countedEdges.add(link.id())) {
                    counts.merge(link.type(), 1L, Long::sum);
                }
                if (next.equals(fromArtifactId) || !visited.add(next)) {
                    continue;
                }
                if (visited.size() > budget) {
                    visited.remove(next);
                    budgetTruncated = true;
                    break;
                }
                frontier.add(next);
                depths.add(depth + 1);
            }
            if (budgetTruncated) {
                break;
            }
        }
        int expansionCount = groupBy == RetrievalService.GroupBy.KIND ? nodesVisited : edgesExamined;
        return cappedBuckets(counts, limit, expansionCount, budgetTruncated ? "budget" : null);
    }

    private AggregationOutcome cappedBuckets(Map<String, Long> counts, int limit, int expansionCount,
                                             String budgetBound) {
        List<RetrievalService.AggregationBucket> all = new ArrayList<>(counts.size());
        for (Map.Entry<String, Long> entry : counts.entrySet()) {
            all.add(new RetrievalService.AggregationBucket(entry.getKey(), entry.getValue()));
        }
        all.sort(Comparator.comparingLong(RetrievalService.AggregationBucket::count).reversed()
                .thenComparing(RetrievalService.AggregationBucket::key));
        String truncatedBound = budgetBound;
        int omittedCount = 0;
        List<RetrievalService.AggregationBucket> capped = all;
        if (all.size() > limit) {
            capped = new ArrayList<>(all.subList(0, limit));
            omittedCount = all.size() - limit;
            // limit truncation wins the reported bound only if budget did not already truncate.
            if (truncatedBound == null) {
                truncatedBound = "limit";
            }
        }
        return new AggregationOutcome(List.copyOf(capped), expansionCount, truncatedBound, omittedCount);
    }

    // ----- per-node accessors (allowed snapshot surface only) -----

    /**
     * Feature 287 REVISE fold (FR-025/AC-018): previously this method short-circuited the empty-{@code
     * edgeTypes} branch through {@code snapshot.neighborsOut}/{@code neighborsIn} directly — a raw
     * id-adjacency read that never inspects {@code Link.type()}, so it could not honor the lexical
     * quarantine. It now ALWAYS routes through {@link #neighborLinks}, which applies the lexical
     * exclusion in the unrestricted branch. For any snapshot with no {@code lexical.*} links (every
     * pre-287 graph) this produces the SAME id set in the SAME first-occurrence order as the prior
     * direct-accessor path (both are CSR insertion order per {@link GraphSnapshot}'s FR-008 contract),
     * so existing node-set/aggregation results stay byte-identical.
     */
    private Iterable<String> neighborIds(String id, Set<String> edgeTypes,
                                         RetrievalService.Direction direction) {
        LinkedHashSet<String> ids = new LinkedHashSet<>();
        for (Link link : neighborLinks(id, edgeTypes, direction)) {
            ids.add(otherEndpoint(id, link, direction));
        }
        return ids;
    }

    /**
     * Feature 287 REVISE fold (FR-025/AC-018): when {@code edgeTypes} is EMPTY (the unrestricted / "all
     * declared edge types" branch), a {@code lexical.*} link is excluded — the tier stays
     * default-quarantined for {@code query_graph} exactly as it already is for impact/traverse/
     * explain_flow. When {@code edgeTypes} is non-empty and explicitly names a {@code lexical.*} type,
     * that type already passed the {@code edgeTypes.contains(link.type())} check above and is
     * unaffected (scoped-opt-in symmetry, FR-020/FR-021).
     */
    private List<Link> neighborLinks(String id, Set<String> edgeTypes,
                                     RetrievalService.Direction direction) {
        boolean unrestricted = edgeTypes.isEmpty();
        List<Link> out = new ArrayList<>();
        if (direction != RetrievalService.Direction.INCOMING) {
            for (Link link : snapshot.linksFrom(id)) {
                if (!unrestricted && !edgeTypes.contains(link.type())) {
                    continue;
                }
                if (unrestricted && (link.type().startsWith(LexicalLinkTypes.NAMESPACE)
                        || !DefaultWalkPolicy.counts(link, false))) {
                    continue; // Feature 490 (W7): nor a default-excluded link, unless edgeTypes names it.
                }
                out.add(link);
            }
        }
        if (direction != RetrievalService.Direction.OUTGOING) {
            for (Link link : snapshot.linksTo(id)) {
                if (!unrestricted && !edgeTypes.contains(link.type())) {
                    continue;
                }
                if (unrestricted && (link.type().startsWith(LexicalLinkTypes.NAMESPACE)
                        || !DefaultWalkPolicy.counts(link, false))) {
                    continue; // Feature 490 (W7): nor a default-excluded link, unless edgeTypes names it.
                }
                if (direction == RetrievalService.Direction.BOTH && id.equals(link.sourceId())) {
                    continue; // self-loop already counted via linksFrom for BOTH
                }
                out.add(link);
            }
        }
        return out;
    }

    /**
     * The neighbor endpoint of {@code link} relative to {@code id}. For OUTGOING the link's target; for
     * INCOMING the link's source; for BOTH whichever endpoint is NOT {@code id} (so an incoming link walked
     * via {@code linksTo} resolves to its source, not back to {@code id}).
     */
    private String otherEndpoint(String id, Link link, RetrievalService.Direction direction) {
        return switch (direction) {
            case OUTGOING -> link.targetId();
            case INCOMING -> link.sourceId();
            case BOTH -> id.equals(link.sourceId()) ? link.targetId() : link.sourceId();
        };
    }

    private boolean hasUnvisitedNeighbor(String id, Set<String> edgeTypes,
                                         RetrievalService.Direction direction, Set<String> visited) {
        for (String next : neighborIds(id, edgeTypes, direction)) {
            if (!visited.contains(next)) {
                return true;
            }
        }
        return false;
    }

    private boolean matchesWhere(String id, Map<String, String> where) {
        if (where.isEmpty()) {
            return true;
        }
        Optional<Artifact> artifact = snapshot.artifact(id);
        return artifact.isPresent() && matchesWhere(artifact.get(), where);
    }

    private boolean matchesWhere(Artifact artifact, Map<String, String> where) {
        String kind = where.get("kind");
        if (kind != null && !kind.equals(artifact.kind())) {
            return false;
        }
        String module = where.get("module");
        return module == null || module.equals(artifact.module());
    }

    private RetrievalService.GraphNodeRef nodeRef(String id, int depth) {
        Optional<Artifact> artifact = snapshot.artifact(id);
        String kind = artifact.map(Artifact::kind).orElse("");
        String module = artifact.map(Artifact::module).orElse("");
        String sourceLocation = artifact.map(Artifact::sourceLocation).orElse("");
        return new RetrievalService.GraphNodeRef(id, kind, module, depth,
                sourceLocation == null ? "" : sourceLocation);
    }
}
