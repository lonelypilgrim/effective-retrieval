package io.effective.retrieval.core.runtime.validate;

import static io.effective.retrieval.core.runtime.validate.ValidateRefactoringTypeReferenceIdentityTest.typeReference;
import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.plugin.LinkFacetFields;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Feature 493 (T008, FR-005, R4): the two advisory tokens, asserted as the whole sorted {@code uncheckedDomains}
 * list. They ride only where the domain was evaluated (class and interface subjects, not a same-FQN move);
 * {@code not-present-in-index} follows the snapshot's {@code holdsLinkField(LinkFacetFields.SITES)}, not the subject.
 */
class ValidateRefactoringTypeReferenceHonestyTest {

    private static final List<String> TODAY = List.of("freemarker.template-refs", "java.field-references", "jsp",
            "mybatis.mapper.not-present-in-index", "reflection", "spring.default-bean-naming",
            "struts.action.not-present-in-index", "template.property-refs", "wiring.by-type-vs-by-name");
    private static final List<String> NESTED = List.of("freemarker.template-refs", "java.field-references",
            "java.type-reference.nested-types", "jsp", "mybatis.mapper.not-present-in-index", "reflection",
            "spring.default-bean-naming", "struts.action.not-present-in-index", "template.property-refs",
            "wiring.by-type-vs-by-name");
    private static final List<String> NESTED_AND_ABSENT = List.of("freemarker.template-refs",
            "java.field-references", "java.type-reference.nested-types", "java.type-reference.not-present-in-index",
            "jsp", "mybatis.mapper.not-present-in-index", "reflection", "spring.default-bean-naming",
            "struts.action.not-present-in-index", "template.property-refs", "wiring.by-type-vs-by-name");

    private final ValidateRefactoringReadModel readModel = new ValidateRefactoringReadModel();

    private static ValidateRefactoringFixtures.Builder subjects() {
        return ValidateRefactoringFixtures.builder()
                .add("java.class:p.T", "java.class", "T", "src/main/java/p/T.java")
                .add("java.class:p.Lonely", "java.class", "Lonely", "src/main/java/p/Lonely.java")
                .add("java.interface:p.I", "java.interface", "I", "src/main/java/p/I.java")
                .add("java.method:p.T#m()", "java.method", "m", "src/main/java/p/T.java")
                .add("spring.bean:b", "spring.bean", "b", "spring/applicationContext.xml")
                .add("java.class:q.A", "java.class", "A", "src/main/java/q/A.java");
    }

    private List<String> unchecked(GraphSnapshot g, String subject, ChangeType change, String newPath) {
        return readModel.validate(g, subject, change, null, null, newPath, true).uncheckedDomains();
    }

    @Test
    void anIndexHoldingTheLinkSaysOnlyNestedTypes() {
        GraphSnapshot g = subjects().rawLink(typeReference("java.class:q.A", "java.class:p.T", Confidence.EXACT,
                false)).buildNoUnboundedScan();
        assertThat(g.holdsLinkField(LinkFacetFields.SITES)).isTrue();
        assertThat(unchecked(g, "java.class:p.T", ChangeType.RENAME, null)).isEqualTo(NESTED);
        // A subject with no dependent of its own still reads held type-reference links: presence is the index's.
        assertThat(unchecked(g, "java.class:p.Lonely", ChangeType.DELETE, null)).isEqualTo(NESTED);
        assertThat(unchecked(g, "java.interface:p.I", ChangeType.DELETE, null)).isEqualTo(NESTED);
        assertThat(unchecked(g, "java.class:p.T", ChangeType.MOVE, "r.T")).isEqualTo(NESTED);
        assertThat(unchecked(g, "java.class:p.T", ChangeType.MOVE, null)).isEqualTo(NESTED);
    }

    @Test
    void anIndexWithoutTheLinkSaysItIsNotPresent() {
        GraphSnapshot g = subjects().link("java.class:q.A", "java.class:p.T", "extends", Confidence.EXACT)
                .buildNoUnboundedScan();
        assertThat(g.holdsLinkField(LinkFacetFields.SITES)).isFalse();
        assertThat(unchecked(g, "java.class:p.T", ChangeType.RENAME, null)).isEqualTo(NESTED_AND_ABSENT);
        assertThat(unchecked(g, "java.interface:p.I", ChangeType.DELETE, null)).isEqualTo(NESTED_AND_ABSENT);
        // The extends finding is still served on an index without type-reference links (no sites facet).
        assertThat(readModel.validate(g, "java.class:p.T", ChangeType.RENAME, null, null, null, true).findings())
                .extracting(Finding::dependentId).containsExactly("java.class:q.A");
    }

    @Test
    void subjectsThatDoNotEvaluateTheDomainKeepTodaysList() {
        for (boolean held : List.of(true, false)) {
            ValidateRefactoringFixtures.Builder b = subjects();
            if (held) {
                b.rawLink(typeReference("java.class:q.A", "java.class:p.T", Confidence.EXACT, false));
            }
            GraphSnapshot g = b.buildNoUnboundedScan();
            assertThat(unchecked(g, "java.method:p.T#m()", ChangeType.RENAME, null)).as("held=" + held)
                    .isEqualTo(TODAY);
            assertThat(unchecked(g, "spring.bean:b", ChangeType.DELETE, null)).as("held=" + held).isEqualTo(TODAY);
            assertThat(unchecked(g, "java.class:p.T", ChangeType.MOVE, "p.T")).as("held=" + held).isEqualTo(TODAY);
        }
    }
}
