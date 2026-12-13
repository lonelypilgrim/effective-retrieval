package io.effective.retrieval.cluster.core;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class ClusterIdGeneratorTest {

    private final ClusterIdGenerator generator = new ClusterIdGenerator();

    @Test
    void generatedIdHasClusterPrefix() {
        String id = generator.generateId(List.of("a", "b", "c"));

        assertTrue(id.startsWith("cluster:"),
                "Generated ID must start with 'cluster:' but was: " + id);
    }

    @Test
    void sameEntrypointsProduceSameId() {
        String id1 = generator.generateId(List.of("a", "b", "c"));
        String id2 = generator.generateId(List.of("c", "a", "b")); // different order

        assertEquals(id1, id2, "IDs must be stable regardless of input order");
    }

    @Test
    void differentEntrypointsProduceDifferentIds() {
        String id1 = generator.generateId(List.of("a", "b", "c"));
        String id2 = generator.generateId(List.of("a", "b", "d"));

        assertNotEquals(id1, id2);
    }

    @Test
    void jaccardOfIdenticalSetsIsOne() {
        Set<String> s = Set.of("a", "b", "c");

        assertEquals(1.0, generator.jaccard(s, s), 0.001);
    }

    @Test
    void jaccardOfDisjointSetsIsZero() {
        assertEquals(0.0, generator.jaccard(Set.of("a", "b"), Set.of("c", "d")), 0.001);
    }

    @Test
    void jaccardOfBothEmptyIsOne() {
        assertEquals(1.0, generator.jaccard(Set.of(), Set.of()), 0.001);
    }

    @Test
    void jaccardPartialOverlap() {
        // {a,b,c} ∩ {b,c,d} = {b,c}, union = {a,b,c,d} → 2/4 = 0.5
        assertEquals(0.5, generator.jaccard(Set.of("a", "b", "c"), Set.of("b", "c", "d")), 0.001);
    }

    @Test
    void generateIdForSingleArtifact() {
        String id = generator.generateId(List.of("only-one"));

        assertTrue(id.startsWith("cluster:"),
                "Generated ID must start with 'cluster:' but was: " + id);
        // SHA-256 hex digest is always 64 characters
        assertEquals("cluster:".length() + 64, id.length(),
                "ID must be 'cluster:' prefix + 64-char SHA-256 hex");
    }

    @Test
    void jaccardWithOneEmptySet() {
        // {} ∩ {a} = {}, union = {a} → 0/1 = 0.0
        assertEquals(0.0, generator.jaccard(Set.of(), Set.of("a")), 0.001);
    }

    @Test
    void generatedIdUsesLowercaseHex() {
        String id = generator.generateId(List.of("artifact-x"));
        String hex = id.substring("cluster:".length());
        assertEquals(hex, hex.toLowerCase(), "SHA-256 digest must be lowercase hex");
    }

    @Test
    void jaccardIsSymmetric() {
        Set<String> s1 = Set.of("x", "y");
        Set<String> s2 = Set.of("y", "z");

        assertEquals(generator.jaccard(s1, s2), generator.jaccard(s2, s1), 0.001);
    }
}
