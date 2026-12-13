package io.effective.retrieval.plugin.sql;

import io.effective.retrieval.core.api.model.DatabaseTableIdentity;
import io.effective.retrieval.plugin.sql.SqlScriptStatements.Recognised;
import io.effective.retrieval.plugin.sql.SqlScriptStatements.Unparsed;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 509 (FR-001, TQ-001): the statement classifier reads one masked statement (comments and
 * strings already blanked, leading whitespace removed) and names its verb, target, referenced tables and
 * index name. CREATE TABLE is not its job: the extractor's existing match keeps producing it.
 */
class SqlScriptStatementsTest {

    private static final String ORDER = "db.table:catalog=@missing;schema=@missing;table=u:ACME_ORDER";
    private static final String LINE = "db.table:catalog=@missing;schema=@missing;table=u:ACME_ORDER_LINE";
    private static final String STOCK = "db.table:catalog=@missing;schema=@missing;table=u:ACME_STOCK";
    private static final String DELTA = "db.table:catalog=@missing;schema=@missing;table=u:ACME_STOCK_DELTA";

    @Test
    void alterTableNamesItsTarget() {
        Recognised r = recognised("ALTER TABLE ACME_ORDER ADD COLUMN NOTE VARCHAR(80);");

        assertThat(r.verb()).isEqualTo("alter_table");
        assertThat(r.target().id()).isEqualTo(ORDER);
        assertThat(r.references()).isEmpty();
        assertThat(r.indexName()).isNull();
    }

    @Test
    void alterTableSkipsIfExistsAndOnlyAndKeepsQualification() {
        Recognised r = recognised("alter  table\n if exists only acme.\"Order Line\" add column x int;");

        assertThat(r.target().id()).isEqualTo("db.table:catalog=@missing;schema=u:ACME;table=q:Order Line");
    }

    @Test
    void alterTableReadsEveryForeignKeyReferenceAfterAClosingParenthesis() {
        Recognised r = recognised("ALTER TABLE ACME_ORDER_LINE ADD CONSTRAINT FK_LINE_ORDER FOREIGN KEY (ORDER_ID)\n"
                + "    REFERENCES ACME_ORDER (ID), ADD CONSTRAINT FK_LINE_STOCK FOREIGN KEY (SKU) REFERENCES"
                + " ACME_STOCK(SKU);");

        assertThat(r.target().id()).isEqualTo(LINE);
        assertThat(r.references()).extracting(DatabaseTableIdentity::id).containsExactly(ORDER, STOCK);
    }

    /** Final diff gate (Opus r1): a name the identifier grammar cannot read whole is never read as its prefix. */
    @ParameterizedTest
    @ValueSource(strings = {
            "ALTER TABLE ACME_ORDER$HIST ADD COLUMN X INT;",
            "ALTER TABLE ACME.ORDER$HIST ADD COLUMN X INT;",
            "ALTER TABLE ACME_ORDER#TMP ADD COLUMN X INT;",
            "ALTER TABLE ACME_ORDER@LINK ADD COLUMN X INT;",
            "ALTER TABLE ACME_ORDÉR ADD COLUMN X INT;",
            "CREATE INDEX IDX_ACME_HIST ON ACME_ORDER$HIST (X);",
            "CREATE INDEX IDX_ACME_HIST ON ACME.ORDER$HIST (X);",
            "MERGE INTO ACME_STOCK$HIST s USING ACME_STOCK_DELTA d ON (s.SKU = d.SKU);",
            "MERGE INTO ACME_STOCK s USING ACME_STOCK_DELTA$HIST d ON (s.SKU = d.SKU);",
            // Final diff gate, Opus r2: the keyword before the name is never retried as the name.
            "ALTER TABLE IF EXISTS ACME_ORDER$HIST ADD COLUMN X INT;",
            "ALTER TABLE ONLY ACME_ORDER$HIST ADD COLUMN X INT;",
            "ALTER TABLE IF EXISTS ONLY ACME_ORDER$HIST ADD COLUMN X INT;",
            "CREATE INDEX IDX_ACME_HIST ON ONLY ACME_ORDER$HIST (X);",
            "CREATE INDEX IDX_ACME_HIST ON TABLE ACME_ORDER$HIST (X);"})
    void aNameThatContinuesPastTheIdentifierGrammarIsUnparsedNotItsPrefix(String statement) {
        assertThat(SqlScriptStatements.classify(statement)).get().isInstanceOf(Unparsed.class);
    }

    @Test
    void aForeignKeyTargetThatContinuesPastTheIdentifierGrammarIsNotRead() {
        Recognised r = recognised("ALTER TABLE ACME_ORDER_LINE ADD FOREIGN KEY (ORDER_ID) REFERENCES ACME_ORDER$HIST (ID),"
                + " ADD FOREIGN KEY (SKU) REFERENCES ACME_STOCK (SKU);");

        assertThat(r.target().id()).isEqualTo(LINE);
        assertThat(r.references()).extracting(DatabaseTableIdentity::id).containsExactly(STOCK);
    }

    @Test
    void aWholeNameFollowedByPunctuationIsStillRead() {
        assertThat(recognised("CREATE INDEX IDX_ACME_ORDER_DATE ON ACME_ORDER(ORDER_DATE);").target().id())
                .isEqualTo(ORDER);
        assertThat(recognised("ALTER TABLE ACME.\"Order Line\"ADD COLUMN X INT;").target().id())
                .isEqualTo("db.table:catalog=@missing;schema=u:ACME;table=q:Order Line");
        assertThat(recognised("ALTER TABLE ACME.`Order Line`ADD COLUMN X INT;").target().id())
                .isEqualTo("db.table:catalog=@missing;schema=u:ACME;table=q:Order Line");
        assertThat(recognised("ALTER TABLE ACME.[Order Line]ADD COLUMN X INT;").target().id())
                .isEqualTo("db.table:catalog=@missing;schema=u:ACME;table=q:Order Line");
        assertThat(recognised("ALTER TABLE IF EXISTS ONLY ACME_ORDER ADD COLUMN X INT;").target().id())
                .isEqualTo(ORDER);
        // Final diff gate, Opus r3: each possessive group on its own, and a table named IF is not the modifier.
        assertThat(recognised("ALTER TABLE ONLY ACME_ORDER ADD COLUMN X INT;").target().id()).isEqualTo(ORDER);
        assertThat(recognised("ALTER TABLE IF EXISTS ACME_ORDER ADD COLUMN X INT;").target().id()).isEqualTo(ORDER);
        assertThat(recognised("ALTER TABLE IF ADD COLUMN X INT;").target().id())
                .isEqualTo("db.table:catalog=@missing;schema=@missing;table=u:IF");
        assertThat(recognised("CREATE INDEX IDX_ACME ON TABLE ACME_ORDER (X);").target().id()).isEqualTo(ORDER);
        assertThat(recognised("MERGE INTO ACME_STOCK USING ACME_STOCK_DELTA ON (1 = 1);").references())
                .extracting(DatabaseTableIdentity::id).containsExactly(DELTA);
    }

    @Test
    void aColumnNamedReferencesIsNotAForeignKey() {
        Recognised r = recognised("ALTER TABLE ACME_ORDER ADD COLUMN references VARCHAR(80);");

        assertThat(r.references()).isEmpty();
    }

    @Test
    void createIndexNamesTheIndexAndItsTable() {
        Recognised r = recognised("CREATE UNIQUE INDEX IDX_ACME_ORDER_DATE ON ACME_ORDER (ORDER_DATE);");

        assertThat(r.verb()).isEqualTo("create_index");
        assertThat(r.target().id()).isEqualTo(ORDER);
        assertThat(r.indexName()).isEqualTo("IDX_ACME_ORDER_DATE");
        assertThat(r.references()).isEmpty();
    }

    @Test
    void createIndexAcceptsEveryModifierAnAnonymousIndexOnTableAndAQualifiedIndexName() {
        assertThat(recognised("CREATE INDEX CONCURRENTLY IF NOT EXISTS IDX_ACME_STOCK_SKU ON ACME_STOCK (SKU);"))
                .extracting(Recognised::indexName, r -> r.target().id())
                .containsExactly("IDX_ACME_STOCK_SKU", STOCK);
        assertThat(recognised("CREATE INDEX ON ACME_ORDER_LINE (ORDER_ID);"))
                .extracting(Recognised::indexName, r -> r.target().id())
                .containsExactly(null, LINE);
        assertThat(recognised("CREATE INDEX IDX_ACME_DELTA ON TABLE ACME_STOCK_DELTA (SKU);"))
                .extracting(Recognised::indexName, r -> r.target().id())
                .containsExactly("IDX_ACME_DELTA", DELTA);
        assertThat(recognised("CREATE INDEX acme.IDX_AUDIT_ID ON acme.audit_log (ID);"))
                .extracting(Recognised::indexName, r -> r.target().id())
                .containsExactly("acme.IDX_AUDIT_ID", "db.table:catalog=@missing;schema=u:ACME;table=u:AUDIT_LOG");
        assertThat(recognised("CREATE BITMAP INDEX IDX_B ON ONLY ACME_ORDER (ID);").target().id()).isEqualTo(ORDER);
        assertThat(recognised("CREATE NONCLUSTERED INDEX [IDX_N] ON [dbo].[ACME_ORDER] ([ID]);"))
                .extracting(Recognised::indexName, r -> r.target().id())
                .containsExactly("[IDX_N]", "db.table:catalog=@missing;schema=q:dbo;table=q:ACME_ORDER");
    }

    @Test
    void mergeNamesItsTargetAndANamedSource() {
        Recognised r = recognised("MERGE INTO ACME_STOCK s USING ACME_STOCK_DELTA d ON (s.SKU = d.SKU)\n"
                + "    WHEN MATCHED THEN UPDATE SET s.QTY = s.QTY + d.QTY;");

        assertThat(r.verb()).isEqualTo("merge");
        assertThat(r.target().id()).isEqualTo(STOCK);
        assertThat(r.references()).extracting(DatabaseTableIdentity::id).containsExactly(DELTA);
    }

    @Test
    void mergeWithoutIntoWithAsAliasAndASubquerySourceNamesOnlyItsTarget() {
        Recognised r = recognised("MERGE ACME_STOCK AS t USING (SELECT SKU, QTY FROM ACME_STOCK_DELTA) AS src"
                + " ON (t.SKU = src.SKU) WHEN NOT MATCHED THEN INSERT (SKU, QTY) VALUES (src.SKU, src.QTY);");

        assertThat(r.target().id()).isEqualTo(STOCK);
        assertThat(r.references()).isEmpty();
    }

    @Test
    void mergeWithoutAliasReadsTheSourceDirectly() {
        Recognised r = recognised("MERGE INTO ACME_STOCK USING ACME_STOCK_DELTA ON (1 = 1) WHEN MATCHED THEN DELETE;");

        assertThat(r.references()).extracting(DatabaseTableIdentity::id).containsExactly(DELTA);
    }

    @Test
    void mergeAcceptsASubquerySourceWithNoSpaceAfterUsing() {
        Recognised r = recognised("MERGE INTO ACME_STOCK USING(SELECT SKU FROM ACME_STOCK_DELTA) d ON (1 = 1)"
                + " WHEN MATCHED THEN DELETE;");

        assertThat(r.target().id()).isEqualTo(STOCK);
        assertThat(r.references()).isEmpty();
    }

    @Test
    void createIndexKeepsADifferentlyQualifiedIndexAndTable() {
        assertThat(recognised("CREATE INDEX acme_a.IDX_ACME_ORDER ON acme_b.ACME_ORDER (ID);"))
                .extracting(Recognised::indexName, r -> r.target().id())
                .containsExactly("acme_a.IDX_ACME_ORDER", "db.table:catalog=@missing;schema=u:ACME_B;table=u:ACME_ORDER");
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "ALTER SESSION SET CURRENT_SCHEMA = ACME;",
            "ALTER INDEX IDX_ACME_ORDER_DATE RENAME TO IDX_ACME_ORDER_DAY;",
            "ALTER SEQUENCE ACME_SEQ RESTART WITH 1;",
            "ALTER VIEW ACME_ORDER_VIEW RENAME TO ACME_ORDER_V;",
            "INSERT INTO ACME_ORDER (ID) VALUES (1);",
            "#ALTER TABLE ACME_ORDER DROP COLUMN ORDER_DATE;",
            "CREATE PROCEDURE acme_fix() BEGIN ALTER TABLE ACME_ORDER ADD COLUMN FIXED INT;",
            "CREATE TABLE ACME_ORDER (ID INT);",
            "CREATE VIEW ACME_V AS SELECT 1;",
            "SELECT 'ALTER TABLE ACME_ORDER' FROM ACME_ORDER;",
            "DROP INDEX IDX_ACME_ORDER_DATE;"})
    void lookAlikesYieldNothing(String statement) {
        assertThat(SqlScriptStatements.classify(statement)).isEmpty();
    }

    @Test
    void aVerbWithoutAParseableTargetIsUnparsed() {
        assertThat(SqlScriptStatements.classify("ALTER TABLE ;")).contains(new Unparsed("alter_table"));
        assertThat(SqlScriptStatements.classify("CREATE INDEX ON (ORDER_DATE);")).contains(new Unparsed("create_index"));
        assertThat(SqlScriptStatements.classify("MERGE INTO USING ACME_STOCK_DELTA ON (1 = 1);"))
                .contains(new Unparsed("merge"));
        assertThat(SqlScriptStatements.classify("CREATE UNIQUE INDEX IDX_X ACME_ORDER (ID);"))
                .contains(new Unparsed("create_index"));
        assertThat(SqlScriptStatements.classify("MERGE INTO ACME_STOCK WHEN MATCHED THEN DELETE;"))
                .contains(new Unparsed("merge"));
    }

    @Test
    void theVerbsAreTheSpecsFixedOrder() {
        assertThat(SqlScriptStatements.VERBS)
                .containsExactly("create_table", "alter_table", "create_index", "merge");
    }

    private static Recognised recognised(String statement) {
        Optional<SqlScriptStatements.Outcome> outcome = SqlScriptStatements.classify(statement);
        assertThat(outcome).isPresent();
        assertThat(outcome.get()).isInstanceOf(Recognised.class);
        return (Recognised) outcome.get();
    }

    @SuppressWarnings("unused")
    private static List<String> ids(List<DatabaseTableIdentity> identities) {
        return identities.stream().map(DatabaseTableIdentity::id).toList();
    }
}
