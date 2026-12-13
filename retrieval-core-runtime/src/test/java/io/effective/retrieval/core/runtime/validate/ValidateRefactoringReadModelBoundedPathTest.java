package io.effective.retrieval.core.runtime.validate;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.plugin.LinkFacetFields;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.tuple;

/**
 * Feature 151 T014 (TQ item 8, O2 audit) — the read model uses ONLY artifact/linksTo/linksFrom/exists; a
 * throwing {@code linksUnboundedScan} double fails if the read path touches the unbounded scan.
 */
class ValidateRefactoringReadModelBoundedPathTest {

    private final ValidateRefactoringReadModel readModel = new ValidateRefactoringReadModel();

    private static GraphSnapshot graph() {
        return ValidateRefactoringFixtures.builder()
                .add("java.class:org.x.Svc", "java.class", "Svc", "Svc.java")
                .add("spring.bean:svc", "spring.bean", "svc", "ctx.xml")
                .add("spring.bean:other", "spring.bean", "other", "ctx.xml")
                .add("db.table:T", "db.table", "T", "schema.xml")
                .add("jpa.entity:org.x.E", "jpa.entity", "E", "E.java")
                .link("spring.bean:svc", "java.class:org.x.Svc", "configured_as", Confidence.EXACT)
                .link("spring.bean:other", "spring.bean:svc", "injects", Confidence.EXACT)
                .link("jpa.entity:org.x.E", "db.table:T", "maps_to", Confidence.EXACT)
                .buildNoUnboundedScan();
    }

    @Test
    void everySubjectKindAvoidsUnboundedScan() {
        GraphSnapshot g = graph();
        assertThatCode(() -> {
            readModel.validate(g, "java.class:org.x.Svc", ChangeType.RENAME, null, null, null, true);
            readModel.validate(g, "spring.bean:svc", ChangeType.DELETE, null, null, null, true);
            readModel.validate(g, "db.table:T", ChangeType.DELETE, null, null, null, true);
            readModel.validate(g, "jpa.entity:org.x.E", ChangeType.RENAME, null, null, null, true);
        }).doesNotThrowAnyException();
    }

    @Test
    void readModelStillReturnsFindingsThroughTheBoundedDouble() {
        GraphSnapshot g = graph();
        // DISTINCT from the sibling everySubjectKindAvoidsUnboundedScan no-throw guard: this pins the exact
        // findings that survive the bounded double. Deleting spring.bean:svc breaks both its incoming
        // injects dependent (spring.bean:other) and its outgoing configured_as backing class
        // (java.class:org.x.Svc); both are BREAKING and sort by dependentId ASC (severity/confidence tie).
        assertThat(readModel.validate(g, "spring.bean:svc", ChangeType.DELETE, null, null, null, true)
                .findings())
                .extracting(Finding::dependentId, Finding::domain, Finding::severity)
                .containsExactly(
                        tuple("java.class:org.x.Svc", "spring.bean-config", Severity.BREAKING),
                        tuple("spring.bean:other", "spring.injection", Severity.BREAKING));
    }

    /** Feature 493 (research R1, R12): the bounded double passes link-field presence through to its delegate. */
    @Test
    void theBoundedDoubleDelegatesLinkFieldPresence() {
        GraphSnapshot plain = graph();
        assertThat(plain.holdsLinkField(LinkFacetFields.SITES)).isFalse();
        GraphSnapshot withFacet = ValidateRefactoringFixtures.builder()
                .add("java.class:org.x.Svc", "java.class", "Svc", "Svc.java")
                .add("java.class:org.x.Dep", "java.class", "Dep", "Dep.java")
                .rawLink(ValidateRefactoringTypeReferenceIdentityTest.typeReference("java.class:org.x.Dep",
                        "java.class:org.x.Svc", Confidence.EXACT, false))
                .buildNoUnboundedScan();
        assertThat(withFacet.holdsLinkField(LinkFacetFields.SITES)).isTrue();
        assertThat(withFacet.holdsLinkField(LinkFacetFields.MEMBERS)).isTrue();
        assertThat(withFacet.holdsLinkField("absent")).isFalse();
    }
}
