package io.effective.retrieval.core.runtime.service;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.runtime.service.RetrievalService.TraverseDirection;
import io.effective.retrieval.core.runtime.service.RetrievalService.TraverseQuery;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * Feature 287 (FR-011): the additive {@code includeLexical} component (7th) on
 * {@link RetrievalService.TraverseQuery} — {@code defaults()} and the back-compat 6-arg constructor both
 * default it to {@code false}; the canonical 7-arg constructor sets it explicitly.
 */
class TraverseQueryIncludeLexicalTest {

    @Test
    void defaultsIncludeLexicalOff() {
        assertThat(TraverseQuery.defaults().includeLexical()).isFalse();
    }

    @Test
    void backCompatSixArgConstructorDefaultsIncludeLexicalFalse() {
        TraverseQuery query = new TraverseQuery("java.class:A", "java.class:B", 8, 3, Set.of(),
                TraverseDirection.FORWARD);
        assertThat(query.includeLexical()).isFalse();
        // Every other field still threads through correctly.
        assertThat(query.fromArtifactId()).isEqualTo("java.class:A");
        assertThat(query.toArtifactId()).isEqualTo("java.class:B");
        assertThat(query.maxDepth()).isEqualTo(8);
        assertThat(query.maxPaths()).isEqualTo(3);
        assertThat(query.direction()).isEqualTo(TraverseDirection.FORWARD);
    }

    @Test
    void canonicalSevenArgConstructorSetsIncludeLexicalExplicitly() {
        TraverseQuery query = new TraverseQuery("java.class:A", null, 8, 3, Set.of(),
                TraverseDirection.REVERSE, true);
        assertThat(query.includeLexical()).isTrue();
    }
}
