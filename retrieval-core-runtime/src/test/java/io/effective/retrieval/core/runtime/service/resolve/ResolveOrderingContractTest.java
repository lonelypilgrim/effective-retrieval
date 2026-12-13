package io.effective.retrieval.core.runtime.service.resolve;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.index.lucene.ResolveMatchStrength;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;

/** Feature 292 (T044) — §8 ordering oracle: strength, nulls-last qualifiedName, artifactId tie-break. */
class ResolveOrderingContractTest {

    @TempDir
    Path projectRoot;

    @Test
    void qualifiedNameMatchStrengthSortsBeforeSimpleNameMatch() {
        RetrievalService service = ResolveSymbolTestFixtures.service(projectRoot, List.of(
                ResolveSymbolTestFixtures.javaClass("java.class:com.example.FooBar", "FooBar", "com.example.FooBar"),
                ResolveSymbolTestFixtures.javaClass("java.class:other.FooBar", "FooBar", "other.FooBar")));
        var bySimple = service.resolveSymbol(new ResolveSymbolRequest("FooBar", null, 10));
        assertThat(bySimple.variant()).isEqualTo(ResolveSymbolOutcome.Variant.CANDIDATES);
        assertThat(bySimple.candidates()).extracting(r -> r.artifactId())
                .containsExactly("java.class:com.example.FooBar", "java.class:other.FooBar");
        // Feature 514 (FR-001): a dotted name competes only with types whose qualified name equals it or ends
        // with it on a segment boundary, so the FQN no longer also returns other.FooBar.
        var byFqn = service.resolveSymbol(new ResolveSymbolRequest("com.example.FooBar", null, 10));
        assertThat(byFqn.variant()).isEqualTo(ResolveSymbolOutcome.Variant.UNIQUE);
        assertThat(byFqn.unique().artifactId()).isEqualTo("java.class:com.example.FooBar");
    }

    /**
     * Feature 514 (plan D7): the ordering claim on a case where both legitimately compete. {@code example.FooBar}
     * is the exact qualified name of one type (QUALIFIED_NAME) and a segment suffix of another (SIMPLE_NAME).
     */
    @Test
    void anExactQualifiedNameSortsBeforeASuffixMatchOfTheSameWrittenName() {
        RetrievalService service = ResolveSymbolTestFixtures.service(projectRoot, List.of(
                ResolveSymbolTestFixtures.javaClass("java.class:com.example.FooBar", "FooBar", "com.example.FooBar"),
                ResolveSymbolTestFixtures.javaClass("java.class:example.FooBar", "FooBar", "example.FooBar")));
        var outcome = service.resolveSymbol(new ResolveSymbolRequest("example.FooBar", null, 10));
        assertThat(outcome.variant()).isEqualTo(ResolveSymbolOutcome.Variant.CANDIDATES);
        assertThat(outcome.candidates()).extracting(r -> r.artifactId())
                .containsExactly("java.class:example.FooBar", "java.class:com.example.FooBar");
    }

    @Test
    void orderingIsDeterministicAcrossRepeatedCalls() {
        RetrievalService service = ResolveSymbolTestFixtures.service(projectRoot, threeSaveTypes());
        var first = service.resolveSymbol(new ResolveSymbolRequest("save", null, 10));
        var second = service.resolveSymbol(new ResolveSymbolRequest("save", null, 10));
        assertThat(second.candidates()).extracting(r -> r.artifactId())
                .containsExactlyElementsOf(first.candidates().stream().map(r -> r.artifactId()).toList());
    }

    @Test
    void artifactIdLexicographicTieBreakWhenStrengthAndQnEqual() {
        RetrievalService service = ResolveSymbolTestFixtures.service(projectRoot, List.of(
                ResolveSymbolTestFixtures.javaMethod("java.method:z.Z#m", "m", "z.Z#m", "z.Z"),
                ResolveSymbolTestFixtures.javaMethod("java.method:a.A#m", "m", "a.A#m", "a.A"),
                ResolveSymbolTestFixtures.javaMethod("java.method:m.M#m", "m", "m.M#m", "m.M")));
        var outcome = service.resolveSymbol(new ResolveSymbolRequest("m", null, 10));
        assertThat(outcome.candidates()).extracting(r -> r.artifactId()).containsExactly(
                "java.method:a.A#m", "java.method:m.M#m", "java.method:z.Z#m");
    }

    @Test
    void blankQualifiedNameSortsAfterNonNullWithSameStrength() {
        RetrievalService service = ResolveSymbolTestFixtures.service(projectRoot, List.of(
                ResolveSymbolTestFixtures.javaMethod("java.method:b#m", "m", "b.b#m", "b"),
                ResolveSymbolTestFixtures.javaMethod("java.method:a#m", "m", "", "a"),
                ResolveSymbolTestFixtures.javaMethod("java.method:c#m", "m", "c.c#m", "c")));
        var outcome = service.resolveSymbol(new ResolveSymbolRequest("m", null, 10));
        assertThat(outcome.candidates()).extracting(r -> r.artifactId()).containsExactly(
                "java.method:b#m", "java.method:c#m", "java.method:a#m");
    }

    @Test
    void limitTruncationPreservesPrefixOfOrderedList() {
        RetrievalService service = ResolveSymbolTestFixtures.service(projectRoot, threeSaveTypes());
        var outcome = service.resolveSymbol(new ResolveSymbolRequest("save", null, 2));
        assertThat(outcome.variant()).isEqualTo(ResolveSymbolOutcome.Variant.CANDIDATES);
        assertThat(outcome.candidates()).hasSize(2);
        assertThat(outcome.omittedCount()).isEqualTo(1);
        assertThat(outcome.truncated()).isTrue();
        assertThat(outcome.candidates()).extracting(r -> r.artifactId())
                .containsExactly("java.method:com.a.A#save", "java.method:com.b.B#save");
    }

    @Test
    void ranksAreOneBasedContiguousInCandidateList() {
        RetrievalService service = ResolveSymbolTestFixtures.service(projectRoot, threeSaveTypes());
        var outcome = service.resolveSymbol(new ResolveSymbolRequest("save", null, 10));
        assertThat(outcome.candidates()).extracting(ResolvedRef::rank).containsExactly(1, 2, 3);
    }

    @Test
    void uniqueRowAlwaysHasRankOne() {
        RetrievalService service = ResolveSymbolTestFixtures.service(projectRoot, List.of(
                ResolveSymbolTestFixtures.javaClass("java.class:a.A", "A", "a.A")));
        assertThat(service.resolveSymbol(new ResolveSymbolRequest("A", null, null)).unique().rank())
                .isEqualTo(1);
    }

    @Test
    void comparatorOrdersQualifiedNameStrengthBeforeSimpleName() {
        var qualified = new io.effective.retrieval.index.lucene.ResolveCandidate(
                "a", "n", "q", "k", "loc", null, Confidence.EXACT, Map.of(),
                ResolveMatchStrength.QUALIFIED_NAME);
        var simple = new io.effective.retrieval.index.lucene.ResolveCandidate(
                "b", "n", "q", "k", "loc", null, Confidence.EXACT, Map.of(),
                ResolveMatchStrength.SIMPLE_NAME);
        assertThat(ResolveSymbolOrdering.CANDIDATE_ORDER.compare(qualified, simple)).isNegative();
    }

    @Test
    void fqnQueryRanksQualifiedNameMatchFirstUnderLimit() {
        RetrievalService service = ResolveSymbolTestFixtures.service(projectRoot, List.of(
                ResolveSymbolTestFixtures.javaClass("java.class:com.example.FooBar", "FooBar", "com.example.FooBar"),
                ResolveSymbolTestFixtures.javaClass("java.class:other.FooBar", "FooBar", "other.FooBar")));
        // Feature 514 (FR-001, plan D7): the FQN now has one survivor, so it is unique even under limit 1.
        var byFqn = service.resolveSymbol(new ResolveSymbolRequest("com.example.FooBar", null, 1));
        assertThat(byFqn.variant()).isEqualTo(ResolveSymbolOutcome.Variant.UNIQUE);
        assertThat(byFqn.unique().artifactId()).isEqualTo("java.class:com.example.FooBar");
        // The limit-1 ordering claim, on two legitimate survivors: the exact match first, the suffix omitted.
        RetrievalService both = ResolveSymbolTestFixtures.service(projectRoot, List.of(
                ResolveSymbolTestFixtures.javaClass("java.class:com.example.FooBar", "FooBar", "com.example.FooBar"),
                ResolveSymbolTestFixtures.javaClass("java.class:example.FooBar", "FooBar", "example.FooBar")));
        var outcome = both.resolveSymbol(new ResolveSymbolRequest("example.FooBar", null, 1));
        assertThat(outcome.variant()).isEqualTo(ResolveSymbolOutcome.Variant.CANDIDATES);
        assertThat(outcome.candidates()).extracting(r -> r.artifactId())
                .containsExactly("java.class:example.FooBar");
        assertThat(outcome.candidates().get(0).rank()).isEqualTo(1);
        assertThat(outcome.omittedCount()).isEqualTo(1);
    }

    @Test
    void fqnTypeQueryProducesUniqueWhenSimpleNamesDiffer() {
        RetrievalService service = ResolveSymbolTestFixtures.service(projectRoot, List.of(
                ResolveSymbolTestFixtures.javaClass("java.class:com.example.FooBar", "FooBar", "com.example.FooBar"),
                ResolveSymbolTestFixtures.javaClass("java.class:other.Baz", "Baz", "other.Baz")));
        var outcome = service.resolveSymbol(new ResolveSymbolRequest("com.example.FooBar", null, null));
        assertThat(outcome.variant()).isEqualTo(ResolveSymbolOutcome.Variant.UNIQUE);
        assertThat(outcome.unique().confidence()).isEqualTo(Confidence.EXACT);
    }

    private static List<io.effective.retrieval.core.api.model.Artifact> threeSaveTypes() {
        return List.of(
                ResolveSymbolTestFixtures.javaMethod("java.method:com.c.C#save", "save", "com.c.C#save", "com.c.C"),
                ResolveSymbolTestFixtures.javaMethod("java.method:com.a.A#save", "save", "com.a.A#save", "com.a.A"),
                ResolveSymbolTestFixtures.javaMethod("java.method:com.b.B#save", "save", "com.b.B#save", "com.b.B"));
    }
}
