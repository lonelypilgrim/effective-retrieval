package io.effective.retrieval.cluster.core;

import io.effective.retrieval.cluster.api.ClusterMembership;
import io.effective.retrieval.cluster.api.ClusterRecord;
import io.effective.retrieval.cluster.api.ClusterSnapshot;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.LinkedList;
import java.util.Set;

/**
 * Feature 080 — test-only golden oracle.
 *
 * <p>This is a VERBATIM copy of {@code ClusterPostProcessor} as it existed BEFORE
 * feature 080 (the O(K²) all-pairs lineage and the O(orphans×members) orphan-merge
 * scan). It is the equivalence reference: the production {@code ClusterPostProcessor}
 * (now near-linear) MUST produce output identical to this class for every input.
 *
 * <p>Do NOT optimize this class — its whole purpose is to preserve the legacy
 * algorithm so the equivalence tests have an independent oracle. It lives in the
 * core package so it can see the package-private {@code ClusteringGraph} /
 * {@code ClusteringConfig} / {@code ClusterLineageEntry} types.
 */
class LegacyClusterPostProcessorReference {

    private final ClusterIdGenerator idGenerator = new ClusterIdGenerator();
    private final ClusterNameGenerator nameGenerator = new ClusterNameGenerator();

    record Result(
        List<ClusterRecord> clusters,
        Map<String, ClusterMembership> memberships,
        List<ClusterLineageEntry> lineageEntries
    ) {}

    Result process(
        Map<String, String> rawAssignments,
        ClusteringGraph graph,
        ClusteringConfig config,
        Map<String, String> artifactKindIndex,
        ClusterSnapshot previousSnapshot,
        String generationId
    ) {
        Map<String, List<String>> components = groupByComponent(rawAssignments);

        List<List<String>> splitComponents = new ArrayList<>();
        for (List<String> members : components.values()) {
            if (members.size() > config.maxClusterSize()) {
                splitComponents.addAll(splitOversized(members, graph, config, artifactKindIndex));
            } else {
                splitComponents.add(members);
            }
        }

        List<List<String>> normal = new ArrayList<>();
        List<List<String>> orphans = new ArrayList<>();
        for (List<String> comp : splitComponents) {
            if (comp.size() < config.minClusterSize()) {
                orphans.add(comp);
            } else {
                normal.add(comp);
            }
        }

        // LEGACY orphan assignment: O(orphans × normalMembers) per-cluster/per-member scan.
        for (List<String> orphan : orphans) {
            boolean merged = false;
            outer:
            for (int i = 0; i < normal.size(); i++) {
                List<String> target = normal.get(i);
                for (String orphanMember : orphan) {
                    Map<String, Double> edges = graph.adjacency.getOrDefault(orphanMember, Map.of());
                    for (String targetMember : target) {
                        if (edges.getOrDefault(targetMember, 0.0) >= 0.50) {
                            List<String> merged2 = new ArrayList<>(target);
                            merged2.addAll(orphan);
                            normal.set(i, merged2);
                            merged = true;
                            break outer;
                        }
                    }
                }
            }
            if (!merged) {
                normal.add(new ArrayList<>(orphan));
            }
        }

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
            List<String> entrypoints = findEntrypoints(members, artifactKindIndex);
            String clusterId = idGenerator.generateId(entrypoints.isEmpty() ? members : entrypoints);
            String name = nameGenerator.generate(
                entrypoints.isEmpty() ? members.subList(0, Math.min(1, members.size())) : entrypoints,
                artifactKindIndex);
            String stableKey = toStableKey(name);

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
                memberships.put(memberId, new ClusterMembership(memberId, ic.clusterId(), secondaryClusters, 1.0));
                if (!secondaryClusters.isEmpty()) {
                    clusterBridgeArtifacts.get(ic.clusterId()).add(memberId);
                }
            }
        }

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

        List<ClusterLineageEntry> lineage = buildLineage(clusters, previousSnapshot);

        return new Result(clusters, memberships, lineage);
    }

    private Map<String, List<String>> groupByComponent(Map<String, String> assignments) {
        Map<String, List<String>> groups = new LinkedHashMap<>();
        for (Map.Entry<String, String> e : assignments.entrySet()) {
            groups.computeIfAbsent(e.getValue(), k -> new ArrayList<>()).add(e.getKey());
        }
        return groups;
    }

    private List<List<String>> splitOversized(List<String> members, ClusteringGraph graph,
                                               ClusteringConfig config, Map<String, String> artifactKindIndex) {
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
            if (!unassigned.contains(anchor)) continue;
            List<String> cluster = new ArrayList<>();
            Queue<String> queue = new LinkedList<>();
            queue.add(anchor);
            unassigned.remove(anchor);
            while (!queue.isEmpty() && cluster.size() < config.maxClusterSize()) {
                String node = queue.poll();
                cluster.add(node);
                Map<String, Double> edges = graph.adjacency.getOrDefault(node, Map.of());
                edges.entrySet().stream()
                    .filter(e -> unassigned.contains(e.getKey()) && e.getValue() >= config.connectivityThreshold())
                    .sorted(Map.Entry.<String, Double>comparingByValue().reversed())
                    .forEach(e -> {
                        if (unassigned.remove(e.getKey())) queue.add(e.getKey());
                    });
            }
            result.add(cluster);
        }
        if (!unassigned.isEmpty()) result.add(new ArrayList<>(unassigned));
        return result;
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

    // LEGACY all-pairs lineage: O(K_current × K_prior).
    private List<ClusterLineageEntry> buildLineage(List<ClusterRecord> clusters, ClusterSnapshot previousSnapshot) {
        if (previousSnapshot == null) {
            return clusters.stream().map(c ->
                new ClusterLineageEntry(null, List.of(c.id()), "NEW", 0.0)
            ).toList();
        }

        record BestMatch(String priorId, double jaccard) {}
        Map<String, BestMatch> currentToBest = new LinkedHashMap<>();

        for (ClusterRecord current : clusters) {
            Set<String> currentEntrypoints = new HashSet<>(current.entrypointArtifactIds());
            String bestMatchId = null;
            double bestJaccard = 0.0;
            for (ClusterRecord prior : previousSnapshot.clusters()) {
                double j = idGenerator.jaccard(new HashSet<>(prior.entrypointArtifactIds()), currentEntrypoints);
                if (j > bestJaccard) {
                    bestJaccard = j;
                    bestMatchId = prior.id();
                }
            }
            currentToBest.put(current.id(), bestMatchId != null ? new BestMatch(bestMatchId, bestJaccard) : null);
        }

        Map<String, List<String>> priorToCurrents = new LinkedHashMap<>();
        Map<String, Double> priorToMaxJaccard = new LinkedHashMap<>();
        for (Map.Entry<String, BestMatch> entry : currentToBest.entrySet()) {
            BestMatch match = entry.getValue();
            if (match == null) continue;
            priorToCurrents.computeIfAbsent(match.priorId(), k -> new ArrayList<>()).add(entry.getKey());
            priorToMaxJaccard.merge(match.priorId(), match.jaccard(), Math::max);
        }

        List<ClusterLineageEntry> lineage = new ArrayList<>();
        Set<String> currentIdsHandled = new HashSet<>();

        for (Map.Entry<String, List<String>> entry : priorToCurrents.entrySet()) {
            String priorId = entry.getKey();
            List<String> newIds = entry.getValue();
            double maxJaccard = priorToMaxJaccard.getOrDefault(priorId, 0.0);

            if (newIds.size() > 1) {
                lineage.add(new ClusterLineageEntry(priorId, List.copyOf(newIds), "MERGE", maxJaccard));
                currentIdsHandled.addAll(newIds);
            } else {
                String currentId = newIds.get(0);
                BestMatch match = currentToBest.get(currentId);
                String event = (match != null && match.jaccard() >= 0.65) ? "STABLE" : "SPLIT";
                lineage.add(new ClusterLineageEntry(priorId, List.of(currentId), event, match != null ? match.jaccard() : 0.0));
                currentIdsHandled.add(currentId);
            }
        }

        for (ClusterRecord current : clusters) {
            if (!currentIdsHandled.contains(current.id())) {
                lineage.add(new ClusterLineageEntry(null, List.of(current.id()), "NEW", 0.0));
            }
        }

        return lineage;
    }
}
