package io.effective.retrieval.plugin.liquibase;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import liquibase.change.core.AddColumnChange;
import liquibase.change.core.AddForeignKeyConstraintChange;
import liquibase.change.core.AddLookupTableChange;
import liquibase.change.core.CreateIndexChange;
import liquibase.change.core.DropAllForeignKeyConstraintsChange;
import liquibase.change.core.RawSQLChange;
import liquibase.change.core.RenameTableChange;
import org.junit.jupiter.api.Test;

/**
 * Feature 145 (T002/T003): the reflective table-name accessor helper. Generic over accessor NAME, so it
 * covers the lookup-table existing+new pair and the drop-all-FK base-only accessor a three-role taxonomy
 * missed — and never picks up non-table strings. Exact ordered list-equality (accessor order is contract).
 */
class ChangeTableReferencesTest {

    @Test
    void singleTableAccessorChangeYieldsItsTable() {
        AddColumnChange change = new AddColumnChange();
        change.setTableName("gadget");

        assertThat(ChangeTableReferences.tableNames(change)).containsExactly("gadget");
    }

    @Test
    void foreignKeyChangeYieldsBaseThenReferencedInAccessorOrder() {
        AddForeignKeyConstraintChange change = new AddForeignKeyConstraintChange();
        change.setBaseTableName("widget");
        change.setReferencedTableName("category");

        // accessor order: getBaseTableName before getReferencedTableName.
        assertThat(ChangeTableReferences.tableNames(change)).containsExactly("widget", "category");
    }

    @Test
    void renameChangeYieldsOldThenNew() {
        RenameTableChange change = new RenameTableChange();
        change.setOldTableName("gizmo");
        change.setNewTableName("sprocket");

        assertThat(ChangeTableReferences.tableNames(change)).containsExactly("gizmo", "sprocket");
    }

    @Test
    void lookupTableChangeYieldsExistingAndNewPair() {
        // The C-2 taxonomy gap: AddLookupTableChange exposes getExistingTableName + getNewTableName,
        // neither of which is getTableName / FK / rename.
        AddLookupTableChange change = new AddLookupTableChange();
        change.setExistingTableName("source_tbl");
        change.setNewTableName("lookup_tbl");

        // accessor order: getNewTableName before getExistingTableName in the fixed probe list.
        assertThat(ChangeTableReferences.tableNames(change)).containsExactly("lookup_tbl", "source_tbl");
    }

    @Test
    void dropAllForeignKeyConstraintsYieldsBaseOnlyNoBlankReferenced() {
        DropAllForeignKeyConstraintsChange change = new DropAllForeignKeyConstraintsChange();
        change.setBaseTableName("widget");

        // base only; no blank referenced token even though getReferencedTableName is probed for other changes.
        assertThat(ChangeTableReferences.tableNames(change)).containsExactly("widget");
    }

    @Test
    void createIndexContributesItsTable() {
        CreateIndexChange change = new CreateIndexChange();
        change.setTableName("widget");

        assertThat(ChangeTableReferences.tableNames(change)).containsExactly("widget");
    }

    @Test
    void changeWithNoTableAccessorYieldsEmpty() {
        RawSQLChange change = new RawSQLChange();
        change.setSql("UPDATE something SET x = 1");

        assertThat(ChangeTableReferences.tableNames(change)).isEmpty();
    }

    @Test
    void nullAccessorValueYieldsEmpty() {
        AddColumnChange change = new AddColumnChange();
        // tableName never set → getTableName() returns null.

        assertThat(ChangeTableReferences.tableNames(change)).isEmpty();
    }

    @Test
    void blankAndWhitespaceAccessorValuesAreSkipped() {
        AddColumnChange empty = new AddColumnChange();
        empty.setTableName("");
        AddColumnChange whitespace = new AddColumnChange();
        whitespace.setTableName("   ");

        assertThat(ChangeTableReferences.tableNames(empty)).isEmpty();
        assertThat(ChangeTableReferences.tableNames(whitespace)).isEmpty();
    }

    @Test
    void mixedCaseQuotedNameIsPreservedFaithfully() {
        AddColumnChange change = new AddColumnChange();
        change.setTableName("Mixed_Case");

        // faithful — no normalization/uppercasing at extraction time.
        assertThat(ChangeTableReferences.tableNames(change)).containsExactly("Mixed_Case");
    }

    @Test
    void fixedProbeOrderIsDeterministicAcrossCalls() {
        AddForeignKeyConstraintChange change = new AddForeignKeyConstraintChange();
        change.setBaseTableName("a");
        change.setReferencedTableName("b");

        List<String> first = ChangeTableReferences.tableNames(change);
        List<String> second = ChangeTableReferences.tableNames(change);
        assertThat(first).isEqualTo(second).containsExactly("a", "b");
    }
}
