package io.effective.retrieval.tests.negative;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.runtime.negative.ConstraintEvidence;
import io.effective.retrieval.core.runtime.negative.NegativeConstraint;
import io.effective.retrieval.core.runtime.negative.NegativeConstraintCodes;
import io.effective.retrieval.core.runtime.negative.NegativeConstraintsBlock;
import io.effective.retrieval.core.runtime.negative.Severity;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 166 (T018/T019, US2, FR-007/Q4) — DO_NOT_CHANGE_SIGNATURE firing + the deliberate over-fire.
 * Fires for ANY method on a statement-namespacing mapper interface (including one whose own name matches no
 * statementId); a method on a non-namespacing type → no constraint.
 */
class DoNotChangeSignatureRuleTest {

    private static final String MAPPER = "java.class:com.acme.UserMapper";
    private static final String STATEMENT = "mybatis.statement:com.acme.UserMapper.selectActiveUsers";

    private static NegativeRuleFixtures.Builder mapperNamespacing() {
        return NegativeRuleFixtures.builder()
                .artifact(MAPPER, "java.class", "UserMapper", "UserMapper.java", 1)
                .artifact(STATEMENT, "mybatis.statement", "selectActiveUsers", "mappers/UserMapper.xml", 42,
                        NegativeRuleFixtures.fields("statementId", "selectActiveUsers"), Confidence.EXACT)
                .link(MAPPER, STATEMENT, "class.implements_statement", Confidence.EXACT,
                        "mappers/UserMapper.xml", 42);
    }

    private static List<NegativeConstraint> sigs(NegativeConstraintsBlock block) {
        return block.constraints().stream()
                .filter(c -> c.code().equals(NegativeConstraintCodes.DO_NOT_CHANGE_SIGNATURE)).toList();
    }

    @Test
    void firesExactSignatureConstraintCitingTheStatement() {
        String method = "java.method:com.acme.UserMapper.selectActiveUsers";
        GraphSnapshot snapshot = mapperNamespacing()
                .artifact(method, "java.method", "selectActiveUsers", "UserMapper.java", 12)
                .declares(MAPPER, method)
                .build();
        List<NegativeConstraint> sigs = sigs(NegativeRuleFixtures.compose(snapshot, method));
        assertThat(sigs).hasSize(1);
        NegativeConstraint sig = sigs.get(0);
        assertThat(sig.severity()).isEqualTo(Severity.DO_NOT);
        assertThat(sig.confidence()).isEqualTo(Confidence.EXACT);
        ConstraintEvidence primary = sig.primaryEvidence();
        assertThat(primary.id()).isEqualTo(STATEMENT);
        assertThat(primary.type()).isEqualTo("mybatis.statement");
        // O-2: the reason must NOT hard-code "interface" — the bind is real for an interface OR a concrete DAO
        // class, so the wording is kind-agnostic ("type that namespaces MyBatis statements").
        assertThat(sig.reason()).contains("declaring type namespaces MyBatis statements")
                .doesNotContain("declaring interface");
    }

    @Test
    void firesForAConcreteClassDaoNamespaceWithKindAgnosticReason() {
        // The MyBatis namespace fallback resolves to a concrete java.class DAO (not an interface); the bind is
        // real, so the rule still fires and the reason stays kind-agnostic (O-2).
        String daoClass = "java.class:com.acme.UserDao";
        String statement = "mybatis.statement:com.acme.UserDao.selectActiveUsers";
        String method = "java.method:com.acme.UserDao.selectActiveUsers";
        GraphSnapshot snapshot = NegativeRuleFixtures.builder()
                .artifact(daoClass, "java.class", "UserDao", "UserDao.java", 1)
                .artifact(statement, "mybatis.statement", "selectActiveUsers", "mappers/UserDao.xml", 9,
                        NegativeRuleFixtures.fields("statementId", "selectActiveUsers"), Confidence.EXACT)
                .artifact(method, "java.method", "selectActiveUsers", "UserDao.java", 12)
                .link(daoClass, statement, "class.implements_statement", Confidence.EXACT,
                        "mappers/UserDao.xml", 9)
                .declares(daoClass, method)
                .build();
        List<NegativeConstraint> sigs = sigs(NegativeRuleFixtures.compose(snapshot, method));
        assertThat(sigs).hasSize(1);
        assertThat(sigs.get(0).reason()).contains("declaring type namespaces MyBatis statements");
    }

    @Test
    void deliberateOverFireSignaturePresentRenameAbsentForNonStatementNamedMethod() {
        // a method whose OWN name matches NO statementId, but on a statement-namespacing interface.
        String method = "java.method:com.acme.UserMapper.unrelatedHelper";
        GraphSnapshot snapshot = mapperNamespacing()
                .artifact(method, "java.method", "unrelatedHelper", "UserMapper.java", 30)
                .declares(MAPPER, method)
                .build();
        NegativeConstraintsBlock block = NegativeRuleFixtures.compose(snapshot, method);
        assertThat(block.constraints().stream().map(NegativeConstraint::code))
                .contains(NegativeConstraintCodes.DO_NOT_CHANGE_SIGNATURE)
                .doesNotContain(NegativeConstraintCodes.DO_NOT_RENAME);
    }

    @Test
    void declaringTypeNamespacesNoStatementYieldsNeitherConstraint() {
        String plainClass = "java.class:com.acme.Plain";
        String method = "java.method:com.acme.Plain.doThing";
        GraphSnapshot snapshot = NegativeRuleFixtures.builder()
                .artifact(plainClass, "java.class", "Plain", "Plain.java", 1)
                .artifact(method, "java.method", "doThing", "Plain.java", 5)
                .declares(plainClass, method)
                .build();
        NegativeConstraintsBlock block = NegativeRuleFixtures.compose(snapshot, method);
        assertThat(block.constraints().stream().map(NegativeConstraint::code))
                .doesNotContain(NegativeConstraintCodes.DO_NOT_CHANGE_SIGNATURE,
                        NegativeConstraintCodes.DO_NOT_RENAME);
        assertThat(block.clean()).isTrue();
    }
}
