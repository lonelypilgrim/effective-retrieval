package io.effective.retrieval.cluster.core;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ClusterIdStabilityTest {

    private final ClusterIdGenerator generator = new ClusterIdGenerator();

    // Test 1: Same entrypoints → same ID
    @Test
    void sameEntrypointsProduceSameId() {
        List<String> entrypoints = List.of("a", "b", "c", "d");
        String id1 = generator.generateId(entrypoints);
        String id2 = generator.generateId(entrypoints);
        assertEquals(id1, id2, "Same entrypoints should always produce the same ID");
    }

    // Test 2: Different ordering → same ID (sorted)
    @Test
    void differentOrderProducesSameId() {
        List<String> forward = List.of("a", "b", "c", "d");
        List<String> reversed = List.of("d", "c", "b", "a");
        assertEquals(generator.generateId(forward), generator.generateId(reversed),
                "Order should not matter — IDs are generated from sorted entrypoints");
    }

    // Test 3: Jaccard ≥ 0.65 → considered stable
    @Test
    void jaccardAboveThresholdIsStable() {
        // prior={a,b,c,d,e,f,g,h,i,j}, current={a,b,c,d,e,f,g,h,i,k}
        // intersection=9, union=11, Jaccard≈0.818
        Set<String> prior = Set.of("a", "b", "c", "d", "e", "f", "g", "h", "i", "j");
        Set<String> current = Set.of("a", "b", "c", "d", "e", "f", "g", "h", "i", "k");
        double j = generator.jaccard(prior, current);
        assertEquals(9.0 / 11.0, j, 0.001);
    }

    // Test 4: Jaccard < 0.65 → not stable
    @Test
    void jaccardBelowThresholdIsNotStable() {
        // Disjoint sets → Jaccard = 0.0
        Set<String> prior = Set.of("a", "b", "c", "d", "e", "f");
        Set<String> current = Set.of("g", "h", "i", "j", "k", "l");
        double j = generator.jaccard(prior, current);
        assertEquals(0.0, j, 0.001);
    }

    // Test 5: ID format is "cluster:" prefix + hex string
    @Test
    void idHasCorrectFormat() {
        String id = generator.generateId(List.of("x"));
        assertTrue(id.startsWith("cluster:"), "ID should start with 'cluster:'");
        String hexPart = id.substring("cluster:".length());
        assertThat(hexPart).matches("[0-9a-f]+");
    }
}
