package io.effective.retrieval.core.api.model;

import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** Feature 297: {@link RankedResult#withMembers} and field-preserving copiers. */
class RankedResultMembersTest {

    @Test
    void withMembersSetsFieldsAndCopiersPreserveThem() {
        RankedResult child = new RankedResult("java.method:T#m", "java.method:T#m", "m", "T#m",
                MatchPhase.BM25, 2, 0.8, List.of("searchableText"), "src", true, "match",
                Confidence.HEURISTIC, List.of("m"), "java.method", "api", ModuleSource.DECLARED, null, null, null);
        RankedResult original = new RankedResult("java.class:T", "java.class:T", "T", "T",
                MatchPhase.BM25, 1, 0.9, List.of("searchableText"), "src", true, "match",
                Confidence.HEURISTIC, List.of("t"), "java.class", "api", ModuleSource.DECLARED, null, null, null);

        RankedResult withMembers = original.withMembers(List.of(child), 3);

        assertThat(withMembers.members()).hasSize(1);
        assertThat(withMembers.members().get(0).artifactId()).isEqualTo("java.method:T#m");
        assertThat(withMembers.members().get(0).members()).isEmpty();
        assertThat(withMembers.omittedMemberCount()).isEqualTo(3);
        assertThat(withMembers.withConfidence(Confidence.EXACT).omittedMemberCount()).isEqualTo(3);
        assertThat(withMembers.withRank(5).members()).hasSize(1);
        assertThat(withMembers.withRole("x").members()).hasSize(1);
        assertThat(withMembers.withContentMatch(
                new ContentMatchEvidence(ContentMatchRole.DEFINES, "T")).omittedMemberCount()).isEqualTo(3);
        assertThat(original.members()).isEmpty();
        assertThat(original.omittedMemberCount()).isZero();
    }

    @Test
    void backCompatConstructorsDefaultEmptyMembersAndZeroOmitted() {
        RankedResult compact = new RankedResult("id", "id", MatchPhase.EXACT, 1, 1.0, List.of(), "x");
        assertThat(compact.members()).isEmpty();
        assertThat(compact.omittedMemberCount()).isZero();

        RankedResult withRole = new RankedResult("id", "id", "n", "q", MatchPhase.BM25, 1, 0.5,
                List.of("f"), "src", true, "e", Confidence.HEURISTIC, List.of(), "java.class", "api",
                ModuleSource.DECLARED, null, null, "role");
        assertThat(withRole.members()).isEmpty();
        assertThat(withRole.omittedMemberCount()).isZero();
    }
}
