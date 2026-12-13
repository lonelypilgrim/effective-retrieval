package io.effective.retrieval.core.runtime.context;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.structure.CompletenessView.BoundRef;
import io.effective.retrieval.core.api.plugin.PacketExpansionDeclaration.Direction;
import io.effective.retrieval.core.runtime.context.RelatedExpansionPolicy.EdgeRule;
import io.effective.retrieval.core.runtime.structure.CompletenessViewMapper;
import io.effective.retrieval.graph.snapshot.DefaultWalkPolicy;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** The request's bounded graph discovery and directed path selection. */
final class RelatedContextGraph {
    static final String SCAN_BOUND = "relatedEdgeScanBudget";
    /** The {@code hop} argument of the relationship-path scan, which is not an expansion hop. */
    private static final int EXTRACTION = 0;
    private static final Comparator<Visit> VISIT_ORDER = Comparator.comparingInt(Visit::originOrder)
            .thenComparing(visit -> visit.link().type()).thenComparing(Visit::neighbor)
            .thenComparing(visit -> visit.link().id());

    private final GraphSnapshot snapshot;
    private final RelatedExpansionPolicy policy;
    private final RelatedContextScorer scorer;
    private final RelatedIntent intent;
    private final ScanBudget expansion = new ScanBudget(3600);
    private final ScanBudget extraction = new ScanBudget(1200);
    /** Feature 501: the seeds (hop 0). A declared rule is followed from these only, in both scans. */
    private Set<String> hopZero = Set.of();
    private boolean pathCut;
    private boolean linkCut;

    RelatedContextGraph(GraphSnapshot snapshot, RelatedExpansionPolicy policy, RelatedContextScorer scorer,
            RelatedIntent intent) {
        this.snapshot = snapshot;
        this.policy = policy;
        this.scorer = scorer;
        this.intent = intent;
    }

    void expand(Map<String, RelatedContextCandidate> byId) {
        if (snapshot == null) {
            return;
        }
        Map<String, Integer> perKind = new HashMap<>();
        Set<Observation> observed = new HashSet<>();
        Set<Observation> discovery = new HashSet<>();
        hopZero = Set.copyOf(byId.keySet());
        List<String> frontier = byId.keySet().stream().sorted().toList();
        for (int hop = 1; hop <= RelatedExpansionPolicy.MAX_DEPTH && !frontier.isEmpty() && !expansion.cut; hop++) {
            // Feature 501 (FR-005 leaf rule): this hop's discoveries that a baseline visit reached. A candidate only
            // declared visits reached is served but never expanded, so its own members do not crowd the packet.
            Set<String> next = new HashSet<>();
            for (Visit visit : scan(frontier, intent == RelatedIntent.MODIFY, expansion, hop)) {
                String id = visit.neighbor();
                Link link = visit.link();
                // Do not walk straight back over a route that discovered this origin.
                Observation observation = new Observation(id, link.id());
                if (id.equals(visit.origin()) || discovery.contains(new Observation(visit.origin(), link.id()))
                        || !observed.add(observation)) {
                    continue;
                }
                RelatedContextCandidate candidate = byId.get(id);
                if (candidate == null) {
                    Artifact artifact = snapshot.artifact(id).orElse(null);
                    if (artifact == null || perKind.getOrDefault(artifact.kind(), 0)
                            >= policy.maxPerKind(artifact.kind(), intent)) {
                        continue;
                    }
                    candidate = new RelatedContextCandidate(artifact, false, hop);
                    byId.put(id, candidate);
                    perKind.merge(artifact.kind(), 1, Integer::sum);
                }
                if (candidate.minHop() == hop) {
                    discovery.add(observation);
                    if (!visit.declared()) {
                        next.add(id);
                    }
                }
                String confidence = link.confidence().name();
                candidate.recordEdgeConfidence(confidence);
                candidate.addPathStrengthBp(scorer.pathStrengthBp(confidence, visit.weightBp()));
                String origin = shortId(visit.origin());
                candidate.addReason(link.type() + (visit.incoming() ? " to " : " from ") + origin);
            }
            frontier = next.stream().sorted().toList();
        }
    }

    List<RelationshipPath> extractRelationships(List<RankedResource> resources, RelatedContextRequest request,
            EvidenceRefTable evidence) {
        if (snapshot == null || request.maxRelationshipPaths() == 0 || request.maxLinks() == 0) {
            return List.of();
        }
        List<String> origins = resources.stream().map(RankedResource::artifactId).toList();
        Set<String> served = new HashSet<>(origins);
        List<RelationshipPath> paths = new ArrayList<>();
        int hops = 0;
        for (Visit visit : scan(origins, false, extraction, EXTRACTION)) {
            Link link = visit.link();
            if (!served.contains(link.targetId()) || link.sourceId().equals(link.targetId())) {
                continue;
            }
            if (paths.size() == request.maxRelationshipPaths()) {
                pathCut = true;
                break;
            }
            if (hops == request.maxLinks()) {
                linkCut = true;
                break;
            }
            RelationshipPath path = toPath(link, evidence);
            paths.add(path);
            hops += path.path().size();
        }
        return paths;
    }

    boolean pathsTruncated() {
        return pathCut || linkCut;
    }

    List<BoundRef> bounds(int maxLinks) {
        List<BoundRef> bounds = new ArrayList<>();
        if (linkCut) {
            bounds.add(CompletenessViewMapper.bound("maxLinks", maxLinks));
        }
        if (expansion.cut || extraction.cut) {
            bounds.add(CompletenessViewMapper.bound(SCAN_BOUND, null));
        }
        return bounds;
    }

    /**
     * Fairly consume a bounded prefix, then use canonical order for admission.
     *
     * <p>Feature 501: a link is admitted when the policy has a rule for its type in the direction it is read
     * ({@link RelatedExpansionPolicy#rule}), {@link DefaultWalkPolicy#counts} accepts it, and, for a declared rule,
     * the walk is at hop 1 and the link does not stay inside one source file. Every link still consumes budget.
     *
     * @param hop the expansion hop, or {@link #EXTRACTION} for the relationship-path scan
     */
    private List<Visit> scan(List<String> origins, boolean incoming, ScanBudget budget, int hop) {
        ArrayDeque<Adjacency> pending = new ArrayDeque<>();
        for (int i = 0; i < origins.size(); i++) {
            String origin = origins.get(i);
            pending.add(new Adjacency(i, origin, false, snapshot.linksFrom(origin).iterator()));
            if (incoming) {
                pending.add(new Adjacency(i, origin, true, snapshot.linksTo(origin).iterator()));
            }
        }
        List<Visit> visits = new ArrayList<>();
        while (!pending.isEmpty()) {
            Adjacency adjacency = pending.removeFirst();
            if (!adjacency.iterator().hasNext()) {
                continue;
            }
            if (budget.remaining == 0) {
                budget.cut = true;
                break;
            }
            Link link = adjacency.iterator().next();
            budget.remaining--;
            pending.addLast(adjacency);
            EdgeRule rule = admits(link, adjacency.incoming(), hop);
            if (rule != null && DefaultWalkPolicy.counts(link, false)) {
                String neighbor = adjacency.incoming() ? link.sourceId() : link.targetId();
                visits.add(new Visit(adjacency.order(), adjacency.origin(), neighbor, adjacency.incoming(), link,
                        rule.weightBp(), rule.declared()));
            }
        }
        visits.sort(VISIT_ORDER);
        return visits;
    }

    /**
     * The rule that admits {@code link}, or {@code null}. Expansion reads the link in the direction it scans it.
     * Extraction scans outgoing only, so a declared incoming rule also makes a link a path candidate, when its
     * target is a seed (the walk's hop-1 rule seen from the dependent's end).
     */
    private EdgeRule admits(Link link, boolean incoming, int hop) {
        Direction direction = incoming ? Direction.INCOMING : Direction.OUTGOING;
        EdgeRule rule = policy.rule(intent, direction, link.type()).orElse(null);
        if (hop == EXTRACTION) {
            if (rule != null && rule.declared() && !hopZero.contains(link.sourceId())) {
                rule = null;
            }
            if (rule == null) {
                rule = policy.rule(intent, Direction.INCOMING, link.type())
                        .filter(EdgeRule::declared).filter(r -> hopZero.contains(link.targetId())).orElse(null);
            }
        } else if (rule != null && rule.declared() && hop != 1) {
            return null;
        }
        if (rule != null && rule.declared() && sameFile(link)) {
            return null;
        }
        return rule;
    }

    /** Both ends in one source file; a blank location never matches. */
    private boolean sameFile(Link link) {
        String source = pathOf(link.sourceId());
        return !source.isEmpty() && source.equals(pathOf(link.targetId()));
    }

    private String pathOf(String id) {
        String location = snapshot.artifact(id).map(Artifact::sourceLocation).orElse(null);
        if (location == null || location.isBlank()) {
            return "";
        }
        int colon = location.indexOf(':');
        return (colon < 0 ? location : location.substring(0, colon)).trim();
    }

    private static RelationshipPath toPath(Link link, EvidenceRefTable evidence) {
        List<String> refs = new ArrayList<>();
        for (Evidence ev : link.evidence()) {
            String id = evidence.intern(link.sourceId(), ev);
            if (id != null) {
                refs.add(id);
            }
        }
        String confidence = link.confidence().name();
        Map<String, Integer> mix = new LinkedHashMap<>();
        mix.put("EXACT", 0);
        mix.put("INFERRED", 0);
        mix.put("HEURISTIC", 0);
        mix.put("MANUAL", 0);
        mix.merge(confidence, 1, Integer::sum);
        PathHop hop = new PathHop(link.sourceId(), link.type(), link.targetId(), confidence, refs);
        return new RelationshipPath(link.sourceId(), link.targetId(), List.of(hop), link.reason(), 1, mix);
    }

    private static String shortId(String id) {
        int idx = id.indexOf(':');
        return idx >= 0 ? id.substring(idx + 1) : id;
    }

    private record Adjacency(int order, String origin, boolean incoming, Iterator<Link> iterator) {}
    private record Visit(int originOrder, String origin, String neighbor, boolean incoming, Link link,
            int weightBp, boolean declared) {}
    private record Observation(String candidate, String link) {}

    private static final class ScanBudget {
        private int remaining;
        private boolean cut;

        private ScanBudget(int remaining) {
            this.remaining = remaining;
        }
    }
}
