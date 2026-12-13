package io.effective.retrieval.cluster.core;

import java.util.Map;

interface ClusterAlgorithmProvider {
    Map<String, String> assignComponents(ClusteringGraph graph, ClusteringConfig config);
}
