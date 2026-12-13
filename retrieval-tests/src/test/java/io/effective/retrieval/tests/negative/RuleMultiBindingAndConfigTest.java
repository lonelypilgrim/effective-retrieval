package io.effective.retrieval.tests.negative;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.runtime.negative.ConstraintEvidence;
import io.effective.retrieval.core.runtime.negative.NegativeConstraint;
import io.effective.retrieval.core.runtime.negative.NegativeConstraintCodes;
import io.effective.retrieval.core.runtime.negative.NegativeConstraintsBlock;
import io.effective.retrieval.core.runtime.negative.NegativeConstraintsConfig;
import io.effective.retrieval.core.runtime.negative.Severity;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 166 — multi-binding evidence-merge at the REAL rule level (FR-018), plus end-to-end profile
 * disable/downgrade through {@code compose}. A table defined by SEVERAL changesets → ONE constraint whose
 * evidence enumerates each; a method bound to SEVERAL statements → ONE rename constraint enumerating each.
 */
class RuleMultiBindingAndConfigTest {

    private static List<String> evidenceIds(NegativeConstraint constraint) {
        return constraint.evidence().stream().map(ConstraintEvidence::id).toList();
    }

    @Test
    void tableDefinedByMultipleChangesetsMergesIntoOneConstraintEnumeratingEach() {
        String table = "db.table:orders";
        NegativeRuleFixtures.Builder b = NegativeRuleFixtures.builder()
                .artifact(table, "db.table", "orders", "db/changelog.xml", 1);
        for (int i = 1; i <= 3; i++) {
            String cs = "liquibase.changeset:cs" + i;
            b.artifact(cs, "liquibase.changeset", "cs" + i, "db/changelog.xml", i)
                    .link(cs, table, "changeset.creates_table", Confidence.EXACT, "db/changelog.xml", i);
        }
        GraphSnapshot snapshot = b.build();
        NegativeConstraintsBlock block = NegativeRuleFixtures.compose(snapshot, table);
        List<NegativeConstraint> tableConstraints = block.constraints().stream()
                .filter(c -> c.code().equals(NegativeConstraintCodes.DO_NOT_EDIT_TABLE_WITHOUT_MIGRATION))
                .toList();
        assertThat(tableConstraints).hasSize(1);
        assertThat(evidenceIds(tableConstraints.get(0)))
                .containsExactly("liquibase.changeset:cs1", "liquibase.changeset:cs2",
                        "liquibase.changeset:cs3");
    }

    @Test
    void methodBoundToMultipleStatementsMergesIntoOneRenameConstraint() {
        // two mapper namespaces declaring the same method name — both statements bind by name.
        String mapper = "java.class:com.acme.UserMapper";
        String method = "java.method:com.acme.UserMapper.find";
        NegativeRuleFixtures.Builder b = NegativeRuleFixtures.builder()
                .artifact(mapper, "java.class", "UserMapper", "UserMapper.java", 1)
                .artifact(method, "java.method", "find", "UserMapper.java", 5)
                .declares(mapper, method);
        for (int i = 1; i <= 2; i++) {
            String stmt = "mybatis.statement:ns" + i + ".find";
            b.artifact(stmt, "mybatis.statement", "find", "m" + i + ".xml", i,
                            NegativeRuleFixtures.fields("statementId", "find"), Confidence.EXACT)
                    .link(mapper, stmt, "class.implements_statement", Confidence.EXACT, "m" + i + ".xml", i);
        }
        GraphSnapshot snapshot = b.build();
        NegativeConstraintsBlock block = NegativeRuleFixtures.compose(snapshot, method);
        List<NegativeConstraint> renames = block.constraints().stream()
                .filter(c -> c.code().equals(NegativeConstraintCodes.DO_NOT_RENAME)).toList();
        assertThat(renames).hasSize(1);
        assertThat(evidenceIds(renames.get(0)))
                .containsExactly("mybatis.statement:ns1.find", "mybatis.statement:ns2.find");
    }

    @Test
    void disabledRuleIsSuppressedEndToEndThroughCompose() {
        String table = "db.table:orders";
        GraphSnapshot snapshot = NegativeRuleFixtures.builder()
                .artifact(table, "db.table", "orders", "db/changelog.xml", 1)
                .artifact("liquibase.changeset:cs1", "liquibase.changeset", "cs1", "db/changelog.xml", 1)
                .link("liquibase.changeset:cs1", table, "changeset.creates_table", Confidence.EXACT,
                        "db/changelog.xml", 1)
                .build();
        NegativeConstraintsConfig config = NegativeConstraintsConfig.fromProfile(
                Map.of("negativeConstraints", Map.of("disabledRules",
                        List.of(NegativeConstraintCodes.DO_NOT_EDIT_TABLE_WITHOUT_MIGRATION))), null);
        NegativeConstraintsBlock block = NegativeRuleFixtures.compose(snapshot, table, config, new ArrayList<>());
        assertThat(block.clean()).isTrue();
    }

    @Test
    void downgradeRuleTurnsDoNotIntoAdvisoryEndToEnd() {
        String table = "db.table:orders";
        GraphSnapshot snapshot = NegativeRuleFixtures.builder()
                .artifact(table, "db.table", "orders", "db/changelog.xml", 1)
                .artifact("liquibase.changeset:cs1", "liquibase.changeset", "cs1", "db/changelog.xml", 1)
                .link("liquibase.changeset:cs1", table, "changeset.creates_table", Confidence.EXACT,
                        "db/changelog.xml", 1)
                .build();
        NegativeConstraintsConfig config = NegativeConstraintsConfig.fromProfile(
                Map.of("negativeConstraints", Map.of("downgradeToAdvisory",
                        List.of(NegativeConstraintCodes.DO_NOT_EDIT_TABLE_WITHOUT_MIGRATION))), null);
        NegativeConstraint c = NegativeRuleFixtures.compose(snapshot, table, config, new ArrayList<>())
                .constraints().get(0);
        assertThat(c.severity()).isEqualTo(Severity.ADVISORY);
        assertThat(c.confidence()).isEqualTo(Confidence.EXACT);
    }
}
