package io.effective.retrieval.cluster.core;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import io.effective.retrieval.cluster.api.ClusterMembership;
import io.effective.retrieval.cluster.api.ClusterRecord;
import io.effective.retrieval.cluster.api.ClusterSnapshot;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.LinkTypeTier;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

/** One independently launched JVM per algorithm and permutation; never invoked in-process by the test. */
public final class ClusterDeterminismWorker {
    private static final String GENERATION = "process-430-current";
    private static final String PRODUCER = "determinism-fixture";

    private ClusterDeterminismWorker() { }

    public static void main(String[] args) throws Exception {
        if (args.length != 2) throw new IllegalArgumentException("Expected algorithm and input order");
        String algorithm = args[0];
        String order = args[1];
        ClusterAlgorithmProvider provider = switch (algorithm) {
            case "wcc" -> new WCCClusterAlgorithm();
            case "leiden" -> new LeidenClusterAlgorithm();
            default -> throw new IllegalArgumentException("Unknown algorithm: " + algorithm);
        };
        List<Artifact> artifacts = new ArrayList<>();
        List<Link> links = new ArrayList<>();
        for (List<String> clique : List.of(List.of("Alpha", "Beta", "Gamma"),
                List.of("Lima", "Mike", "November"))) {
            clique.forEach(name -> artifacts.add(artifact(name)));
            for (int i = 0; i < clique.size(); i++) {
                for (int j = i + 1; j < clique.size(); j++) {
                    String source = "java.class:" + clique.get(i), target = "java.class:" + clique.get(j);
                    links.add(new Link("calls:" + source + "->" + target, source, target, "calls", Confidence.EXACT,
                            "clique connection", Map.of(), PRODUCER, GENERATION, List.of(evidence())));
                }
            }
        }
        artifacts.add(artifact("Abandoned"));
        switch (order) {
            case "forward" -> { }
            case "reverse" -> {
                Collections.reverse(artifacts);
                Collections.reverse(links);
            }
            case "shuffle" -> {
                Collections.shuffle(artifacts, new Random(430));
                Collections.shuffle(links, new Random(431));
            }
            default -> throw new IllegalArgumentException("Unknown order: " + order);
        }

        var source = new GraphSnapshotStore().build(GENERATION, GENERATION, artifacts, links);
        ClusteringConfig config = new ClusteringConfig(true, 0.98, 0.10, 0.15, 20, 3, 0.30, 0.65,
                true, algorithm, 0.0010, 10, 42L);
        ClusteringLinkScope registry = new ClusteringLinkScope(Map.of("calls", LinkTypeTier.STRUCTURAL_STRONG),
                Map.of("java.class", PRODUCER));
        ClusteringGraph projected = new GraphProjection().project(source, registry, config);
        Map<String, String> kinds = new LinkedHashMap<>();
        artifacts.forEach(artifact -> kinds.put(artifact.id(), artifact.kind()));
        var result = new ClusterPostProcessor().process(provider.assignComponents(projected, config), projected,
                config, kinds, prior(), source.graphGenerationId());
        ClusterSnapshot snapshot = new ClusterSnapshotBuilder().build(result.clusters(), result.memberships(),
                source.graphGenerationId());
        // Only map-key serialization is normalized here. Cluster/member/anchor/lineage order remains observable.
        ObjectMapper json = new ObjectMapper().enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS);
        System.out.println(json.writeValueAsString(Map.of("snapshot", snapshot,
                "lineageEntries", result.lineageEntries())));
    }

    private static Artifact artifact(String name) {
        return new Artifact("java.class:" + name, "java.class", "fixture", name, name, "fixture class", name,
                "Graph.java:1", Map.of(), PRODUCER, GENERATION, List.of(evidence()));
    }

    private static Evidence evidence() {
        return new Evidence(PRODUCER, "Graph.java", 1, 1, "fixture", "declared fixture graph", Confidence.EXACT);
    }

    private static ClusterSnapshot prior() {
        String id = "cluster:96fa457306eddfb7b47b28723f00394ef8858916545aa716e418f953b203453a";
        List<String> members = List.of("java.class:Alpha", "java.class:Beta", "java.class:Gamma");
        ClusterRecord record = new ClusterRecord(id, "alpha", "Alpha", members, List.of(),
                List.of("java.class:Alpha"), Map.of("java.class", 3), List.of(), List.of(), List.of(), List.of(),
                List.of(), "cluster:65fbd7657b3a0922abf163f28620ddf0158cf5879071c26a96d5bcb1c079016e",
                "process-430-prior", List.of());
        Map<String, ClusterMembership> memberships = new LinkedHashMap<>();
        for (String member : members) memberships.put(member, new ClusterMembership(member, id, List.of(), 1.0));
        return new ClusterSnapshot("cluster-snapshot.v1", "process-430-prior", 1, 3, List.of(record), memberships);
    }
}
