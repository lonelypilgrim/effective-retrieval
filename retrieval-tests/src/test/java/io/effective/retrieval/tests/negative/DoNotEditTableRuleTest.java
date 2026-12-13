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
 * Feature 166 (T021/T022, US2, FR-008) — DO_NOT_EDIT_TABLE_WITHOUT_MIGRATION firing + the first-producer
 * near-miss. The {@code db.table} subject is the target of a {@code changeset.creates_table} link; a table
 * with no defining changeset yields NO constraint (never a false EXACT).
 */
class DoNotEditTableRuleTest {

    private static final String TABLE = "db.table:users";
    private static final String CHANGESET = "liquibase.changeset:db/changelog.xml::1::acme";

    private static List<NegativeConstraint> tables(NegativeConstraintsBlock block) {
        return block.constraints().stream()
                .filter(c -> c.code().equals(NegativeConstraintCodes.DO_NOT_EDIT_TABLE_WITHOUT_MIGRATION))
                .toList();
    }

    @Test
    void firesExactCitingTheDefiningChangeset() {
        GraphSnapshot snapshot = NegativeRuleFixtures.builder()
                .artifact(TABLE, "db.table", "users", "db/changelog.xml", 10)
                .artifact(CHANGESET, "liquibase.changeset", "1", "db/changelog.xml", 5)
                .link(CHANGESET, TABLE, "changeset.creates_table", Confidence.EXACT, "db/changelog.xml", 6)
                .build();
        List<NegativeConstraint> tables = tables(NegativeRuleFixtures.compose(snapshot, TABLE));
        assertThat(tables).hasSize(1);
        NegativeConstraint table = tables.get(0);
        assertThat(table.severity()).isEqualTo(Severity.DO_NOT);
        assertThat(table.confidence()).isEqualTo(Confidence.EXACT);
        ConstraintEvidence primary = table.primaryEvidence();
        assertThat(primary.id()).isEqualTo(CHANGESET);
        assertThat(primary.type()).isEqualTo("liquibase.changeset");
    }

    @Test
    void firstProducerTableWithNoChangesetEmitsNoConstraint() {
        GraphSnapshot snapshot = NegativeRuleFixtures.builder()
                .artifact(TABLE, "db.table", "users", "Entity.java", 1)
                .build();
        NegativeConstraintsBlock block = NegativeRuleFixtures.compose(snapshot, TABLE);
        assertThat(tables(block)).isEmpty();
        assertThat(block.clean()).isTrue();
    }
}
