package io.effective.retrieval.core.runtime.validate;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.runtime.validate.SeverityMatrix.Domains;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 266 US2 (FR-008/FR-009/FR-011/FR-012a) — {@code validate_refactoring} accepts a
 * {@code java.interface} subject, mirroring the existing {@code java.class} ({@code classFindings})
 * handler: TYPE-LEVEL incoming-dependency findings only (injection / bean-config / tests / callers /
 * mybatis-mapper). No recursion into the interface's declared methods.
 */
class ValidateRefactoringInterfaceSubjectTest {

    private final ValidateRefactoringReadModel model = new ValidateRefactoringReadModel();

    private static final String IFACE = "java.interface:com.example.OrderRepository";
    private static final String IMPL_BEAN = "spring.bean:orderRepository";
    private static final String INJECTOR = "spring.bean:orderService";
    private static final String TEST = "test.method:com.example.OrderRepositoryTest#findsOrders()";
    private static final String CALLER = "java.method:com.example.OrderService#process()";
    private static final String STATEMENT = "mybatis.statement:com.example.OrderRepository.selectById";

    /**
     * FR-008/FR-009: an interface with incoming configured_as (bean-config) + a 1-hop injects (injection) +
     * incoming tests (junit) + incoming calls (java-caller) + an outgoing class.implements_statement
     * (mybatis mapper) produces the SAME domains/severities the java.class handler produces for the
     * analogous links — DELETE: injection=B, bean-config=B, mybatis=B; tests/calls=REVIEW.
     */
    @Test
    void interfaceSubjectProducesTypeLevelIncomingDependencyFindingsLikeAClass() {
        GraphSnapshot snapshot = ValidateRefactoringFixtures.builder()
                .add(IFACE, "java.interface", "OrderRepository", "OrderRepository.java")
                .add(IMPL_BEAN, "spring.bean", "orderRepository", "spring/applicationContext.xml")
                .add(INJECTOR, "spring.bean", "orderService", "spring/applicationContext.xml")
                .add(TEST, "test.method", "findsOrders", "OrderRepositoryTest.java")
                .add(CALLER, "java.method", "process", "OrderService.java")
                .add(STATEMENT, "mybatis.statement", "selectById", "OrderMapper.xml")
                .link(IMPL_BEAN, IFACE, "configured_as", Confidence.EXACT)     // bean → interface (bean-config)
                .link(INJECTOR, IMPL_BEAN, "injects", Confidence.EXACT)        // injector → bean (injection 1-hop)
                .link(TEST, IFACE, "tests", Confidence.HEURISTIC)              // test → interface (junit caller)
                .link(CALLER, IFACE, "calls", Confidence.INFERRED)             // caller → interface (java caller)
                .link(IFACE, STATEMENT, "class.implements_statement", Confidence.EXACT) // mybatis mapper
                .build();

        ValidationResult result = model.validate(snapshot, IFACE, ChangeType.DELETE, null, null, null, true);

        assertThat(result.status()).isEqualTo(ValidationResult.STATUS_OK);
        // EXACT domain set + per-domain counts mirror the class handler for the analogous links.
        assertThat(result.byDomain()).containsOnlyKeys(
                Domains.SPRING_INJECTION, Domains.SPRING_BEAN_CONFIG, Domains.JUNIT_CALLER,
                Domains.JAVA_CALLER, Domains.MYBATIS_MAPPER);
        assertThat(result.byDomain()).containsEntry(Domains.SPRING_INJECTION, 1)
                .containsEntry(Domains.SPRING_BEAN_CONFIG, 1)
                .containsEntry(Domains.JUNIT_CALLER, 1)
                .containsEntry(Domains.JAVA_CALLER, 1)
                .containsEntry(Domains.MYBATIS_MAPPER, 1);
        // DELETE severities: injection/bean-config/mybatis = BREAKING; tests/calls = REVIEW (matrix class row).
        assertThat(severityOf(result, Domains.SPRING_INJECTION)).isEqualTo(Severity.BREAKING);
        assertThat(severityOf(result, Domains.SPRING_BEAN_CONFIG)).isEqualTo(Severity.BREAKING);
        assertThat(severityOf(result, Domains.MYBATIS_MAPPER)).isEqualTo(Severity.BREAKING);
        assertThat(severityOf(result, Domains.JUNIT_CALLER)).isEqualTo(Severity.REVIEW);
        assertThat(severityOf(result, Domains.JAVA_CALLER)).isEqualTo(Severity.REVIEW);
        assertThat(result.overall()).isEqualTo(Severity.BREAKING);
    }

    /**
     * FR-012a: an interface whose only {@code declares} targets are default {@code java.method} members and
     * which has NO type-level incoming links → ZERO findings, never a method-scoped domain (no recursion).
     */
    @Test
    void defaultMethodInterfaceYieldsZeroFindingsNeverMethodScoped() {
        String defaultMethod = "java.method:com.example.Calc#scaled(int)";
        String methodCaller = "java.method:com.example.Other#use()";
        GraphSnapshot snapshot = ValidateRefactoringFixtures.builder()
                .add("java.interface:com.example.Calc", "java.interface", "Calc", "Calc.java")
                .add(defaultMethod, "java.method", "scaled", "Calc.java")
                .add(methodCaller, "java.method", "use", "Other.java")
                .link("java.interface:com.example.Calc", defaultMethod, "declares", Confidence.EXACT)
                // A caller targeting the DEFAULT METHOD (member-scoped) must NOT surface for a type subject.
                .link(methodCaller, defaultMethod, "calls", Confidence.INFERRED)
                .build();

        ValidationResult result = model.validate(snapshot, "java.interface:com.example.Calc",
                ChangeType.DELETE, null, null, null, true);

        assertThat(result.status()).isEqualTo(ValidationResult.STATUS_OK);
        assertThat(result.findings()).isEmpty();
        assertThat(result.byDomain()).isEmpty();
        assertThat(result.safe()).isTrue();
    }

    /** FR-011: an isolated interface with zero incoming links → well-formed SAFE/empty verdict, not an error. */
    @Test
    void isolatedInterfaceIsSafeEmptyVerdictNotAnError() {
        GraphSnapshot snapshot = ValidateRefactoringFixtures.builder()
                .add("java.interface:com.example.Lonely", "java.interface", "Lonely", "Lonely.java")
                .build();

        ValidationResult result = model.validate(snapshot, "java.interface:com.example.Lonely",
                ChangeType.RENAME, "Renamed", null, null, true);

        assertThat(result.status()).isEqualTo(ValidationResult.STATUS_OK);
        assertThat(result.findings()).isEmpty();
        assertThat(result.overall()).isEqualTo(Severity.SAFE);
        assertThat(result.safe()).isTrue();
    }

    private static Severity severityOf(ValidationResult result, String domain) {
        return result.findings().stream()
                .filter(f -> domain.equals(f.domain()))
                .map(Finding::severity)
                .findFirst()
                .orElseThrow(() -> new AssertionError("no finding for domain " + domain));
    }
}
