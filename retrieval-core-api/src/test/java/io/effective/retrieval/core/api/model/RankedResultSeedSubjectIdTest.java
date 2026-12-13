package io.effective.retrieval.core.api.model;

import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** Feature 299 (T005): {@link RankedResult#seedSubjectId} default-null, wither, and field-preserving copiers. */
class RankedResultSeedSubjectIdTest {

    private RankedResult sampleRow() {
        return new RankedResult("java.method:Foo#bar", "java.method:Foo#bar", "bar", "Foo#bar",
                MatchPhase.GRAPH, 3, 0.6, List.of("name"), "src/Foo.java", true, "reverse hop",
                Confidence.INFERRED, List.of("bar"), "java.method", "core", ModuleSource.DECLARED, null,
                null, null);
    }

    @Test
    void backCompatConstructorsDefaultSeedSubjectIdNull() {
        RankedResult compact = new RankedResult("id", "id", MatchPhase.EXACT, 1, 1.0, List.of(), "x");
        assertThat(compact.seedSubjectId()).isNull();

        RankedResult thirteen = new RankedResult("id", "id", "n", "q", MatchPhase.BM25, 1, 0.5,
                List.of("f"), "src", true, "e", Confidence.HEURISTIC, List.of());
        assertThat(thirteen.seedSubjectId()).isNull();

        assertThat(sampleRow().seedSubjectId()).isNull();
    }

    @Test
    void withSeedSubjectIdSetsItAndCopiersPreserveIt() {
        RankedResult seeded = sampleRow().withSeedSubjectId("java.class:Concept");
        assertThat(seeded.seedSubjectId()).isEqualTo("java.class:Concept");

        // Every field-preserving copier retains the stamped subject id.
        assertThat(seeded.withRank(9).seedSubjectId()).isEqualTo("java.class:Concept");
        assertThat(seeded.withConfidence(Confidence.HEURISTIC).seedSubjectId()).isEqualTo("java.class:Concept");
        assertThat(seeded.withRole("x").seedSubjectId()).isEqualTo("java.class:Concept");
        assertThat(seeded.withContentMatch(null).seedSubjectId()).isEqualTo("java.class:Concept");
        assertThat(seeded.withMembers(List.of(), 0).seedSubjectId()).isEqualTo("java.class:Concept");

        // Original is untouched (immutability).
        assertThat(sampleRow().seedSubjectId()).isNull();
    }
}
