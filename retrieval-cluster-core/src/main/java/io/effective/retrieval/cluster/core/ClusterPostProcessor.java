package io.effective.retrieval.cluster.core;

import io.effective.retrieval.cluster.api.ClusterMembership;
import io.effective.retrieval.cluster.api.ClusterRecord;
import io.effective.retrieval.cluster.api.ClusterSnapshot;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.ArrayDeque;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Consumer;

public class ClusterPostProcessor {
    /** Feature 056's one-to-one boundary: Jaccard at or above this is STABLE, below it DRIFT (feature 444). */
    static final double STABLE_THRESHOLD = 0.65;

    private final ClusterIdGenerator idGenerator;
    private final ClusterNameGenerator nameGenerator = new ClusterNameGenerator();

    public ClusterPostProcessor() {
        this(new ClusterIdGenerator());
    }

    /**
     * Feature 080 — package-private constructor allowing tests to inject a
     * {@link ClusterIdGenerator} (e.g. a call-counting subclass) so the linear
     * scaling of {@code buildLineage} can be observed. Production callers use the
     * no-arg constructor; behavior is identical for either generator.
     */
    ClusterPostProcessor(ClusterIdGenerator idGenerator) {
        this.idGenerator = idGenerator;
    }

    public record Result(
        List<ClusterRecord> clusters,
        Map<String, ClusterMembership> memberships,
        List<ClusterLineageEntry> lineageEntries
    ) {}

    public Result process(
        Map<String, String> rawAssignments,
        ClusteringGraph graph,
        ClusteringConfig config,
        Map<String, String> artifactKindIndex, // artifactId → kind
        ClusterSnapshot previousSnapshot,       // nullable, for lineage
        String generationId                     // nullable, propagated to every ClusterRecord
    ) {
        return process(rawAssignments, graph, config, artifactKindIndex, previousSnapshot,
                generationId, d -> { });
    }

    /**
     * Feature 081 — overload with a diagnostic sink. When {@code config.dropUnclusteredOrphans()}
     * is true (default), components still below {@code minClusterSize} after the orphan-merge step
     * are NOT promoted to standalone clusters; their artifacts get no membership (→ existing
     * {@code clustering.artifact_not_clustered}), and a single {@code clustering.orphans_dropped}
     * INFO is emitted with the dropped artifact/component counts. The no-sink overload above
     * delegates here with a no-op sink (back-compat for existing callers).
     */
    public Result process(
        Map<String, String> rawAssignments,
        ClusteringGraph graph,
        ClusteringConfig config,
        Map<String, String> artifactKindIndex,
        ClusterSnapshot previousSnapshot,
        String generationId,
        Consumer<Diagnostic> diagnosticSink
    ) {
        // Group artifactIds by componentId
        List<List<String>> components = groupByComponent(rawAssignments);

        // Split oversized
        List<List<String>> splitComponents = new ArrayList<>();
        for (List<String> members : components) {
            if (members.size() > config.maxClusterSize()) {
                splitComponents.addAll(splitOversized(members, graph, config, artifactKindIndex));
            } else {
                splitComponents.add(members);
            }
        }

        // Separate normal components from orphans
        List<List<String>> normal = new ArrayList<>();
        List<List<String>> orphans = new ArrayList<>();
        for (List<String> comp : splitComponents) {
            comp.sort(String::compareTo);
            if (comp.size() < config.minClusterSize()) {
                orphans.add(comp);
            } else {
                normal.add(comp);
            }
        }
        normal.sort(Comparator.comparing(List::getFirst));
        orphans.sort(Comparator.comparing(List::getFirst));

        // Assign orphans: merge into the lowest-indexed normal cluster reachable by a
        // strong (>= 0.50) edge, else promote standalone.
        //
        // Feature 080: linear orphan assignment. The legacy scan was, per orphan,
        // O(normal clusters × their members). Instead build a member -> normal-cluster-
        // index map ONCE, then for each orphan inspect only its members' adjacency
        // neighbours and merge into the MINIMUM qualifying index. This is exactly
        // equivalent to the legacy outer-loop-over-clusters break (lowest index with
        // any qualifying edge wins; edge weight is irrelevant beyond the 0.50 floor).
        // The map is updated on BOTH merge and standalone promotion so a later orphan
        // can still attach via an earlier-merged OR earlier-promoted orphan's member —
        // preserving the legacy cascade where `normal` grew during the scan.
        //
        // Feature 081: when config.dropUnclusteredOrphans() is true (default), an orphan that does
        // NOT merge into a normal cluster is DROPPED rather than promoted standalone — it is not
        // added to `normal` nor to normalMemberToIndex, so its artifacts get no membership and a
        // later orphan that only reaches it finds no target and is itself dropped (FR-004a cascade,
        // achieved structurally, not by post-filtering). When false, the legacy promote-standalone
        // path runs unchanged.
        Map<String, Integer> normalMemberToIndex = new HashMap<>();
        for (int i = 0; i < normal.size(); i++) {
            for (String member : normal.get(i)) {
                normalMemberToIndex.put(member, i);
            }
        }
        int droppedArtifactCount = 0;
        int droppedComponentCount = 0;
        for (List<String> orphan : orphans) {
            int targetIndex = -1;
            for (String orphanMember : orphan) {
                Map<String, Double> edges = graph.adjacency.getOrDefault(orphanMember, Map.of());
                for (Map.Entry<String, Double> edge : edges.entrySet()) {
                    if (edge.getValue() >= 0.50) {
                        Integer neighborIndex = normalMemberToIndex.get(edge.getKey());
                        if (neighborIndex != null && (targetIndex < 0 || neighborIndex < targetIndex)) {
                            targetIndex = neighborIndex;
                        }
                    }
                }
            }
            // Feature 081: do not let an orphan merge push a cluster past maxClusterSize. Without
            // this guard the orphan-merge step re-attaches just-split leftover chunks back into
            // their origin cluster (and many small orphans could accrete into a fresh hairball),
            // undoing splitOversized's cap. A blocked merge falls through to drop/promote.
            if (targetIndex >= 0
                    && normal.get(targetIndex).size() + orphan.size() > config.maxClusterSize()) {
                targetIndex = -1;
            }
            if (targetIndex >= 0) {
                List<String> merged2 = new ArrayList<>(normal.get(targetIndex));
                merged2.addAll(orphan);
                normal.set(targetIndex, merged2);
                for (String orphanMember : orphan) {
                    normalMemberToIndex.put(orphanMember, targetIndex);
                }
            } else if (config.dropUnclusteredOrphans()) {
                // Drop: leave these artifacts unclustered (no membership, no cluster).
                droppedArtifactCount += orphan.size();
                droppedComponentCount += 1;
            } else {
                int newIndex = normal.size();
                normal.add(new ArrayList<>(orphan));
                for (String orphanMember : orphan) {
                    normalMemberToIndex.put(orphanMember, newIndex);
                }
            }
        }

        // Build intermediate cluster data (id, name, members, etc.) — without bridgeArtifactIds yet
        record IntermediateCluster(
            String clusterId, String stableKey, String name,
            List<String> members, List<String> entrypoints,
            Map<String, Integer> kindCounts,
            List<String> tableNames, List<String> urlPatterns,
            String memberHash, List<String> riskTags
        ) {}

        List<IntermediateCluster> intermediates = new ArrayList<>();
        Map<String, String> artifactToClusterId = new HashMap<>();

        for (List<String> members : normal) {
            // Merged orphans can precede the original target's anchor. Derive every field
            // from the final canonical membership, while preserving fixed target priority.
            members.sort(String::compareTo);
            List<String> entrypoints = findEntrypoints(members, artifactKindIndex);
            String clusterId = idGenerator.generateId(entrypoints.isEmpty() ? members : entrypoints);
            String name = nameGenerator.generate(
                entrypoints.isEmpty() ? members.subList(0, Math.min(1, members.size())) : entrypoints,
                artifactKindIndex);
            String stableKey = toStableKey(name);

            // Count artifact kinds
            Map<String, Integer> kindCounts = new LinkedHashMap<>();
            List<String> tableNames = new ArrayList<>();
            List<String> urlPatterns = new ArrayList<>();
            for (String memberId : members) {
                String kind = artifactKindIndex.getOrDefault(memberId, "unknown");
                kindCounts.merge(kind, 1, Integer::sum);
                if ("db.table".equals(kind)) {
                    tableNames.add(memberId.contains(":") ? memberId.substring(memberId.indexOf(':') + 1) : memberId);
                }
                if ("struts.action".equals(kind) && memberId.contains(":")) {
                    urlPatterns.add(memberId.substring(memberId.indexOf(':') + 1));
                }
            }

            List<String> riskTags = new ArrayList<>();
            if (members.size() < config.minClusterSize()) riskTags.add("isolated");

            String memberHash = idGenerator.generateId(new ArrayList<>(members));

            intermediates.add(new IntermediateCluster(
                clusterId, stableKey, name,
                List.copyOf(members), entrypoints,
                kindCounts, tableNames, urlPatterns,
                memberHash, riskTags
            ));

            for (String memberId : members) {
                artifactToClusterId.put(memberId, clusterId);
            }
        }

        // Build memberships + bridge detection; also collect bridge artifact IDs per cluster
        Map<String, ClusterMembership> memberships = new HashMap<>();
        Map<String, List<String>> clusterBridgeArtifacts = new HashMap<>();
        for (IntermediateCluster ic : intermediates) {
            clusterBridgeArtifacts.put(ic.clusterId(), new ArrayList<>());
        }

        for (IntermediateCluster ic : intermediates) {
            for (String memberId : ic.members()) {
                List<String> secondaryClusters = new ArrayList<>();
                Map<String, Double> edges = graph.adjacency.getOrDefault(memberId, Map.of());
                for (Map.Entry<String, Double> edge : edges.entrySet()) {
                    if (edge.getValue() >= 0.50) {
                        String neighborCluster = artifactToClusterId.get(edge.getKey());
                        if (neighborCluster != null && !neighborCluster.equals(ic.clusterId())
                                && !secondaryClusters.contains(neighborCluster)) {
                            secondaryClusters.add(neighborCluster);
                        }
                    }
                }
                secondaryClusters.sort(String::compareTo);
                memberships.put(memberId, new ClusterMembership(memberId, ic.clusterId(), secondaryClusters, 1.0));
                // Bridge: artifact belongs to primary cluster but has edges to other clusters
                if (!secondaryClusters.isEmpty()) {
                    clusterBridgeArtifacts.get(ic.clusterId()).add(memberId);
                }
            }
        }

        // Now build final ClusterRecords with correct bridgeArtifactIds and generationId
        List<ClusterRecord> clusters = new ArrayList<>();
        for (IntermediateCluster ic : intermediates) {
            List<String> bridgeIds = clusterBridgeArtifacts.getOrDefault(ic.clusterId(), List.of());
            ClusterRecord record = new ClusterRecord(
                ic.clusterId(), ic.stableKey(), ic.name(),
                ic.members(), List.copyOf(bridgeIds), ic.entrypoints(),
                ic.kindCounts(), List.of(), ic.tableNames(), ic.urlPatterns(),
                List.of(), List.of(), ic.memberHash(), generationId, ic.riskTags()
            );
            clusters.add(record);
        }

        // Feature 081: report dropped (unclustered) orphans so the count reduction is observable.
        // The diagnostic carries the index generationId; if a (test) caller omits it, the
        // informational diagnostic is simply skipped (production always supplies one).
        if (droppedArtifactCount > 0 && diagnosticSink != null
                && generationId != null && !generationId.isBlank()) {
            diagnosticSink.accept(new Diagnostic(
                "clustering.orphans_dropped",
                DiagnosticSeverity.INFO,
                "Left " + droppedArtifactCount + " artifact(s) in " + droppedComponentCount
                        + " sub-minClusterSize component(s) unclustered (dropUnclusteredOrphans=true).",
                List.of(),
                "clustering",
                List.of(),
                "Set pluginSettings.clustering.dropUnclusteredOrphans=false to promote these as standalone clusters.",
                generationId,
                "clustering",
                Map.of("droppedArtifactCount", droppedArtifactCount,
                        "droppedComponentCount", droppedComponentCount)));
        }

        // Lineage
        List<ClusterLineageEntry> lineage = buildLineage(clusters, previousSnapshot);

        return new Result(clusters, memberships, lineage);
    }

    private List<List<String>> groupByComponent(Map<String, String> assignments) {
        Map<String, List<String>> groups = new HashMap<>();
        for (Map.Entry<String, String> e : assignments.entrySet()) {
            groups.computeIfAbsent(e.getValue(), k -> new ArrayList<>()).add(e.getKey());
        }
        List<List<String>> ordered = new ArrayList<>(groups.values());
        ordered.forEach(members -> members.sort(String::compareTo));
        ordered.sort(Comparator.comparing(List::getFirst));
        return ordered;
    }

    private List<List<String>> splitOversized(List<String> members, ClusteringGraph graph,
                                               ClusteringConfig config, Map<String, String> artifactKindIndex) {
        // BFS from anchor seeds; anchor priority: struts.action > db.table > ftl.template > others
        List<String> anchors = new ArrayList<>();
        for (String kind : List.of("struts.action", "db.table", "ftl.template")) {
            for (String m : members) {
                if (kind.equals(artifactKindIndex.get(m))) anchors.add(m);
            }
        }
        if (anchors.isEmpty()) anchors.addAll(members.subList(0, Math.min(3, members.size())));

        Set<String> unassigned = new LinkedHashSet<>(members);
        List<List<String>> result = new ArrayList<>();
        for (String anchor : anchors) {
            if (unassigned.contains(anchor)) {
                result.add(splitChunk(anchor, unassigned, graph, config));
            }
        }
        while (!unassigned.isEmpty()) {
            result.add(splitChunk(unassigned.iterator().next(), unassigned, graph, config));
        }
        return result;
    }

    private List<String> splitChunk(String seed, Set<String> unassigned, ClusteringGraph graph,
                                    ClusteringConfig config) {
        List<String> cluster = new ArrayList<>();
        Queue<String> pending = new ArrayDeque<>();
        unassigned.remove(seed);
        pending.add(seed);
        while (!pending.isEmpty()) {
            String node = pending.remove();
            cluster.add(node);
            // Reserve only slots that this chunk can use. Other members stay eligible for later chunks.
            int available = config.maxClusterSize() - cluster.size() - pending.size();
            if (available > 0) {
                graph.adjacency.getOrDefault(node, Map.of()).entrySet().stream()
                        .filter(edge -> unassigned.contains(edge.getKey())
                                && edge.getValue() >= config.connectivityThreshold())
                        .sorted(Map.Entry.<String, Double>comparingByValue().reversed()
                                .thenComparing(Map.Entry::getKey))
                        .limit(available)
                        .forEach(edge -> {
                            unassigned.remove(edge.getKey());
                            pending.add(edge.getKey());
                        });
            }
        }
        return cluster;
    }

    private List<String> findEntrypoints(List<String> members, Map<String, String> artifactKindIndex) {
        List<String> entrypoints = new ArrayList<>();
        for (String kind : List.of("struts.action", "db.table", "ftl.template")) {
            for (String m : members) {
                if (kind.equals(artifactKindIndex.get(m))) entrypoints.add(m);
            }
        }
        if (entrypoints.isEmpty() && !members.isEmpty()) entrypoints.add(members.get(0));
        return entrypoints;
    }

    private String toStableKey(String name) {
        return name.toLowerCase().replaceAll("[^a-z0-9]+", "-").replaceAll("^-|-$", "");
    }

    private List<ClusterLineageEntry> buildLineage(List<ClusterRecord> clusters, ClusterSnapshot previousSnapshot) {
        if (previousSnapshot == null) {
            return clusters.stream().map(c ->
                new ClusterLineageEntry(null, List.of(c.id()), "NEW", 0.0)
            ).toList();
        }

        // Feature 444 (GPH-01): lineage follows the bipartite overlap graph. An edge (P, C) exists iff
        // prior P and current C share an entrypoint, weighted by Jaccard over entrypoint sets. Events are
        // classified by degree (see ClusterLineageEntry). Feature 080's inverted index is kept, so cost is
        // proportional to shared entrypoints; it maps each entrypoint to EVERY prior holding it, so the graph
        // does not depend on the disjoint-entrypoint invariant.
        List<ClusterRecord> priors = previousSnapshot.clusters();
        List<Set<String>> priorEntrypoints = new ArrayList<>(priors.size());
        Map<String, List<Integer>> priorsByEntrypoint = new HashMap<>();
        for (int pi = 0; pi < priors.size(); pi++) {
            priorEntrypoints.add(new HashSet<>(priors.get(pi).entrypointArtifactIds()));
            for (String entrypoint : priorEntrypoints.get(pi)) {
                priorsByEntrypoint.computeIfAbsent(entrypoint, k -> new ArrayList<>()).add(pi);
            }
        }

        List<List<Integer>> successors = new ArrayList<>(priors.size());
        priors.forEach(p -> successors.add(new ArrayList<>()));
        List<TreeMap<Integer, Double>> predecessors = new ArrayList<>(clusters.size());
        for (int ci = 0; ci < clusters.size(); ci++) {
            Set<String> currentEntrypoints = new HashSet<>(clusters.get(ci).entrypointArtifactIds());
            TreeMap<Integer, Double> edges = new TreeMap<>();
            for (String entrypoint : currentEntrypoints) {
                for (int pi : priorsByEntrypoint.getOrDefault(entrypoint, List.of())) {
                    edges.computeIfAbsent(pi, k -> idGenerator.jaccard(priorEntrypoints.get(k), currentEntrypoints));
                }
            }
            for (int pi : edges.keySet()) {
                successors.get(pi).add(ci); // ascending ci, because currents are visited in order
            }
            predecessors.add(edges);
        }

        // Prior-driven entries, keyed by their first successor's current index so that the current canonical
        // order drives emission (feature 430); the stable sort keeps prior order among equal keys.
        record Keyed(int firstSuccessor, ClusterLineageEntry entry) {}
        List<Keyed> priorDriven = new ArrayList<>();
        for (int pi = 0; pi < priors.size(); pi++) {
            final int prior = pi;
            List<Integer> next = successors.get(pi);
            String priorId = priors.get(pi).id();
            if (next.size() >= 2) {
                double best = next.stream().mapToDouble(ci -> predecessors.get(ci).get(prior)).max().orElseThrow();
                priorDriven.add(new Keyed(next.get(0), new ClusterLineageEntry(priorId,
                        next.stream().map(ci -> clusters.get(ci).id()).toList(), "SPLIT", best)));
            } else if (next.size() == 1 && predecessors.get(next.get(0)).size() == 1) {
                double j = predecessors.get(next.get(0)).get(pi);
                priorDriven.add(new Keyed(next.get(0), new ClusterLineageEntry(priorId,
                        List.of(clusters.get(next.get(0)).id()), j >= STABLE_THRESHOLD ? "STABLE" : "DRIFT", j)));
            }
        }
        priorDriven.sort(Comparator.comparingInt(Keyed::firstSuccessor));
        List<ClusterLineageEntry> lineage = new ArrayList<>();
        priorDriven.forEach(k -> lineage.add(k.entry()));
        for (int ci = 0; ci < clusters.size(); ci++) {
            TreeMap<Integer, Double> edges = predecessors.get(ci);
            String currentId = clusters.get(ci).id();
            if (edges.isEmpty()) {
                lineage.add(new ClusterLineageEntry(null, List.of(currentId), "NEW", 0.0));
            } else if (edges.size() >= 2) {
                edges.forEach((pi, j) -> lineage.add(
                        new ClusterLineageEntry(priors.get(pi).id(), List.of(currentId), "MERGE", j)));
            }
        }
        return lineage;
    }
}
