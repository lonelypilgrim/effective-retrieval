package io.effective.retrieval.core.runtime.validate;

import io.effective.retrieval.core.runtime.validate.SeverityMatrix.Domains;
import java.util.Optional;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 151 T005 (TQ item 1) — every FR-006 cell returns the exact {@link Severity} or
 * {@link Optional#empty()} ({@code —}). Pins the gate-2 decision cells: class rename injection=REVIEW vs
 * delete=BREAKING; spring.bean rename injects=BREAKING / backing-config=REVIEW; jpa.entity rename
 * maps_to=REVIEW / delete=BREAKING; db.table rename&delete maps_to+liquibase=BREAKING; method
 * rename==signature-change==delete set; same-FQN move routed as rename row.
 */
class SeverityMatrixTest {

    private static Optional<Severity> cell(String kind, ChangeType change, String domain) {
        return SeverityMatrix.severity(kind, change, domain);
    }

    // ===== java.class =====

    @Test
    void classRenameInjectionBeanConfigConfigRefAreReviewByTypeWiringAmbiguity() {
        assertThat(cell(SeverityMatrix.KIND_CLASS, ChangeType.RENAME, Domains.SPRING_INJECTION))
                .contains(Severity.REVIEW);
        assertThat(cell(SeverityMatrix.KIND_CLASS, ChangeType.RENAME, Domains.SPRING_BEAN_CONFIG))
                .contains(Severity.REVIEW);
        assertThat(cell(SeverityMatrix.KIND_CLASS, ChangeType.RENAME, Domains.CONFIG_REF))
                .contains(Severity.REVIEW);
    }

    @Test
    void classDeleteInjectionBeanConfigAreBreakingButConfigRefStaysReview() {
        assertThat(cell(SeverityMatrix.KIND_CLASS, ChangeType.DELETE, Domains.SPRING_INJECTION))
                .contains(Severity.BREAKING);
        assertThat(cell(SeverityMatrix.KIND_CLASS, ChangeType.DELETE, Domains.SPRING_BEAN_CONFIG))
                .contains(Severity.BREAKING);
        // config.ref (configures) is INFERRED → REVIEW for BOTH rename and delete (never auto-BREAKING).
        assertThat(cell(SeverityMatrix.KIND_CLASS, ChangeType.DELETE, Domains.CONFIG_REF))
                .contains(Severity.REVIEW);
    }

    @Test
    void classWebEndpointMapsToAreBreakingOnRenameAndDelete() {
        for (ChangeType c : new ChangeType[] {ChangeType.RENAME, ChangeType.DELETE}) {
            assertThat(cell(SeverityMatrix.KIND_CLASS, c, Domains.WEB_SERVLET)).contains(Severity.BREAKING);
            assertThat(cell(SeverityMatrix.KIND_CLASS, c, Domains.SPRING_ENDPOINT)).contains(Severity.BREAKING);
            assertThat(cell(SeverityMatrix.KIND_CLASS, c, Domains.JPA_MAPPING)).contains(Severity.BREAKING);
        }
    }

    @Test
    void classCallerJunitAreReviewOnRenameAndDelete() {
        for (ChangeType c : new ChangeType[] {ChangeType.RENAME, ChangeType.DELETE}) {
            assertThat(cell(SeverityMatrix.KIND_CLASS, c, Domains.JAVA_CALLER)).contains(Severity.REVIEW);
            assertThat(cell(SeverityMatrix.KIND_CLASS, c, Domains.JUNIT_CALLER)).contains(Severity.REVIEW);
        }
    }

    @Test
    void classLiquibaseCellIsNotApplicable() {
        assertThat(cell(SeverityMatrix.KIND_CLASS, ChangeType.DELETE, Domains.LIQUIBASE)).isEmpty();
    }

    @Test
    void classMoveResolvesToRenameRow() {
        assertThat(cell(SeverityMatrix.KIND_CLASS, ChangeType.MOVE, Domains.SPRING_INJECTION))
                .contains(Severity.REVIEW);
        assertThat(cell(SeverityMatrix.KIND_CLASS, ChangeType.MOVE, Domains.WEB_SERVLET))
                .contains(Severity.BREAKING);
    }

    // ===== java.method (rename == signature-change == delete, I-E) =====

    @Test
    void methodRenameSignatureChangeDeleteShareTheIdenticalContractSet() {
        for (ChangeType c : new ChangeType[] {
                ChangeType.RENAME, ChangeType.SIGNATURE_CHANGE, ChangeType.DELETE}) {
            assertThat(cell(SeverityMatrix.KIND_METHOD, c, Domains.SPRING_BEAN_CONFIG))
                    .as("configured_as method-target = B for " + c).contains(Severity.BREAKING);
            assertThat(cell(SeverityMatrix.KIND_METHOD, c, Domains.SPRING_ENDPOINT)).contains(Severity.BREAKING);
            assertThat(cell(SeverityMatrix.KIND_METHOD, c, Domains.JUNIT_CALLER)).contains(Severity.BREAKING);
            assertThat(cell(SeverityMatrix.KIND_METHOD, c, Domains.JAVA_CALLER)).contains(Severity.REVIEW);
        }
    }

    @Test
    void methodDoesNotEmitClassLevelInjectsOrWeb() {
        assertThat(cell(SeverityMatrix.KIND_METHOD, ChangeType.SIGNATURE_CHANGE, Domains.SPRING_INJECTION))
                .isEmpty();
        assertThat(cell(SeverityMatrix.KIND_METHOD, ChangeType.RENAME, Domains.WEB_SERVLET)).isEmpty();
    }

    // ===== spring.bean (I-A) =====

    @Test
    void beanRenameInjectsIsBreakingBeanIdContractBackingConfigIsReview() {
        assertThat(cell(SeverityMatrix.KIND_BEAN, ChangeType.RENAME, Domains.SPRING_INJECTION))
                .contains(Severity.BREAKING);
        assertThat(cell(SeverityMatrix.KIND_BEAN, ChangeType.RENAME, Domains.SPRING_BEAN_CONFIG))
                .contains(Severity.REVIEW);
    }

    @Test
    void beanDeleteInjectsAndConfigAreBothBreaking() {
        assertThat(cell(SeverityMatrix.KIND_BEAN, ChangeType.DELETE, Domains.SPRING_INJECTION))
                .contains(Severity.BREAKING);
        assertThat(cell(SeverityMatrix.KIND_BEAN, ChangeType.DELETE, Domains.SPRING_BEAN_CONFIG))
                .contains(Severity.BREAKING);
    }

    // ===== jpa.entity (I-B) =====

    @Test
    void entityRenameMapsToIsReviewDeleteIsBreaking() {
        assertThat(cell(SeverityMatrix.KIND_ENTITY, ChangeType.RENAME, Domains.JPA_MAPPING))
                .contains(Severity.REVIEW);
        assertThat(cell(SeverityMatrix.KIND_ENTITY, ChangeType.DELETE, Domains.JPA_MAPPING))
                .contains(Severity.BREAKING);
    }

    // ===== db.table (C1 + I-B) =====

    @Test
    void tableRenameAndDeleteMapsToAndLiquibaseAreBreaking() {
        for (ChangeType c : new ChangeType[] {ChangeType.RENAME, ChangeType.DELETE}) {
            assertThat(cell(SeverityMatrix.KIND_TABLE, c, Domains.JPA_MAPPING)).contains(Severity.BREAKING);
            assertThat(cell(SeverityMatrix.KIND_TABLE, c, Domains.LIQUIBASE)).contains(Severity.BREAKING);
        }
    }

    // ===== collision + unsupported =====

    @Test
    void collisionIsAlwaysBreakingForAnyKindAndChange() {
        assertThat(cell(SeverityMatrix.KIND_METHOD, ChangeType.SIGNATURE_CHANGE, Domains.COLLISION))
                .contains(Severity.BREAKING);
        assertThat(cell(SeverityMatrix.KIND_CLASS, ChangeType.RENAME, Domains.COLLISION))
                .contains(Severity.BREAKING);
    }

    @Test
    void unsupportedKindReturnsEmptyForEveryDomain() {
        assertThat(cell("java.field", ChangeType.DELETE, Domains.SPRING_INJECTION)).isEmpty();
        assertThat(cell("java.field", ChangeType.RENAME, Domains.JAVA_CALLER)).isEmpty();
    }

    @Test
    void nullArgumentsReturnEmpty() {
        assertThat(cell(null, ChangeType.RENAME, Domains.SPRING_INJECTION)).isEmpty();
        assertThat(cell(SeverityMatrix.KIND_CLASS, null, Domains.SPRING_INJECTION)).isEmpty();
        assertThat(cell(SeverityMatrix.KIND_CLASS, ChangeType.RENAME, null)).isEmpty();
    }
}
