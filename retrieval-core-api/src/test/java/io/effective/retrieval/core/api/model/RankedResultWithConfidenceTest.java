package io.effective.retrieval.core.api.model;

import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** Feature 133: {@link RankedResult#withConfidence} is field-drop-safe (mirrors withRank). */
class RankedResultWithConfidenceTest {

    @Test
    void capsConfidencePreservingEveryOtherField() {
        SourceLocation location = new SourceLocation("src/Foo.java", 10, 10,
                RangePrecision.DECLARATION_LINE, CoordinateSource.PRIMARY_EVIDENCE);
        RankedResult original = new RankedResult("java.method:com.acme.Foo#bar()",
                "java.method:com.acme.Foo#bar()", "bar", "com.acme.Foo#bar()", MatchPhase.BM25, 3, 0.87,
                List.of("searchableText"), "src/Foo.java", true, "Query-local BM25 text match",
                Confidence.EXACT, List.of("bar", "foo"), "java.method", "core",
                ModuleSource.DECLARED, location);

        RankedResult capped = original.withConfidence(Confidence.HEURISTIC);

        assertThat(capped.confidence()).isEqualTo(Confidence.HEURISTIC);
        // Everything else is identical.
        assertThat(capped.id()).isEqualTo(original.id());
        assertThat(capped.artifactId()).isEqualTo(original.artifactId());
        assertThat(capped.name()).isEqualTo(original.name());
        assertThat(capped.qualifiedName()).isEqualTo(original.qualifiedName());
        assertThat(capped.matchPhase()).isEqualTo(MatchPhase.BM25);
        assertThat(capped.rank()).isEqualTo(3);
        assertThat(capped.score()).isEqualTo(0.87);
        assertThat(capped.matchedFields()).isEqualTo(original.matchedFields());
        assertThat(capped.sourceLocation()).isEqualTo(original.sourceLocation());
        assertThat(capped.evidenceAvailable()).isTrue();
        assertThat(capped.explanation()).isEqualTo(original.explanation());
        assertThat(capped.matchedTokens()).isEqualTo(original.matchedTokens());
        assertThat(capped.kind()).isEqualTo("java.method");
        assertThat(capped.module()).isEqualTo("core");
        assertThat(capped.moduleSource()).isEqualTo(ModuleSource.DECLARED);
        assertThat(capped.location()).isEqualTo(location);
    }
}
