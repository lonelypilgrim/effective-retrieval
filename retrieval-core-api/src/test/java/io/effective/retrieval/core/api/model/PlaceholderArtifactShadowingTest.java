package io.effective.retrieval.core.api.model;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * Feature 348 — the placeholder-shadowing rule.
 *
 * <p>The rule exists because feature 163's bounded-relink oracle failed and was right to: an
 * artifact whose existence depends on a GLOBAL absence cannot be produced by a per-file-safe pass.
 * Moving that question here — one pass over the whole union, asked once — is what lets a producer
 * mint from one compilation unit and still have the incremental and full paths agree.
 *
 * <p>Every case below is about qualified names and source presence. The rule names no artifact kind,
 * which is what keeps it in the model rather than in some producer's private logic.
 */
class PlaceholderArtifactShadowingTest {

    private static Artifact artifact(String id, String qualifiedName, String sourceLocation) {
        return artifact(id, qualifiedName, sourceLocation, "p");
    }

    private static Artifact artifact(String id, String qualifiedName, String sourceLocation,
            String producer) {
        return new Artifact(id, id.substring(0, id.indexOf(':')), "root",
                qualifiedName == null ? "n" : qualifiedName, qualifiedName, "s", "", sourceLocation,
                Map.of(), producer, "g",
                List.of(new Evidence("p", "src/main/java/X.java", 1, 1, "", "r",
                        Confidence.EXACT, EvidencePrecision.FILE_LEVEL)));
    }

    private static Artifact placeholder(String qualifiedName) {
        return artifact("external.type:" + qualifiedName, qualifiedName, null);
    }

    private static Artifact declared(String qualifiedName) {
        return artifact("real.type:" + qualifiedName, qualifiedName, "src/main/java/X.java");
    }

    @Test
    void aPlaceholderLosesToARealDeclarationOfTheSameQualifiedName() {
        List<Artifact> union = List.of(placeholder("p.q.Ext"), declared("p.q.Ext"));

        assertThat(PlaceholderArtifactShadowing.dropShadowedPlaceholders(union))
                .extracting(Artifact::id).containsExactly("real.type:p.q.Ext");
    }

    @Test
    void aPlaceholderWithNoRealCounterpartSurvives() {
        List<Artifact> union = List.of(placeholder("p.q.Ext"), declared("p.q.Other"));

        assertThat(PlaceholderArtifactShadowing.dropShadowedPlaceholders(union))
                .extracting(Artifact::id)
                .containsExactly("external.type:p.q.Ext", "real.type:p.q.Other");
    }

    @Test
    void aPlaceholderNESTEDInsideARealDeclarationLosesToIt() {
        // p.q.Outer.Inner cannot be outside the repository if p.q.Outer is declared here, whether or
        // not the member itself was ever indexed.
        List<Artifact> union = List.of(placeholder("p.q.Outer.Inner"), declared("p.q.Outer"));

        assertThat(PlaceholderArtifactShadowing.dropShadowedPlaceholders(union))
                .extracting(Artifact::id).containsExactly("real.type:p.q.Outer");
    }

    @Test
    void aSharedPREFIXThatIsNotAWholeSegmentBoundaryDoesNotShadow() {
        // `p.q.Outerly` starts with the characters of `p.q.Outer` and is a different type.
        List<Artifact> union = List.of(placeholder("p.q.Outerly.Inner"), declared("p.q.Outer"));

        assertThat(PlaceholderArtifactShadowing.dropShadowedPlaceholders(union))
                .extracting(Artifact::id)
                .containsExactly("external.type:p.q.Outerly.Inner", "real.type:p.q.Outer");
    }

    @Test
    void twoPlaceholdersOfTheSameNameBothGoWhenTheNameIsDeclared() {
        List<Artifact> union = List.of(placeholder("p.q.Ext"),
                artifact("other.type:p.q.Ext", "p.q.Ext", null), declared("p.q.Ext"));

        assertThat(PlaceholderArtifactShadowing.dropShadowedPlaceholders(union))
                .extracting(Artifact::id).containsExactly("real.type:p.q.Ext");
    }

    @Test
    void aSourceBEARINGArtifactIsNeverDroppedEvenWhenItsNameIsDuplicated() {
        // The rule is one-directional on purpose: it removes placeholders, never declarations. A
        // duplicate among declarations is the id-dedup's business and has its own diagnostic.
        List<Artifact> union = List.of(declared("p.q.Ext"),
                artifact("real.other:p.q.Ext", "p.q.Ext", "src/main/java/Y.java"));

        assertThat(PlaceholderArtifactShadowing.dropShadowedPlaceholders(union)).hasSize(2);
    }

    @Test
    void aUnionWithNoPlaceholdersIsReturnedUNCHANGEDSoTheCommonCaseAllocatesNothing() {
        List<Artifact> union = List.of(declared("p.q.Ext"), declared("p.q.Other"));

        assertThat(PlaceholderArtifactShadowing.dropShadowedPlaceholders(union)).isSameAs(union);
    }

    @Test
    void aNullOrEmptyUnionIsHandledWithoutThrowing() {
        assertThat(PlaceholderArtifactShadowing.dropShadowedPlaceholders(null)).isEmpty();
        assertThat(PlaceholderArtifactShadowing.dropShadowedPlaceholders(List.of())).isEmpty();
    }

    @Test
    void declaredNamesCollectsOnlySourceBearingQualifiedNamesKeyedByProducer() {
        Map<String, Set<String>> names = PlaceholderArtifactShadowing.declaredNames(
                List.of(declared("p.q.Ext"), placeholder("p.q.Ghost"),
                        artifact("other.kind:p.q.Elsewhere", "p.q.Elsewhere", "f.xml", "other")));

        assertThat(names).containsOnlyKeys("p", "other");
        assertThat(names.get("p")).containsExactly("p.q.Ext");
        assertThat(names.get("other")).containsExactly("p.q.Elsewhere");
    }

    @Test
    void isShadowedIsThePredicateTheProducersShareSoTheyCannotDriftFromTheFilter() {
        Map<String, Set<String>> declaredNames = Map.of("p", Set.of("p.q.Outer"));

        assertThat(PlaceholderArtifactShadowing.isShadowed(placeholder("p.q.Outer.Inner"), declaredNames))
                .isTrue();
        assertThat(PlaceholderArtifactShadowing.isShadowed(placeholder("p.q.Elsewhere"), declaredNames))
                .isFalse();
        assertThat(PlaceholderArtifactShadowing.isShadowed(declared("p.q.Outer"), declaredNames))
                .describedAs("a declaration is never shadowed, whatever the name set says")
                .isFalse();
    }

    /**
     * The conjunct that a real corpus paid for. On CXF a {@code spring.bean} declared in XML carries
     * the qualified name {@code javax.xml.namespace.QName} — it REFERENCES that class, it does not
     * declare it — and without the same-producer restriction it removed the boundary record for the
     * most-referenced external type in the whole corpus: 694 edges, silently, while the producing
     * plugin's own census still reported it.
     */
    @Test
    void aDeclarationFromANOTHERProducerNeverShadowsAPlaceholder() {
        List<Artifact> union = List.of(
                artifact("external.type:javax.xml.namespace.QName", "javax.xml.namespace.QName",
                        null, "java-source"),
                artifact("spring.bean:bstQName", "javax.xml.namespace.QName", "beans.xml",
                        "spring-beans"));

        assertThat(PlaceholderArtifactShadowing.dropShadowedPlaceholders(union))
                .extracting(Artifact::id)
                .containsExactly("external.type:javax.xml.namespace.QName", "spring.bean:bstQName");
    }

    @Test
    void aPrefixFromANOTHERProducerNeverShadowsAPlaceholderEither() {
        List<Artifact> union = List.of(
                artifact("external.type:javax.xml.namespace.QName", "javax.xml.namespace.QName",
                        null, "java-source"),
                artifact("config.property:javax.xml", "javax.xml", "app.properties", "properties"));

        assertThat(PlaceholderArtifactShadowing.dropShadowedPlaceholders(union))
                .extracting(Artifact::id).contains("external.type:javax.xml.namespace.QName");
    }
}
