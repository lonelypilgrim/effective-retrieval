package io.effective.retrieval.core.runtime.validate;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.runtime.validate.SeverityMatrix.Domains;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 151 T016 (TQ item 12, I-A) — {@code spring.bean:<id>} rename → injects findings BREAKING (bean-id
 * contract); {@code java.class:<fqcn>} rename reaching the SAME beans via configured_as → injects findings
 * REVIEW (by-type-wiring note). Same dependents, different band.
 */
class ValidateRefactoringReadModelBeanVsClassRenameTest {

    private final ValidateRefactoringReadModel readModel = new ValidateRefactoringReadModel();

    /** class ← bean conceptService ← {allergyProperties, serviceContext} injectors. */
    private static GraphSnapshot graph() {
        return ValidateRefactoringFixtures.builder()
                .add("java.class:org.x.ConceptServiceImpl", "java.class", "ConceptServiceImpl", "X.java")
                .add("spring.bean:conceptService", "spring.bean", "conceptService", "ctx.xml")
                .add("spring.bean:allergyProperties", "spring.bean", "allergyProperties", "ctx.xml")
                .add("spring.bean:serviceContext", "spring.bean", "serviceContext", "ctx.xml")
                .link("spring.bean:conceptService", "java.class:org.x.ConceptServiceImpl", "configured_as",
                        Confidence.EXACT)
                .link("spring.bean:allergyProperties", "spring.bean:conceptService", "injects", Confidence.EXACT)
                .link("spring.bean:serviceContext", "spring.bean:conceptService", "injects", Confidence.EXACT)
                .build();
    }

    private List<Finding> injection(String subjectId) {
        return readModel.validate(graph(), subjectId, ChangeType.RENAME, "NewName", null, null, true)
                .findings().stream().filter(f -> f.domain().equals(Domains.SPRING_INJECTION)).toList();
    }

    @Test
    void beanIdRenameInjectsAreBreaking() {
        List<Finding> injection = injection("spring.bean:conceptService");
        assertThat(injection).extracting(Finding::dependentId)
                .containsExactly("spring.bean:allergyProperties", "spring.bean:serviceContext");
        assertThat(injection).allSatisfy(f -> assertThat(f.severity()).isEqualTo(Severity.BREAKING));
    }

    @Test
    void classRenameInjectsAreReviewForTheSameDependents() {
        List<Finding> injection = injection("java.class:org.x.ConceptServiceImpl");
        assertThat(injection).extracting(Finding::dependentId)
                .containsExactly("spring.bean:allergyProperties", "spring.bean:serviceContext");
        assertThat(injection).allSatisfy(f -> assertThat(f.severity()).isEqualTo(Severity.REVIEW));
    }

    @Test
    void sameDependentsDifferentBandIsTheGate2Split() {
        List<String> beanDeps = injection("spring.bean:conceptService").stream()
                .map(Finding::dependentId).toList();
        List<String> classDeps = injection("java.class:org.x.ConceptServiceImpl").stream()
                .map(Finding::dependentId).toList();
        assertThat(beanDeps).isEqualTo(classDeps);
    }
}
