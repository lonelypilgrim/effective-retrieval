package io.effective.retrieval.cluster.core;

import io.effective.retrieval.cluster.api.ClusterMembership;
import io.effective.retrieval.cluster.api.ClusterRecord;
import io.effective.retrieval.cluster.api.ClusterSnapshot;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

class ClusterCanonicalIdentityTest {
    private static final String GENERATION = "canonical-430";
    private static final ClusteringConfig CONFIG = new ClusteringConfig(true, 0.98, 0.1, 0.15,
            20, 2, 0.3, 0.65);

    @TestFactory
    Stream<DynamicTest> fallbackIdentityIgnoresAssignmentEncounterOrderAndTemporaryLabel() {
        List<List<String>> orders = List.of(List.of("java.class:Beta", "java.class:Alpha"),
                List.of("java.class:Alpha", "java.class:Beta"));
        return orders.stream().flatMap(order -> Stream.of("temporary-z", "temporary-a").map(label ->
                DynamicTest.dynamicTest(order + " / " + label, () -> {
                    Map<String, String> assignments = assignments(List.of(order), List.of(label));
                    ClusteringGraph graph = graph(assignments.keySet(), List.of(List.of(
                            "java.class:Alpha", "java.class:Beta")));
                    ClusterPostProcessor.Result result = process(assignments, graph, CONFIG);
                    List<String> members = List.of("java.class:Alpha", "java.class:Beta");
                    ClusterRecord expected = plainRecord(members, "Alpha");
                    assertEquals(List.of(expected), result.clusters());
                    assertEquals(memberships(expected), result.memberships());
                    assertEquals(List.of(new ClusterLineageEntry(null, List.of(expected.id()), "NEW", 0.0)),
                            result.lineageEntries());
                })));
    }

    @Test
    void orphanBeforeTargetDeterminesAllFinalIdentityFields() {
        Map<String, String> assignments = assignments(List.of(
                List.of("java.class:Gamma", "java.class:Beta"), List.of("java.class:Alpha")),
                List.of("first-label", "second-label"));
        ClusteringGraph graph = graph(assignments.keySet(), List.of(
                List.of("java.class:Beta", "java.class:Gamma"),
                List.of("java.class:Alpha", "java.class:Beta")));
        ClusterPostProcessor.Result result = process(assignments, graph, CONFIG);
        ClusterRecord expected = plainRecord(List.of("java.class:Alpha", "java.class:Beta", "java.class:Gamma"),
                "Alpha");
        assertEquals(List.of(expected), result.clusters(),
                "Sort the merged members before selecting fallback, name, stable key and hash");
        assertEquals(memberships(expected), result.memberships());
        assertEquals(List.of(new ClusterLineageEntry(null, List.of(expected.id()), "NEW", 0.0)),
                result.lineageEntries());
    }

    @Test
    void canonicalOrphanOrderChoosesLowestNormalAndEnablesMergedMemberCascade() {
        Map<String, String> assignments = assignments(
                List.of(List.of("z2", "z1"), List.of("b"), List.of("a"), List.of("m2", "m1")),
                List.of("label-a", "label-b", "label-c", "label-z"));
        ClusteringGraph graph = graph(assignments.keySet(), List.of(List.of("z1", "z2"),
                List.of("m1", "m2"), List.of("a", "z1"), List.of("a", "m1"), List.of("a", "b")));
        ClusterPostProcessor.Result result = process(assignments, graph, CONFIG);
        ClusterRecord first = plainRecord(List.of("a", "b", "m1", "m2"), "a", List.of("a"));
        ClusterRecord second = plainRecord(List.of("z1", "z2"), "z1", List.of("z1"));
        Map<String, ClusterMembership> expected = memberships(first, second);
        expected.put("a", new ClusterMembership("a", first.id(), List.of(second.id()), 1.0));
        expected.put("z1", new ClusterMembership("z1", second.id(), List.of(first.id()), 1.0));
        assertEquals(List.of(first, second), result.clusters());
        assertEquals(expected, result.memberships(), "b must attach through the earlier merged orphan a");
        assertEquals(List.of(new ClusterLineageEntry(null, List.of(first.id()), "NEW", 0.0),
                new ClusterLineageEntry(null, List.of(second.id()), "NEW", 0.0)), result.lineageEntries());
    }

    @TestFactory
    Stream<DynamicTest> fullLowestTargetDoesNotFallBackToHigherFittingTarget() {
        return Stream.of(false, true).map(drop -> DynamicTest.dynamicTest("drop=" + drop, () -> {
            Map<String, String> assignments = assignments(
                    List.of(List.of("z1", "z2"), List.of("o"), List.of("a3", "a2", "a1")),
                    List.of("first", "second", "last"));
            ClusteringGraph graph = graph(assignments.keySet(), List.of(List.of("o", "a1"), List.of("o", "z1")));
            ClusteringConfig config = new ClusteringConfig(true, 0.98, 0.1, 0.15, 3, 2, 0.3, 0.65, drop);
            ClusterPostProcessor.Result result = process(assignments, graph, config);
            List<List<String>> expectedGroups = drop
                    ? List.of(List.of("a1", "a2", "a3"), List.of("z1", "z2"))
                    : List.of(List.of("a1", "a2", "a3"), List.of("z1", "z2"), List.of("o"));
            assertEquals(expectedGroups, result.clusters().stream().map(ClusterRecord::memberArtifactIds).toList(),
                    "Select canonical a target, refuse its cap, then drop/promote without trying z");
            assertEquals(drop ? Set.of("a1", "a2", "a3", "z1", "z2") : assignments.keySet(),
                    result.memberships().keySet());
            if (!drop) {
                ClusterRecord promoted = result.clusters().get(2);
                assertEquals(List.of("isolated"), promoted.riskTags());
                assertEquals(hashOfCanonicalIds(List.of("o")), promoted.id());
            }
        }));
    }

    @TestFactory
    Stream<DynamicTest> canonicalPromotionOrDropControlsLaterOrphanCascade() {
        return Stream.of(false, true).map(drop -> DynamicTest.dynamicTest("drop=" + drop, () -> {
            Map<String, String> assignments = assignments(List.of(List.of("b"), List.of("a")), List.of("x", "y"));
            ClusterPostProcessor.Result result = process(assignments,
                    graph(assignments.keySet(), List.of(List.of("a", "b"))), CONFIG.withDropUnclusteredOrphans(drop));
            if (drop) {
                assertEquals(List.of(), result.clusters());
                assertEquals(Map.of(), result.memberships());
                assertEquals(List.of(), result.lineageEntries());
            } else {
                ClusterRecord expected = plainRecord(List.of("a", "b"), "a");
                assertEquals(List.of(expected), result.clusters());
                assertEquals(memberships(expected), result.memberships());
            }
        }));
    }

    @TestFactory
    Stream<DynamicTest> wccRepresentativeIsSmallestOwnedMemberAcrossAllCollisionRotations() {
        List<String> ids = List.of("AaAa", "AaBB", "BBAa");
        for (String id : ids) assertEquals(2031744, id.hashCode());
        Map<String, Map<String, Double>> star = Map.of("AaAa", Map.of("AaBB", 1.0, "BBAa", 1.0),
                "AaBB", Map.of("AaAa", 1.0), "BBAa", Map.of("AaAa", 1.0));
        List<ClusteringGraph> rotations = new ArrayList<>();
        Set<String> actualFirstKeys = new LinkedHashSet<>();
        for (int rotation = 0; rotation < 3; rotation++) {
            Map<String, Map<String, Double>> input = new LinkedHashMap<>();
            for (int offset = 0; offset < 3; offset++) {
                String id = ids.get((rotation + offset) % 3);
                input.put(id, star.get(id));
            }
            ClusteringGraph graph = new ClusteringGraph(input, Set.of(), Set.of("AaBB", "BBAa"));
            assertEquals(star, graph.adjacency, "All four directed edges must exist at weight 1");
            assertEquals(Set.of("AaBB", "BBAa"), graph.allArtifactIds, "The center is unowned");
            actualFirstKeys.add(graph.adjacency.keySet().iterator().next());
            rotations.add(graph);
        }
        assertEquals(Set.of("AaAa", "AaBB", "BBAa"), actualFirstKeys,
                "Actual defensive copies must cover every first-key root, independent of JVM salt");
        return rotations.stream().map(graph -> {
            String firstKey = graph.adjacency.keySet().iterator().next();
            return DynamicTest.dynamicTest("actualFirstKey=" + firstKey, () -> {
                Map<String, String> actual = new WCCClusterAlgorithm().assignComponents(graph, CONFIG);
                assertAll("actualFirstKey=" + firstKey + ", actualAssignments=" + actual,
                        () -> assertEquals(Map.of("AaBB", "AaBB", "BBAa", "AaBB"), actual),
                        () -> assertEquals(Set.of("AaBB", "BBAa"), actual.keySet()));
            });
        });
    }

    @Test
    void wccKeepsIsolatesAndEmptyGraphWithoutInventingMembers() {
        WCCClusterAlgorithm algorithm = new WCCClusterAlgorithm();
        assertEquals(Map.of(), algorithm.assignComponents(new ClusteringGraph(Map.of(), Set.of(), Set.of()), CONFIG));
        Map<String, String> actual = algorithm.assignComponents(
                new ClusteringGraph(Map.of(), Set.of(), Set.of("alone")), CONFIG);
        assertEquals(Map.of("alone", "alone"), actual);
        assertEquals(List.of("alone"), new ArrayList<>(actual.keySet()));
    }

    @Test
    void wccThresholdRetainsOwnedConnectionAndExcludesBelowThresholdNeighbor() {
        ClusteringGraph graph = new ClusteringGraph(Map.of("a", Map.of("b", 0.3),
                "b", Map.of("a", 0.3, "c", Math.nextDown(0.3)),
                "c", Map.of("b", Math.nextDown(0.3))), Set.of(), Set.of("a", "b", "c", "isolated"));
        Map<String, String> actual = new WCCClusterAlgorithm().assignComponents(graph, CONFIG);
        assertEquals(Map.of("a", "a", "b", "a", "c", "c", "isolated", "isolated"), actual);
        assertEquals(List.of("a", "b", "c", "isolated"), new ArrayList<>(actual.keySet()));
    }

    @Test
    void mergedPreferredMembersDetermineOrderedFieldsAndFixedPriorLineage() {
        List<String> mixedMembers = List.of("db.table:alpha", "db.table:zeta", "ftl.template:a.ftl",
                "ftl.template:z.ftl", "java.class:Bridge1", "java.class:Bridge2",
                "struts.action:/alpha", "struts.action:/zeta");
        List<String> entrypoints = List.of("struts.action:/alpha", "struts.action:/zeta", "db.table:alpha",
                "db.table:zeta", "ftl.template:a.ftl", "ftl.template:z.ftl");
        String mixedId = hashOfCanonicalIds(List.of("db.table:alpha", "db.table:zeta", "ftl.template:a.ftl",
                "ftl.template:z.ftl", "struts.action:/alpha", "struts.action:/zeta"));
        ClusterRecord expectedMixed = new ClusterRecord(mixedId, "alpha", "Alpha", mixedMembers,
                List.of("java.class:Bridge1", "java.class:Bridge2"), entrypoints,
                Map.of("db.table", 2, "ftl.template", 2, "java.class", 2, "struts.action", 2), List.of(),
                List.of("alpha", "zeta"), List.of("/alpha", "/zeta"), List.of(), List.of(),
                hashOfCanonicalIds(mixedMembers), GENERATION, List.of());
        ClusterRecord expectedOther = plainRecord(List.of("java.class:Other1", "java.class:Other2"),
                "Other1", List.of("java.class:Other1"));
        Map<String, String> raw = assignments(List.of(List.of("struts.action:/zeta", "java.class:Bridge2",
                        "ftl.template:z.ftl", "db.table:zeta"), List.of("java.class:Other2", "java.class:Other1"),
                List.of("struts.action:/alpha"), List.of("java.class:Bridge1"),
                List.of("ftl.template:a.ftl"), List.of("db.table:alpha")),
                List.of("z", "a", "orphan4", "orphan3", "orphan2", "orphan1"));
        List<List<String>> edges = List.of(List.of("db.table:alpha", "java.class:Bridge2"),
                List.of("ftl.template:a.ftl", "java.class:Bridge2"),
                List.of("struts.action:/alpha", "java.class:Bridge2"),
                List.of("java.class:Bridge1", "java.class:Bridge2"),
                List.of("java.class:Bridge1", "java.class:Other1"),
                List.of("java.class:Bridge2", "java.class:Other1"));
        Map<String, String> kinds = new LinkedHashMap<>();
        raw.keySet().forEach(id -> kinds.put(id, id.substring(0, id.indexOf(':'))));
        ClusterSnapshot prior = new ClusterSnapshot("1", "prior-generation", 2, 10,
                List.of(expectedOther, expectedMixed), memberships(expectedMixed, expectedOther));
        ClusterPostProcessor.Result result = new ClusterPostProcessor().process(raw, graph(raw.keySet(), edges),
                CONFIG, kinds, prior, GENERATION);
        Map<String, ClusterMembership> expectedMemberships = memberships(expectedMixed, expectedOther);
        for (String bridge : List.of("java.class:Bridge1", "java.class:Bridge2")) {
            expectedMemberships.put(bridge, new ClusterMembership(bridge, mixedId, List.of(expectedOther.id()), 1.0));
        }
        expectedMemberships.put("java.class:Other1", new ClusterMembership("java.class:Other1", expectedOther.id(),
                List.of(mixedId), 1.0));
        assertEquals(List.of(expectedMixed, expectedOther), result.clusters());
        assertEquals(expectedMemberships, result.memberships());
        assertEquals(List.of(new ClusterLineageEntry(mixedId, List.of(mixedId), "STABLE", 1.0),
                new ClusterLineageEntry(expectedOther.id(), List.of(expectedOther.id()), "STABLE", 1.0)),
                result.lineageEntries(), "Hold prior order fixed; current canonical order drives emission");
    }

    @Test
    void preferredSplitSeedsUseKindThenIdPriorityAndChunksResortBySmallestMember() {
        List<String> members = List.of("struts.action:/z", "struts.action:/a", "java.class:c",
                "java.class:b", "java.class:a", "db.table:b");
        Map<String, String> raw = assignments(List.of(members), List.of("temporary"));
        Map<String, String> kinds = new LinkedHashMap<>();
        members.forEach(id -> kinds.put(id, id.substring(0, id.indexOf(':'))));
        List<List<String>> edges = List.of(List.of("struts.action:/a", "java.class:a"),
                List.of("struts.action:/a", "java.class:b"), List.of("struts.action:/z", "java.class:a"),
                List.of("struts.action:/z", "java.class:b"), List.of("db.table:b", "java.class:b"),
                List.of("db.table:b", "java.class:c"));
        ClusteringConfig config = new ClusteringConfig(true, 0.98, 0.1, 0.15, 2, 2, 0.3, 0.65);
        ClusterPostProcessor.Result result = new ClusterPostProcessor().process(raw,
                graph(raw.keySet(), edges, 0.4), config, kinds, null, GENERATION);
        List<List<String>> expectedGroups = List.of(List.of("db.table:b", "java.class:c"),
                List.of("java.class:a", "struts.action:/a"), List.of("java.class:b", "struts.action:/z"));
        assertEquals(expectedGroups, result.clusters().stream().map(ClusterRecord::memberArtifactIds).toList());
        assertEquals(List.of(List.of("db.table:b"), List.of("struts.action:/a"), List.of("struts.action:/z")),
                result.clusters().stream().map(ClusterRecord::entrypointArtifactIds).toList());
        assertEquals(List.of("b", "A", "Z"), result.clusters().stream().map(ClusterRecord::primaryName).toList());
        assertEquals(List.of(hashOfCanonicalIds(List.of("db.table:b")), hashOfCanonicalIds(List.of("struts.action:/a")),
                hashOfCanonicalIds(List.of("struts.action:/z"))), result.clusters().stream().map(ClusterRecord::id).toList());
        assertEquals(expectedGroups.stream().map(ClusterCanonicalIdentityTest::hashOfCanonicalIds).toList(),
                result.clusters().stream().map(ClusterRecord::memberHash).toList());
        assertEquals(Set.copyOf(members), result.memberships().keySet());
        assertEquals(6, result.clusters().stream().mapToInt(c -> c.memberArtifactIds().size()).sum());
    }

    @Test
    void fallbackSplitAndLeftoverSeedsConserveCanonicalChunks() {
        Map<String, String> raw = assignments(List.of(List.of("i", "h", "g", "f", "e", "d", "c", "b", "a")),
                List.of("one-component"));
        List<List<String>> edges = List.of(List.of("a", "b"), List.of("b", "c"), List.of("c", "d"),
                List.of("d", "e"), List.of("e", "f"), List.of("f", "g"), List.of("g", "h"), List.of("h", "i"));
        ClusteringConfig config = new ClusteringConfig(true, 0.98, 0.1, 0.15, 2, 1, 0.3, 0.65);
        ClusterPostProcessor.Result result = process(raw, graph(raw.keySet(), edges, 0.4), config);
        List<ClusterRecord> expected = List.of(plainRecord(List.of("a", "b"), "a"),
                plainRecord(List.of("c", "d"), "c"), plainRecord(List.of("e", "f"), "e"),
                plainRecord(List.of("g", "h"), "g"), plainRecord(List.of("i"), "i"));
        assertEquals(expected, result.clusters());
        assertEquals(memberships(expected.toArray(ClusterRecord[]::new)), result.memberships());
        assertEquals(9, result.clusters().stream().mapToInt(c -> c.memberArtifactIds().size()).sum());
        assertTrue(result.clusters().stream().allMatch(c -> c.memberArtifactIds().size() <= 2));
    }

    @Test
    void splitOrphansResortBeforePromotionAndCapacityDecisions() {
        // Preferred seed order emits struts, then table, then class. Canonical orphan
        // order must instead promote table and attach class before struts meets the cap.
        String table = "db.table:a", middle = "java.class:b", action = "struts.action:/c";
        Map<String, String> raw = assignments(List.of(List.of(action, middle, table)), List.of("oversized"));
        Map<String, String> kinds = Map.of(table, "db.table", middle, "java.class", action, "struts.action");
        ClusteringConfig config = new ClusteringConfig(true, 0.98, 0.1, 0.15, 2, 2, 0.75, 0.65, false);
        ClusterPostProcessor.Result result = new ClusterPostProcessor().process(raw,
                graph(raw.keySet(), List.of(List.of(table, middle), List.of(middle, action))),
                config, kinds, null, GENERATION);
        String firstId = hashOfCanonicalIds(List.of(table)), secondId = hashOfCanonicalIds(List.of(action));
        ClusterRecord first = new ClusterRecord(firstId, "a", "a", List.of(table, middle), List.of(middle),
                List.of(table), Map.of("db.table", 1, "java.class", 1), List.of(), List.of("a"), List.of(),
                List.of(), List.of(), hashOfCanonicalIds(List.of(table, middle)), GENERATION, List.of());
        ClusterRecord second = new ClusterRecord(secondId, "c", "C", List.of(action), List.of(action),
                List.of(action), Map.of("struts.action", 1), List.of(), List.of(), List.of("/c"),
                List.of(), List.of(), hashOfCanonicalIds(List.of(action)), GENERATION, List.of("isolated"));
        assertEquals(List.of(first, second), result.clusters());
        assertEquals(Map.of(table, new ClusterMembership(table, firstId, List.of(), 1.0),
                middle, new ClusterMembership(middle, firstId, List.of(secondId), 1.0),
                action, new ClusterMembership(action, secondId, List.of(firstId), 1.0)), result.memberships());
    }

    @Test
    void orphanMergeDoesNotReorderEstablishedNormalTargetPriority() {
        Map<String, String> raw = assignments(List.of(List.of("z2", "z1"), List.of("b"), List.of("a"),
                List.of("m2", "m1")), List.of("z", "second-orphan", "first-orphan", "m"));
        ClusteringGraph graph = graph(raw.keySet(), List.of(List.of("a", "z1"), List.of("b", "a"), List.of("b", "m1")));
        ClusterPostProcessor.Result result = process(raw, graph, CONFIG);
        ClusterRecord first = plainRecord(List.of("b", "m1", "m2"), "b", List.of("b"));
        ClusterRecord second = plainRecord(List.of("a", "z1", "z2"), "a", List.of("a"));
        assertEquals(List.of(first, second), result.clusters(),
                "Merging a into z cannot move that target ahead of the original m target for orphan b");
        Map<String, ClusterMembership> expected = memberships(first, second);
        expected.put("b", new ClusterMembership("b", first.id(), List.of(second.id()), 1.0));
        expected.put("a", new ClusterMembership("a", second.id(), List.of(first.id()), 1.0));
        assertEquals(expected, result.memberships());
    }

    @TestFactory
    Stream<DynamicTest> secondaryPublicIdsSortIndependentlyOfAllCollisionNeighborRotations() {
        List<String> targets = List.of("AaAa", "AaBB", "BBAa");
        targets.forEach(id -> assertEquals(2031744, id.hashCode()));
        List<String> expectedSecondaryIds = targets.stream().map(id -> hashOfCanonicalIds(List.of(id))).sorted().toList();
        Map<String, String> raw = assignments(List.of(List.of("owner"), List.of("BBAa"), List.of("AaBB"), List.of("AaAa")),
                List.of("first", "second", "third", "fourth"));
        List<ClusteringGraph> graphs = new ArrayList<>();
        Set<String> firstKeys = new LinkedHashSet<>();
        for (int rotation = 0; rotation < 3; rotation++) {
            Map<String, Double> neighbors = new LinkedHashMap<>();
            for (int offset = 0; offset < 3; offset++) neighbors.put(targets.get((rotation + offset) % 3), 0.5);
            Map<String, Map<String, Double>> adjacency = new LinkedHashMap<>();
            adjacency.put("owner", neighbors);
            targets.forEach(target -> adjacency.put(target, Map.of("owner", 0.5)));
            ClusteringGraph graph = new ClusteringGraph(adjacency, Set.of(), raw.keySet());
            assertEquals(Map.of("AaAa", 0.5, "AaBB", 0.5, "BBAa", 0.5), graph.adjacency.get("owner"));
            firstKeys.add(graph.adjacency.get("owner").keySet().iterator().next());
            graphs.add(graph);
        }
        assertEquals(Set.copyOf(targets), firstKeys, "Actual copied neighbor maps cover every first key");
        ClusteringConfig config = new ClusteringConfig(true, 0.98, 0.1, 0.15, 20, 1, 0.3, 0.65);
        return graphs.stream().map(graph -> DynamicTest.dynamicTest(
                "actualNeighborOrder=" + graph.adjacency.get("owner").keySet(), () -> {
                    ClusterPostProcessor.Result result = process(raw, graph, config);
                    assertEquals(new ClusterMembership("owner", hashOfCanonicalIds(List.of("owner")),
                            expectedSecondaryIds, 1.0), result.memberships().get("owner"));
                    List<ClusterRecord> expected = Stream.of("AaAa", "AaBB", "BBAa", "owner")
                            .map(id -> plainRecord(List.of(id), id, List.of(id))).toList();
                    assertEquals(expected, result.clusters());
                    assertEquals(raw.keySet(), result.memberships().keySet());
                    for (String target : targets) {
                        assertEquals(new ClusterMembership(target, hashOfCanonicalIds(List.of(target)),
                                List.of(hashOfCanonicalIds(List.of("owner"))), 1.0), result.memberships().get(target));
                    }
                }));
    }

    private static Map<String, String> assignments(List<List<String>> groups, List<String> labels) {
        Map<String, String> assignments = new LinkedHashMap<>();
        for (int i = 0; i < groups.size(); i++) {
            for (String member : groups.get(i)) assignments.put(member, labels.get(i));
        }
        return assignments;
    }

    private static ClusteringGraph graph(Set<String> owned, List<List<String>> pairs) {
        return graph(owned, pairs, 0.5);
    }

    private static ClusteringGraph graph(Set<String> owned, List<List<String>> pairs, double weight) {
        Map<String, Map<String, Double>> adjacency = new LinkedHashMap<>();
        for (List<String> pair : pairs) {
            adjacency.computeIfAbsent(pair.get(0), ignored -> new LinkedHashMap<>()).put(pair.get(1), weight);
            adjacency.computeIfAbsent(pair.get(1), ignored -> new LinkedHashMap<>()).put(pair.get(0), weight);
        }
        return new ClusteringGraph(adjacency, Set.of(), owned);
    }

    private static ClusterPostProcessor.Result process(Map<String, String> assignments,
                                                       ClusteringGraph graph, ClusteringConfig config) {
        Map<String, String> kinds = new LinkedHashMap<>();
        assignments.keySet().forEach(id -> kinds.put(id, "java.class"));
        return new ClusterPostProcessor().process(assignments, graph, config, kinds, null, GENERATION);
    }

    private static ClusterRecord plainRecord(List<String> sortedMembers, String name) {
        return plainRecord(sortedMembers, name, List.of());
    }

    private static ClusterRecord plainRecord(List<String> sortedMembers, String name, List<String> bridges) {
        List<String> entrypoints = List.of(sortedMembers.getFirst());
        return new ClusterRecord(hashOfCanonicalIds(entrypoints), name.toLowerCase(), name,
                sortedMembers, bridges, entrypoints, Map.of("java.class", sortedMembers.size()),
                List.of(), List.of(), List.of(), List.of(), List.of(), hashOfCanonicalIds(sortedMembers),
                GENERATION, List.of());
    }

    private static Map<String, ClusterMembership> memberships(ClusterRecord... clusters) {
        Map<String, ClusterMembership> memberships = new LinkedHashMap<>();
        for (ClusterRecord cluster : clusters) {
            for (String member : cluster.memberArtifactIds()) {
                memberships.put(member, new ClusterMembership(member, cluster.id(), List.of(), 1.0));
            }
        }
        return memberships;
    }

    // Published ID contract: SHA-256 of explicitly ordered IDs separated by newline, with no trailing newline.
    // Inputs are independent expected members/anchors; production selection and ClusterIdGenerator are not used.
    private static String hashOfCanonicalIds(List<String> canonicalIds) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(String.join("\n", canonicalIds).getBytes(StandardCharsets.UTF_8));
            return "cluster:" + HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException exception) {
            throw new AssertionError(exception);
        }
    }
}
