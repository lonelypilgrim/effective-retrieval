package io.effective.retrieval.index.lucene;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.structural.Cardinality;
import io.effective.retrieval.core.api.model.structural.MatchStyle;
import io.effective.retrieval.core.api.model.structural.StructuralAttribute;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Feature 292 (T044) — Lucene resolve retrieval edge contracts beyond {@link LuceneResolveSymbolCandidatesTest}. */
class LuceneResolveSymbolEdgeTest {

    private LuceneArtifactSearch lucene;

    @BeforeEach
    void setUp() {
        lucene = new LuceneArtifactSearch();
        lucene.setStructuralAttributeProjection(Map.of(
                "java.method", List.of(new StructuralAttribute("java.method", "containingType",
                        Cardinality.SINGLE, MatchStyle.GLOB, Confidence.EXACT))));
        lucene.index(List.of(
                artifact("java.class:com.example.T", "java.class", "T", "com.example.T", Map.of()),
                artifact("java.method:com.example.T#work", "java.method", "work", "com.example.T#work",
                        Map.of("containingType", "com.example.T"))), "gen-edge");
    }

    @Test
    void ownerFqnPresentFalseForUnknownOwner() {
        assertThat(lucene.ownerFqnPresent("com.missing.Owner")).isFalse();
    }

    @Test
    void resolveCandidatesWithKindHintReturnsOnlyThatKind() {
        List<ResolveCandidate> hits = lucene.resolveSymbolCandidates("T", null, "java.class", null).candidates();
        assertThat(hits).extracting(ResolveCandidate::kind).containsOnly("java.class");
    }

    @Test
    void resolveCandidatesWithQualifiedNameClauseTagsStrength() {
        List<ResolveCandidate> hits = lucene.resolveSymbolCandidates("T", "com.example.T", null, null).candidates();
        assertThat(hits).hasSize(1);
        assertThat(hits.get(0).matchStrength()).isEqualTo(ResolveMatchStrength.QUALIFIED_NAME);
        assertThat(hits.get(0).id()).isEqualTo("java.class:com.example.T");
    }

    @Test
    void getByIdNormalizedFallbackResolvesCaseVariant() {
        assertThat(lucene.getById("java.class:COM.example.t")).isPresent();
    }

    @Test
    void resolveCandidateExposesSourceLocationAndConfidence() {
        List<ResolveCandidate> hits = lucene.resolveSymbolCandidates("work", null, null, "com.example.T").candidates();
        assertThat(hits.get(0).sourceLocation()).isEqualTo("src/T.java:10");
        assertThat(hits.get(0).confidence()).isEqualTo(Confidence.EXACT);
    }

    @Test
    void blankKindHintIgnoredAtQueryLayer() {
        List<ResolveCandidate> withBlank = lucene.resolveSymbolCandidates("work", null, "  ", null).candidates();
        List<ResolveCandidate> without = lucene.resolveSymbolCandidates("work", null, null, null).candidates();
        assertThat(withBlank).extracting(ResolveCandidate::id)
                .containsExactlyElementsOf(without.stream().map(ResolveCandidate::id).toList());
    }

    private static Artifact artifact(String id, String kind, String name, String qn, Map<String, Object> fields) {
        Evidence evidence = new Evidence("p", "T.java", 10, 10, name, "x", Confidence.EXACT);
        return new Artifact(id, kind, "root", name, qn, "summary", name, "src/T.java:10",
                fields, "p", "gen-edge", List.of(evidence));
    }
}
