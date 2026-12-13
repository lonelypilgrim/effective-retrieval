package io.effective.retrieval.index.lucene;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.structural.Cardinality;
import io.effective.retrieval.core.api.model.structural.MatchStyle;
import io.effective.retrieval.core.api.model.structural.StructuralAttribute;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Feature 292 (T005) — resolveSymbolCandidates + kindPresent mechanics. */
class LuceneResolveSymbolCandidatesTest {

    private LuceneArtifactSearch lucene;

    @BeforeEach
    void setUp() {
        lucene = new LuceneArtifactSearch();
        lucene.setStructuralAttributeProjection(Map.of(
                "java.method", List.of(new StructuralAttribute("java.method", "containingType",
                        Cardinality.SINGLE, MatchStyle.GLOB, Confidence.EXACT)),
                "java.class", List.of()));
        Map<String, Object> doGetFields = new LinkedHashMap<>();
        doGetFields.put("containingType", "org.example.OpenCmsServlet");
        lucene.index(List.of(
                artifact("java.class:org.example.OpenCmsServlet", "java.class", "OpenCmsServlet",
                        "org.example.OpenCmsServlet", Map.of()),
                artifact("java.method:org.example.OpenCmsServlet#doGet", "java.method", "doGet",
                        "org.example.OpenCmsServlet#doGet", doGetFields),
                artifact("java.method:org.example.Other#doGet", "java.method", "doGet",
                        "org.example.Other#doGet", Map.of("containingType", "org.example.Other"))),
                "gen-1");
    }

    @Test
    void returnsFullExactNameHitSetWithoutEarlyLimitTruncation() {
        List<ResolveCandidate> hits = lucene.resolveSymbolCandidates("doGet", null, null, null).candidates();
        assertThat(hits).extracting(ResolveCandidate::id).containsExactlyInAnyOrder(
                "java.method:org.example.OpenCmsServlet#doGet",
                "java.method:org.example.Other#doGet");
    }

    @Test
    void fqnSubCaseAddsContainingTypeMustClause() {
        List<ResolveCandidate> hits = lucene.resolveSymbolCandidates("doGet", null, null,
                "org.example.OpenCmsServlet").candidates();
        assertThat(hits).extracting(ResolveCandidate::id)
                .containsExactly("java.method:org.example.OpenCmsServlet#doGet");
    }

    @Test
    void qualifiedNameMatchTagsMatchStrength() {
        List<ResolveCandidate> hits = lucene.resolveSymbolCandidates("OpenCmsServlet", "org.example.OpenCmsServlet",
                null, null).candidates();
        assertThat(hits).hasSize(1);
        assertThat(hits.get(0).matchStrength()).isEqualTo(ResolveMatchStrength.QUALIFIED_NAME);
    }

    @Test
    void simpleNameMatchTagsSimpleStrength() {
        List<ResolveCandidate> hits = lucene.resolveSymbolCandidates("OpenCmsServlet", null, null, null).candidates();
        assertThat(hits.get(0).matchStrength()).isEqualTo(ResolveMatchStrength.SIMPLE_NAME);
    }

    @Test
    void kindPresentUsesDocFreq() {
        assertThat(lucene.kindPresent("java.class")).isTrue();
        assertThat(lucene.kindPresent("not.a.kind")).isFalse();
    }

    @Test
    void recognizedKindMustPrunesAtQueryTime() {
        List<ResolveCandidate> hits = lucene.resolveSymbolCandidates("doGet", null, "java.method", null).candidates();
        assertThat(hits).allMatch(c -> "java.method".equals(c.kind()));
    }

    @Test
    void hasIndexFalseBeforeIndexing() {
        LuceneArtifactSearch empty = new LuceneArtifactSearch();
        assertThat(empty.hasIndex()).isFalse();
        assertThat(empty.resolveSymbolCandidates("doGet", null, null, null).candidates()).isEmpty();
        assertThat(empty.kindPresent("java.class")).isFalse();
        assertThat(empty.ownerFqnPresent("org.example.OpenCmsServlet")).isFalse();
    }

    @Test
    void kindPresentRejectsNullAndBlank() {
        assertThat(lucene.kindPresent(null)).isFalse();
        assertThat(lucene.kindPresent("  ")).isFalse();
    }

    @Test
    void ownerFqnPresentReflectsIndexedContainingType() {
        assertThat(lucene.ownerFqnPresent("org.example.OpenCmsServlet")).isTrue();
        assertThat(lucene.ownerFqnPresent("missing.Owner")).isFalse();
        assertThat(lucene.ownerFqnPresent(null)).isFalse();
        assertThat(lucene.ownerFqnPresent("  ")).isFalse();
    }

    @Test
    void resolveSymbolCandidatesRejectsBlankSimpleName() {
        assertThat(lucene.resolveSymbolCandidates("", null, null, null).candidates()).isEmpty();
        assertThat(lucene.resolveSymbolCandidates("  ", null, null, null).candidates()).isEmpty();
        assertThat(lucene.resolveSymbolCandidates(null, null, null, null).candidates()).isEmpty();
    }

    @Test
    void resolveCandidateCarriesStructuralAttributes() {
        List<ResolveCandidate> hits = lucene.resolveSymbolCandidates("doGet", null, null,
                "org.example.OpenCmsServlet").candidates();
        assertThat(hits.get(0).attrValues()).containsEntry("containingType",
                List.of("org.example.OpenCmsServlet"));
    }

    @Test
    void structuralSearchGuardsRejectNullPredicateAndNonPositiveMaxHits() {
        assertThat(lucene.structuralSearch(null, Set.of("java.class"), 10)).isEmpty();
        assertThat(lucene.structuralSearch(null, Set.of("java.class"), 0)).isEmpty();
    }

    private static Artifact artifact(String id, String kind, String name, String qn, Map<String, Object> fields) {
        Evidence evidence = new Evidence("p", "F.java", 1, 1, name, "x", Confidence.EXACT);
        return new Artifact(id, kind, "root", name, qn, "s", "t", "F.java:L1", fields, "p", "gen-1", List.of(evidence));
    }
}
