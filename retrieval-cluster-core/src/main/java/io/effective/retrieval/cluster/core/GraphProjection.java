package io.effective.retrieval.cluster.core;

import io.effective.retrieval.core.api.model.LinkTypeTier;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

public class GraphProjection {

    public ClusteringGraph project(GraphSnapshot snapshot,
                                   ClusteringLinkScope registry,
                                   ClusteringConfig config) {

        // Pre-build artifact-kind index for cross-stack detection
        Map<String, String> artifactKindToPlugin = registry.artifactKindToPlugin();

        // Also build a map from artifactId → kind for cross-stack checks
        Map<String, String> artifactIdToKind = new HashMap<>();
        Set<String> ownedArtifactKinds = registry.ownedArtifactKinds();
        Set<String> allArtifactIds = new HashSet<>();

        for (Artifact artifact : snapshot.artifacts()) {
            artifactIdToKind.put(artifact.id(), artifact.kind());
            if (ownedArtifactKinds.contains(artifact.kind())) {
                allArtifactIds.add(artifact.id());
            }
        }

        // Build raw undirected weighted adjacency: for each direction keep MAX weight
        // adjacency is mutable during construction
        Map<String, Map<String, Double>> mutableAdj = new LinkedHashMap<>();

        for (Link link : snapshot.linksUnboundedScan()) {
            Optional<LinkTypeTier> tierOpt = registry.linkWeightFor(link.type());
            if (tierOpt.isEmpty()) {
                // Unregistered kind — skip
                continue;
            }
            LinkTypeTier tier = tierOpt.get();

            double rawWeight = tier.weight() * link.confidence().weight();

            // Cross-stack bonus: if source and target artifacts are owned by different plugins
            String sourceKind = artifactIdToKind.get(link.sourceId());
            String targetKind = artifactIdToKind.get(link.targetId());
            if (sourceKind != null && targetKind != null) {
                String sourcePlugin = artifactKindToPlugin.get(sourceKind);
                String targetPlugin = artifactKindToPlugin.get(targetKind);
                if (sourcePlugin != null && targetPlugin != null && !sourcePlugin.equals(targetPlugin)) {
                    // Cross-stack: cap at tier.weight()
                    rawWeight = Math.min(rawWeight + config.crossStackBonus(), tier.weight());
                }
            }

            // Store undirected: update both directions with max weight
            String src = link.sourceId();
            String tgt = link.targetId();
            double existingAB = mutableAdj.computeIfAbsent(src, k -> new LinkedHashMap<>())
                    .getOrDefault(tgt, 0.0);
            double existingBA = mutableAdj.computeIfAbsent(tgt, k -> new LinkedHashMap<>())
                    .getOrDefault(src, 0.0);
            double newWeight = Math.max(rawWeight, Math.max(existingAB, existingBA));

            mutableAdj.get(src).put(tgt, newWeight);
            mutableAdj.get(tgt).put(src, newWeight);
        }

        // Compute hub threshold using degree of nodes in the adjacency
        // Only consider nodes that are also in allArtifactIds (owned kinds)
        // degrees: adjacency degree (number of neighbors)
        List<Integer> degrees = new ArrayList<>();
        for (Map.Entry<String, Map<String, Double>> entry : mutableAdj.entrySet()) {
            if (allArtifactIds.contains(entry.getKey())) {
                degrees.add(entry.getValue().size());
            }
        }
        // Also include owned-artifact nodes that have zero edges (degree 0)
        for (String id : allArtifactIds) {
            if (!mutableAdj.containsKey(id)) {
                degrees.add(0);
            }
        }

        int thresholdDegree = 0;
        Set<String> hubArtifactIds = new HashSet<>();

        if (!degrees.isEmpty()) {
            List<Integer> sorted = new ArrayList<>(degrees);
            Collections.sort(sorted);
            int thresholdIdx = (int) (sorted.size() * config.hubDegreeThresholdPercentile());
            if (thresholdIdx >= sorted.size()) thresholdIdx = sorted.size() - 1;
            thresholdDegree = sorted.get(thresholdIdx);

            // Identify hubs first
            for (Map.Entry<String, Map<String, Double>> entry : mutableAdj.entrySet()) {
                String artifactId = entry.getKey();
                if (!allArtifactIds.contains(artifactId)) continue;
                int degree = entry.getValue().size();
                if (degree > thresholdDegree && thresholdDegree > 0) {
                    hubArtifactIds.add(artifactId);
                }
            }

            // Visit each unordered pair once. Both endpoints use their pre-prune degrees;
            // the strongest hub penalty wins, independently of endpoint or iteration order.
            for (Map.Entry<String, Map<String, Double>> entry : mutableAdj.entrySet()) {
                String source = entry.getKey();
                boolean sourceHub = hubArtifactIds.contains(source);
                double sourceFactor = sourceHub ? (double) thresholdDegree / entry.getValue().size() : 1.0;
                for (Map.Entry<String, Double> edge : entry.getValue().entrySet()) {
                    String target = edge.getKey();
                    if (source.compareTo(target) > 0) continue;
                    boolean targetHub = hubArtifactIds.contains(target);
                    if (!sourceHub && !targetHub) continue;
                    Map<String, Double> reverse = mutableAdj.get(target);
                    double targetFactor = targetHub ? (double) thresholdDegree / reverse.size() : 1.0;
                    double penalized = Math.max(edge.getValue() * Math.min(sourceFactor, targetFactor), 0.05);
                    edge.setValue(penalized);
                    reverse.put(source, penalized);
                }
            }
        }

        // Prune edges below threshold
        double pruneThreshold = config.edgePruningThreshold();
        Set<String> toRemoveOuter = new HashSet<>();
        for (Map.Entry<String, Map<String, Double>> entry : mutableAdj.entrySet()) {
            entry.getValue().entrySet().removeIf(e -> e.getValue() < pruneThreshold);
            if (entry.getValue().isEmpty()) {
                toRemoveOuter.add(entry.getKey());
            }
        }
        for (String key : toRemoveOuter) {
            mutableAdj.remove(key);
        }

        return new ClusteringGraph(mutableAdj, hubArtifactIds, allArtifactIds);
    }
}
