package io.effective.retrieval.index.lucene;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.structural.Cardinality;
import io.effective.retrieval.core.api.model.structural.MatchStyle;
import io.effective.retrieval.core.api.model.structural.StructuralAttribute;
import io.effective.retrieval.core.api.model.structural.StructuralPredicate;
import io.effective.retrieval.core.api.model.structural.StructuralPredicate.And;
import io.effective.retrieval.core.api.model.structural.StructuralPredicate.Leaf;
import io.effective.retrieval.core.api.model.structural.StructuralPredicate.Or;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Feature 272 — composite ({@code And}/{@code Or}/kind-glob) predicate EXECUTION against a real
 * {@link LuceneArtifactSearch} in-memory index, distinct from {@code StructuralIndexSmokeTest} (single
 * leaf only) and the pure-compiler suites (query SHAPE only). Pins the actual matched id set for: an AND
 * narrowing two leaves to one row, an OR unioning across kinds, a kind-glob disjunction matching every
 * java.* row, an any-match MULTI parameterTypes hit, and the stored {@code attrValues} carried back on
 * the hit for the service's disclosure.
 */
class StructuralCompositeSearchTest {

    private static final Set<String> KINDS = Set.of("java.class", "java.method", "config.property");

    private static final Map<String, List<StructuralAttribute>> PROJECTION = Map.of(
            "java.class", List.of(
                    new StructuralAttribute("java.class", "name", Cardinality.SINGLE, MatchStyle.GLOB, Confidence.EXACT)),
            "java.method", List.of(
                    new StructuralAttribute("java.method", "containingType", Cardinality.SINGLE, MatchStyle.GLOB, Confidence.EXACT),
                    new StructuralAttribute("java.method", "parameterTypes", Cardinality.MULTI, MatchStyle.GLOB, Confidence.EXACT)),
            "config.property", List.of(
                    new StructuralAttribute("config.property", "key", Cardinality.SINGLE, MatchStyle.GLOB, Confidence.EXACT)));

    private LuceneArtifactSearch lucene;

    private static Artifact artifact(String id, String kind, String name, String qn, Map<String, Object> fields) {
        Evidence evidence = new Evidence("p", "F.java", 1, 1, name, "x", Confidence.EXACT);
        return new Artifact(id, kind, "root", name, qn, "s", "t", "F.java:L1", fields, "p", "gen-1", List.of(evidence));
    }

    @BeforeEach
    void setUp() {
        lucene = new LuceneArtifactSearch();
        lucene.setStructuralAttributeProjection(PROJECTION);
        Map<String, Object> saveFields = new LinkedHashMap<>();
        saveFields.put("containingType", "org.acme.PatientService");
        saveFields.put("parameterTypes", List.of("org.acme.Patient", "java.lang.String"));
        Map<String, Object> deleteFields = new LinkedHashMap<>();
        deleteFields.put("containingType", "org.acme.PatientService");
        deleteFields.put("parameterTypes", List.of("java.lang.String"));
        lucene.index(List.of(
                artifact("java.class:org.acme.PatientService", "java.class", "PatientService", "org.acme.PatientService", Map.of()),
                artifact("java.method:org.acme.PatientService#save", "java.method", "save", "org.acme.PatientService#save", saveFields),
                artifact("java.method:org.acme.PatientService#delete", "java.method", "delete", "org.acme.PatientService#delete", deleteFields),
                artifact("config.property:app.url", "config.property", "app.url", "app.url",
                        Map.of("key", "app.url"))), "gen-1");
    }

    private List<String> hitIds(StructuralPredicate predicate) {
        return lucene.structuralSearch(predicate, KINDS, 100).stream()
                .map(StructuralHit::id).sorted().toList();
    }

    @Test
    void andNarrowsTwoLeavesToTheRowsSatisfyingBoth() {
        // kind=java.method AND parameterTypes=org.acme.Patient -> only save (delete has no Patient param).
        assertThat(hitIds(new And(List.of(
                new Leaf("kind", "java.method"), new Leaf("parameterTypes", "org.acme.Patient")))))
                .containsExactly("java.method:org.acme.PatientService#save");
    }

    @Test
    void anyMatchMultiParameterTypesHitsEveryRowWithAStringParam() {
        // Both methods carry a java.lang.String parameter (any-match on MULTI).
        assertThat(hitIds(new And(List.of(
                new Leaf("kind", "java.method"), new Leaf("parameterTypes", "java.lang.String")))))
                .containsExactly("java.method:org.acme.PatientService#delete",
                        "java.method:org.acme.PatientService#save");
    }

    @Test
    void orUnionsMatchesAcrossDifferentKinds() {
        // OR( AND(kind=java.class, name=PatientService), AND(kind=config.property, key=app.*) ).
        assertThat(hitIds(new Or(List.of(
                new And(List.of(new Leaf("kind", "java.class"), new Leaf("name", "PatientService"))),
                new And(List.of(new Leaf("kind", "config.property"), new Leaf("key", "app.*")))))))
                .containsExactly("config.property:app.url", "java.class:org.acme.PatientService");
    }

    @Test
    void kindGlobDisjunctionMatchesEveryJavaKindRowButNotConfig() {
        // kind=java.* expands to {java.class, java.method}; matches the 3 java rows, not the config one.
        assertThat(hitIds(new Leaf("kind", "java.*")))
                .containsExactly(
                        "java.class:org.acme.PatientService",
                        "java.method:org.acme.PatientService#delete",
                        "java.method:org.acme.PatientService#save");
    }

    @Test
    void kindGlobMatchingNoRegisteredKindReturnsNoHits() {
        assertThat(hitIds(new Leaf("kind", "ruby.*"))).isEmpty();
    }

    @Test
    void hitCarriesBackTheStoredAttrValuesForDisclosure() {
        List<StructuralHit> hits = lucene.structuralSearch(new And(List.of(
                new Leaf("kind", "java.method"), new Leaf("containingType", "org.acme.PatientService"),
                new Leaf("parameterTypes", "org.acme.Patient"))), KINDS, 100);
        assertThat(hits).hasSize(1);
        StructuralHit hit = hits.get(0);
        assertThat(hit.kind()).isEqualTo("java.method");
        // The MULTI parameterTypes values come back in indexed order; the SINGLE containingType as one.
        assertThat(hit.attrValues().get("parameterTypes"))
                .containsExactly("org.acme.Patient", "java.lang.String");
        assertThat(hit.attrValues().get("containingType")).containsExactly("org.acme.PatientService");
    }
}
