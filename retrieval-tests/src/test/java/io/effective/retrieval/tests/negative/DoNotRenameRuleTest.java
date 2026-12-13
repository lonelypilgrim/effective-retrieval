package io.effective.retrieval.tests.negative;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.runtime.negative.ConstraintEvidence;
import io.effective.retrieval.core.runtime.negative.NegativeConstraint;
import io.effective.retrieval.core.runtime.negative.NegativeConstraintCodes;
import io.effective.retrieval.core.runtime.negative.NegativeConstraintsBlock;
import io.effective.retrieval.core.runtime.negative.Severity;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 166 (T011/T012, US1, FR-005/FR-005a, SC-001) — DO_NOT_RENAME graph-fixture FIRING + near-miss tests.
 * Minimal realistic fixture: mapper interface {@code java.class} --declares--> method, plus
 * {@code class.implements_statement} from the class to a {@code mybatis.statement} whose
 * {@code statementId == method.name}.
 */
class DoNotRenameRuleTest {

    private static final String MAPPER = "java.class:com.acme.UserMapper";
    private static final String METHOD = "java.method:com.acme.UserMapper.selectActiveUsers";
    private static final String STATEMENT = "mybatis.statement:com.acme.UserMapper.selectActiveUsers";

    private static NegativeRuleFixtures.Builder boundMapper() {
        return NegativeRuleFixtures.builder()
                .artifact(MAPPER, "java.class", "UserMapper", "UserMapper.java", 1)
                .artifact(METHOD, "java.method", "selectActiveUsers", "UserMapper.java", 12)
                .artifact(STATEMENT, "mybatis.statement", "selectActiveUsers",
                        "mappers/UserMapper.xml", 42,
                        NegativeRuleFixtures.fields("statementId", "selectActiveUsers"), Confidence.EXACT)
                .declares(MAPPER, METHOD)
                .link(MAPPER, STATEMENT, "class.implements_statement", Confidence.EXACT,
                        "mappers/UserMapper.xml", 42);
    }

    @Test
    void firesExactDoNotRenameCitingTheStatementWithStatementIdDetail() {
        GraphSnapshot snapshot = boundMapper().build();
        NegativeConstraintsBlock block = NegativeRuleFixtures.compose(snapshot, METHOD);

        List<NegativeConstraint> renames = block.constraints().stream()
                .filter(c -> c.code().equals(NegativeConstraintCodes.DO_NOT_RENAME)).toList();
        assertThat(renames).hasSize(1);
        NegativeConstraint rename = renames.get(0);
        assertThat(rename.severity()).isEqualTo(Severity.DO_NOT);
        assertThat(rename.confidence()).isEqualTo(Confidence.EXACT);
        assertThat(rename.reason()).isNotBlank();
        // EXACT expected evidence id (NOT size>0) + the statementId detail + XML file/line.
        ConstraintEvidence primary = rename.primaryEvidence();
        assertThat(primary.type()).isEqualTo("mybatis.statement");
        assertThat(primary.id()).isEqualTo(STATEMENT);
        assertThat(primary.file()).isEqualTo("mappers/UserMapper.xml");
        assertThat(primary.line()).isEqualTo(42);
        assertThat(primary.detail()).isEqualTo("statementId=selectActiveUsers");
    }

    @Test
    void unboundSiblingMethodEmitsNoDoNotRename() {
        // a second method on the SAME mapper whose name matches NO statementId.
        String sibling = "java.method:com.acme.UserMapper.deleteEverything";
        GraphSnapshot snapshot = boundMapper()
                .artifact(sibling, "java.method", "deleteEverything", "UserMapper.java", 20)
                .declares(MAPPER, sibling)
                .build();
        NegativeConstraintsBlock block = NegativeRuleFixtures.compose(snapshot, sibling);
        assertThat(block.constraints().stream().map(NegativeConstraint::code))
                .doesNotContain(NegativeConstraintCodes.DO_NOT_RENAME);
    }

    @Test
    void missingDeclaresJoinEmitsNoConstraintAndAReducedPrecisionDiagnostic() {
        // no `declares` edge to the method → the namespace join is unavailable.
        GraphSnapshot snapshot = NegativeRuleFixtures.builder()
                .artifact(MAPPER, "java.class", "UserMapper", "UserMapper.java", 1)
                .artifact(METHOD, "java.method", "selectActiveUsers", "UserMapper.java", 12)
                .artifact(STATEMENT, "mybatis.statement", "selectActiveUsers",
                        "mappers/UserMapper.xml", 42,
                        NegativeRuleFixtures.fields("statementId", "selectActiveUsers"), Confidence.EXACT)
                .link(MAPPER, STATEMENT, "class.implements_statement", Confidence.EXACT,
                        "mappers/UserMapper.xml", 42)
                .build();
        List<String> diagnostics = new ArrayList<>();
        NegativeConstraintsBlock block = NegativeRuleFixtures.compose(snapshot, METHOD,
                io.effective.retrieval.core.runtime.negative.NegativeConstraintsConfig.DEFAULT, diagnostics);
        assertThat(block.constraints().stream().map(NegativeConstraint::code))
                .doesNotContain(NegativeConstraintCodes.DO_NOT_RENAME);
        assertThat(diagnostics).contains("negative.do_not_rename.reduced_precision");
    }

    @Test
    void plainMethodWithNoBindingReportsCleanTrue() {
        GraphSnapshot snapshot = NegativeRuleFixtures.builder()
                .artifact("java.class:com.acme.Plain", "java.class", "Plain", "Plain.java", 1)
                .artifact("java.method:com.acme.Plain.compute", "java.method", "compute", "Plain.java", 5)
                .declares("java.class:com.acme.Plain", "java.method:com.acme.Plain.compute")
                .build();
        NegativeConstraintsBlock block = NegativeRuleFixtures.compose(
                snapshot, "java.method:com.acme.Plain.compute");
        assertThat(block.clean()).isTrue();
        assertThat(block.constraints()).isEmpty();
    }
}
