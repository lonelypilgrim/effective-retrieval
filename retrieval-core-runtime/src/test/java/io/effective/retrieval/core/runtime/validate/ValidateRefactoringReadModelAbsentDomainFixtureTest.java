package io.effective.retrieval.core.runtime.validate;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.runtime.validate.SeverityMatrix.Domains;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 151 T024 (TQ item 7 + O-A, I4) — per-plugin/endpoint graph fixtures for MyBatis
 * (class.implements_statement), Struts (bean.backs_action), and spring.endpoint (corpus too thin at 1 link).
 * Each produces a finding at the ACTUAL extractor confidence; a corpus where the domain is absent surfaces it
 * as {@code *.not-present-in-index}, never a finding.
 *
 * <p>FreeMarker is NOT in this set: the graph carries no template→class edge, so FreeMarker is an
 * always-advisory {@code freemarker.template-refs} uncheckedDomain, never a finding (151 gate-4 #1).
 */
class ValidateRefactoringReadModelAbsentDomainFixtureTest {

    private final ValidateRefactoringReadModel readModel = new ValidateRefactoringReadModel();

    @Test
    void mybatisClassImplementsStatementProducesBreakingFindingAtExactConfidence() {
        GraphSnapshot g = ValidateRefactoringFixtures.builder()
                .add("java.class:org.x.UserMapper", "java.class", "UserMapper", "UserMapper.java")
                .add("mybatis.statement:org.x.UserMapper.findById", "mybatis.statement", "findById",
                        "UserMapper.xml")
                .link("java.class:org.x.UserMapper", "mybatis.statement:org.x.UserMapper.findById",
                        "class.implements_statement", Confidence.EXACT)
                .build();
        ValidationResult result = readModel.validate(g, "java.class:org.x.UserMapper", ChangeType.DELETE,
                null, null, null, true);
        List<Finding> mybatis = result.findings().stream()
                .filter(f -> f.domain().equals(Domains.MYBATIS_MAPPER)).toList();
        assertThat(mybatis).singleElement().satisfies(f -> {
            assertThat(f.severity()).isEqualTo(Severity.BREAKING);
            assertThat(f.confidence()).isEqualTo("EXACT");
            assertThat(f.dependentId()).isEqualTo("mybatis.statement:org.x.UserMapper.findById");
        });
        assertThat(result.uncheckedDomains()).doesNotContain("mybatis.mapper.not-present-in-index");
    }

    @Test
    void strutsBeanBacksActionProducesBreakingFinding() {
        GraphSnapshot g = ValidateRefactoringFixtures.builder()
                .add("spring.bean:loginAction", "spring.bean", "loginAction", "ctx.xml")
                .add("struts.action:/login", "struts.action", "/login", "struts.xml")
                .link("struts.action:/login", "spring.bean:loginAction", "bean.backs_action", Confidence.EXACT)
                .build();
        ValidationResult result = readModel.validate(g, "spring.bean:loginAction", ChangeType.DELETE,
                null, null, null, true);
        List<Finding> struts = result.findings().stream()
                .filter(f -> f.domain().equals(Domains.STRUTS_ACTION)).toList();
        assertThat(struts).singleElement().satisfies(f -> {
            assertThat(f.severity()).isEqualTo(Severity.BREAKING);
            assertThat(f.dependentId()).isEqualTo("struts.action:/login");
        });
        assertThat(result.uncheckedDomains()).doesNotContain("struts.action.not-present-in-index");
    }

    @Test
    void freemarkerIsAlwaysAdvisoryNeverAFindingOnAJavaClassSubject() {
        // The graph carries NO template→class edge (renders_template is action→template; template.referenced_by
        // is template→action). A renders_template link pointing AT a java.class is a shape no real extractor
        // emits; the read model never projects it as a finding and always reports freemarker.template-refs as
        // an advisory uncheckedDomain (151 gate-4 #1).
        GraphSnapshot g = ValidateRefactoringFixtures.builder()
                .add("java.class:org.x.View", "java.class", "View", "View.java")
                .build();
        ValidationResult result = readModel.validate(g, "java.class:org.x.View", ChangeType.RENAME,
                null, null, null, true);
        assertThat(result.findings()).extracting(Finding::domain).doesNotContain("freemarker");
        assertThat(result.uncheckedDomains()).contains("freemarker.template-refs");
    }

    @Test
    void springEndpointFixtureProducesBreakingFinding() {
        GraphSnapshot g = ValidateRefactoringFixtures.builder()
                .add("java.method:org.x.Controller#hello()", "java.method", "hello", "Controller.java")
                .add("spring.endpoint:org.x.Controller#hello()", "spring.endpoint", "hello", "Controller.java")
                .link("spring.endpoint:org.x.Controller#hello()", "java.method:org.x.Controller#hello()",
                        "spring.endpoint.handled_by", Confidence.EXACT)
                .build();
        List<Finding> endpoints = readModel.validate(g, "java.method:org.x.Controller#hello()",
                        ChangeType.SIGNATURE_CHANGE, null, null, null, true).findings().stream()
                .filter(f -> f.domain().equals(Domains.SPRING_ENDPOINT)).toList();
        assertThat(endpoints).singleElement().satisfies(f -> {
            assertThat(f.severity()).isEqualTo(Severity.BREAKING);
            assertThat(f.confidence()).isEqualTo("EXACT");
        });
    }

    @Test
    void absentDomainsAreAdvisoryNotPresentInIndexWhenNoEdges() {
        GraphSnapshot g = ValidateRefactoringFixtures.builder()
                .add("java.class:org.x.Plain", "java.class", "Plain", "Plain.java").build();
        ValidationResult result = readModel.validate(g, "java.class:org.x.Plain", ChangeType.DELETE,
                null, null, null, true);
        assertThat(result.uncheckedDomains()).contains("mybatis.mapper.not-present-in-index",
                "struts.action.not-present-in-index", "freemarker.template-refs");
        assertThat(result.findings()).extracting(Finding::domain)
                .doesNotContain(Domains.MYBATIS_MAPPER, Domains.STRUTS_ACTION, "freemarker");
    }
}
