package io.effective.retrieval.core.runtime.validate;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.runtime.validate.SeverityMatrix.Domains;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 151 (FR-013) — the {@code spring.bean} subject dispatch: incoming {@code injects} (multiple
 * injectors), the outgoing {@code configured_as} backing class, and the incoming {@code bean.backs_action}
 * Struts action. Pins the rename (injects=B / backing-config=R) vs delete (injects=B / backing-config=B)
 * split and that the backing class surfaces as a bean-config dependent (not silently dropped).
 */
class ValidateRefactoringReadModelBeanSubjectTest {

    private final ValidateRefactoringReadModel readModel = new ValidateRefactoringReadModel();

    private static GraphSnapshot graph() {
        return ValidateRefactoringFixtures.builder()
                .add("spring.bean:orderService", "spring.bean", "orderService", "ctx.xml")
                .add("java.class:org.x.OrderServiceImpl", "java.class", "OrderServiceImpl", "OSI.java")
                .add("spring.bean:webController", "spring.bean", "webController", "ctx.xml")
                .add("spring.bean:reportJob", "spring.bean", "reportJob", "ctx.xml")
                .add("struts.action:/order", "struts.action", "/order", "struts.xml")
                // backing class (outgoing configured_as: bean -> class)
                .link("spring.bean:orderService", "java.class:org.x.OrderServiceImpl", "configured_as",
                        Confidence.EXACT)
                // two injectors (incoming injects)
                .link("spring.bean:webController", "spring.bean:orderService", "injects", Confidence.EXACT)
                .link("spring.bean:reportJob", "spring.bean:orderService", "injects", Confidence.EXACT)
                // struts action backed by the bean (incoming bean.backs_action)
                .link("struts.action:/order", "spring.bean:orderService", "bean.backs_action", Confidence.EXACT)
                .build();
    }

    private List<Finding> domain(ChangeType change, String domain) {
        return readModel.validate(graph(), "spring.bean:orderService", change, "newId", null, null, true)
                .findings().stream().filter(f -> f.domain().equals(domain)).toList();
    }

    @Test
    void beanRenameInjectsAreBreakingBackingConfigIsReview() {
        List<Finding> injects = domain(ChangeType.RENAME, Domains.SPRING_INJECTION);
        assertThat(injects).extracting(Finding::dependentId)
                .containsExactly("spring.bean:reportJob", "spring.bean:webController");
        assertThat(injects).allSatisfy(f -> assertThat(f.severity()).isEqualTo(Severity.BREAKING));

        List<Finding> backing = domain(ChangeType.RENAME, Domains.SPRING_BEAN_CONFIG);
        assertThat(backing).singleElement().satisfies(f -> {
            assertThat(f.dependentId()).isEqualTo("java.class:org.x.OrderServiceImpl");
            assertThat(f.severity()).isEqualTo(Severity.REVIEW);
        });
    }

    @Test
    void beanDeleteInjectsAndBackingConfigAreBothBreaking() {
        assertThat(domain(ChangeType.DELETE, Domains.SPRING_INJECTION))
                .allSatisfy(f -> assertThat(f.severity()).isEqualTo(Severity.BREAKING));
        assertThat(domain(ChangeType.DELETE, Domains.SPRING_BEAN_CONFIG))
                .singleElement().satisfies(f -> assertThat(f.severity()).isEqualTo(Severity.BREAKING));
    }

    @Test
    void strutsBacksActionSurfacesAsBreakingAndRemovesTheNotPresentAdvisory() {
        ValidationResult result = readModel.validate(graph(), "spring.bean:orderService", ChangeType.DELETE,
                null, null, null, true);
        List<Finding> struts = result.findings().stream()
                .filter(f -> f.domain().equals(Domains.STRUTS_ACTION)).toList();
        assertThat(struts).singleElement().satisfies(f -> {
            assertThat(f.severity()).isEqualTo(Severity.BREAKING);
            assertThat(f.dependentId()).isEqualTo("struts.action:/order");
        });
        assertThat(result.uncheckedDomains()).doesNotContain("struts.action.not-present-in-index");
        // mybatis remains *.not-present-in-index; freemarker is always advisory (freemarker.template-refs).
        assertThat(result.uncheckedDomains()).contains("mybatis.mapper.not-present-in-index",
                "freemarker.template-refs");
    }

    @Test
    void beanSubjectDoesNotEmitWebOrCallerDomains() {
        ValidationResult result = readModel.validate(graph(), "spring.bean:orderService", ChangeType.DELETE,
                null, null, null, true);
        assertThat(result.findings()).extracting(Finding::domain)
                .doesNotContain(Domains.WEB_SERVLET, Domains.JAVA_CALLER, Domains.JUNIT_CALLER,
                        Domains.LIQUIBASE);
    }
}
