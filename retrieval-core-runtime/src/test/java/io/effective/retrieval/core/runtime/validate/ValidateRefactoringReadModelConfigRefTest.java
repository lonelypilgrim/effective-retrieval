package io.effective.retrieval.core.runtime.validate;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.runtime.validate.SeverityMatrix.Domains;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 151 T023 (O-B, FR-011) — configures (config.ref domain) → REVIEW findings under
 * includeInferred=true; dropped under includeInferred=false (NOT pushed to uncheckedDomains — the domain
 * stays evaluated); EXACT findings unaffected by the flag.
 */
class ValidateRefactoringReadModelConfigRefTest {

    private final ValidateRefactoringReadModel readModel = new ValidateRefactoringReadModel();

    /** class ← configures (INFERRED) + a bean config (EXACT, includeInferred-independent). */
    private static GraphSnapshot graph() {
        return ValidateRefactoringFixtures.builder()
                .add("java.class:org.x.Module", "java.class", "Module", "Module.java")
                .add("config.property:module_web_admin", "config.property", "module_web_admin", "config.properties")
                .add("spring.bean:moduleBean", "spring.bean", "moduleBean", "ctx.xml")
                .link("config.property:module_web_admin", "java.class:org.x.Module", "configures",
                        Confidence.INFERRED)
                .link("spring.bean:moduleBean", "java.class:org.x.Module", "configured_as", Confidence.EXACT)
                .build();
    }

    private List<Finding> configRef(boolean includeInferred) {
        return readModel.validate(graph(), "java.class:org.x.Module", ChangeType.RENAME, null, null, null,
                includeInferred).findings().stream().filter(f -> f.domain().equals(Domains.CONFIG_REF)).toList();
    }

    @Test
    void configRefIsReviewUnderIncludeInferredTrue() {
        List<Finding> findings = configRef(true);
        assertThat(findings).singleElement().satisfies(f -> {
            assertThat(f.severity()).isEqualTo(Severity.REVIEW);
            assertThat(f.confidence()).isEqualTo("INFERRED");
            assertThat(f.dependentId()).isEqualTo("config.property:module_web_admin");
        });
    }

    @Test
    void configRefIsDroppedUnderIncludeInferredFalseButNotPushedToUnchecked() {
        ValidationResult result = readModel.validate(graph(), "java.class:org.x.Module", ChangeType.RENAME,
                null, null, null, false);
        assertThat(result.findings()).extracting(Finding::domain).doesNotContain(Domains.CONFIG_REF);
        assertThat(result.uncheckedDomains()).doesNotContain(Domains.CONFIG_REF);
    }

    @Test
    void inferredSuppressedDomainsNeverAppearAsNotPresentInIndex() {
        // gate-4 #3 (general rule, FR-011): a domain that IS present in the index but is suppressed by
        // includeInferred=false MUST NOT leak into uncheckedDomains as a *.not-present-in-index placeholder.
        // No inferred domain (config.ref, java.caller, junit.caller) ever gets a not-present-in-index marker.
        ValidationResult suppressed = readModel.validate(graph(), "java.class:org.x.Module", ChangeType.RENAME,
                null, null, null, false);
        assertThat(suppressed.uncheckedDomains())
                .doesNotContain("config.ref.not-present-in-index",
                        "java.caller.not-present-in-index",
                        "junit.caller.not-present-in-index");
        // The present mybatis/struts presence-probe is itself flag-independent: an EXACT framework domain that
        // IS present is never marked not-present-in-index regardless of the inferred flag.
        GraphSnapshot withMybatis = ValidateRefactoringFixtures.builder()
                .add("java.class:org.x.UserMapper", "java.class", "UserMapper", "UserMapper.java")
                .add("mybatis.statement:org.x.UserMapper.findById", "mybatis.statement", "findById",
                        "UserMapper.xml")
                .link("java.class:org.x.UserMapper", "mybatis.statement:org.x.UserMapper.findById",
                        "class.implements_statement", Confidence.EXACT)
                .build();
        ValidationResult mybatisOff = readModel.validate(withMybatis, "java.class:org.x.UserMapper",
                ChangeType.DELETE, null, null, null, false);
        assertThat(mybatisOff.uncheckedDomains()).doesNotContain("mybatis.mapper.not-present-in-index");
    }

    @Test
    void exactBeanConfigFindingIsUnaffectedByTheInferredFlag() {
        List<Finding> withInferred = readModel.validate(graph(), "java.class:org.x.Module", ChangeType.RENAME,
                null, null, null, true).findings().stream()
                .filter(f -> f.domain().equals(Domains.SPRING_BEAN_CONFIG)).toList();
        List<Finding> withoutInferred = readModel.validate(graph(), "java.class:org.x.Module", ChangeType.RENAME,
                null, null, null, false).findings().stream()
                .filter(f -> f.domain().equals(Domains.SPRING_BEAN_CONFIG)).toList();
        assertThat(withInferred).extracting(Finding::dependentId).containsExactly("spring.bean:moduleBean");
        assertThat(withoutInferred).extracting(Finding::dependentId).containsExactly("spring.bean:moduleBean");
    }
}
