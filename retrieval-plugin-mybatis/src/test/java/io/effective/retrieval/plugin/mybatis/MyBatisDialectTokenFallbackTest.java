package io.effective.retrieval.plugin.mybatis;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.Link;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.assertj.core.groups.Tuple;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static io.effective.retrieval.plugin.mybatis.MyBatisSql420Fixture.analysis;
import static io.effective.retrieval.plugin.mybatis.MyBatisSql420Fixture.statementId;
import static io.effective.retrieval.plugin.mybatis.MyBatisSql420Fixture.tableId;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

/**
 * Feature 457 (ROADMAP #341): the guarded fallback never mints a table from PostgreSQL {@code ROWS FROM},
 * Db2 {@code NEW|FINAL|OLD TABLE} or an ambiguous MySQL {@code UPDATE} modifier, keeps every other role, and
 * keeps legitimate tables that share those spellings.
 */
class MyBatisDialectTokenFallbackTest {
    private static final String UNPARSEABLE = " WHERE details IS JSON OBJECT";

    @TempDir Path project;

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "SELECT x FROM ROWS FROM (generate_series(1, 3)) AS t(x)",
            "SELECT x FROM rows from (generate_series(1, 3)) AS t(x)",
            "SELECT id FROM NEW TABLE (INSERT INTO audit (id) VALUES (1))",
            "SELECT id FROM Final Table (UPDATE orders SET status = 1)",
            "SELECT id FROM OLD TABLE (DELETE FROM orders WHERE id = 1)",
            "SELECT id FROM OLD TABLE (DELETE FROM orders WHERE id = 1)" + UNPARSEABLE
    })
    void aDialectRelationAloneMintsNoTableAndStaysIncomplete(String sql) throws IOException {
        var indexed = index("select", sql);

        assertThat(indexed.tableIds()).isEmpty();
        assertThat(indexed.from(id())).isEmpty();
        assertIncompleteFallback(indexed, false);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "SELECT o.id FROM orders o, ROWS FROM (unnest(o.tags)) AS t(tag), items i JOIN audit a ON a.id = i.id",
            "SELECT o.id FROM orders o JOIN ROWS FROM (unnest(o.tags)) AS t(tag) ON true JOIN items i ON true JOIN audit a ON true"
    })
    void relationsAroundARefusedRowsFromStillRecover(String sql) throws IOException {
        var indexed = index("select", sql);

        assertThat(roles(indexed)).containsExactlyInAnyOrder(read("ORDERS"), read("ITEMS"), read("AUDIT"));
        assertThat(indexed.tableIds()).containsExactlyInAnyOrder(table("ORDERS"), table("ITEMS"), table("AUDIT"));
        assertIncompleteFallback(indexed, true);
    }

    @Test
    void relationsAroundARefusedDb2DataChangeReferenceStillRecover() throws IOException {
        var indexed = index("select", "SELECT n.id FROM NEW TABLE (INSERT INTO audit (id) VALUES (1)) n"
                + " JOIN orders o ON true JOIN items i ON true");

        assertThat(roles(indexed)).containsExactlyInAnyOrder(read("ORDERS"), read("ITEMS"));
        assertIncompleteFallback(indexed, true);
    }

    @Test
    void twoDistinctDialectRelationsInOneStatementAreBothRefused() throws IOException {
        var indexed = index("select", "SELECT o.id FROM orders o JOIN ROWS FROM (f(o.id)) AS r(x) ON true"
                + " JOIN NEW TABLE (INSERT INTO audit (id) VALUES (1)) AS n ON true");

        assertThat(roles(indexed)).containsExactly(read("ORDERS"));
        assertIncompleteFallback(indexed, true);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "UPDATE LOW_PRIORITY orders SET status = 1",
            "UPDATE IGNORE orders SET status = 1",
            "UPDATE low_priority orders SET status = 1",
            "UPDATE Ignore \"orders\" SET status = 1",
            "UPDATE LOW_PRIORITY IGNORE orders SET status = 1",
            "UPDATE IGNORE orders o SET status = 1"
    })
    void anAmbiguousUpdateModifierWritesNothing(String sql) throws IOException {
        var indexed = index("update", sql + UNPARSEABLE);

        assertThat(indexed.tableIds()).isEmpty();
        assertThat(indexed.from(id())).isEmpty();
        assertIncompleteFallback(indexed, false);
    }

    @Test
    void aParsedUpdateModifierKeepsItsParserRole() throws IOException {
        var indexed = index("update", "UPDATE LOW_PRIORITY orders SET status = 1 WHERE id = 1");

        assertThat(indexed.from(id())).extracting(Link::type, Link::targetId, Link::confidence)
                .containsExactly(tuple("writes", table("ORDERS"), Confidence.INFERRED));
        assertThat(analysis(indexed.artifact(id()))).containsEntry("coverage", "COMPLETE");
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "SELECT id FROM rows|ROWS",
            "SELECT id FROM rows r JOIN rows_archive x ON x.id = r.id|ROWS;ROWS_ARCHIVE",
            "SELECT id FROM new|NEW",
            "SELECT id FROM final f|FINAL",
            "SELECT id FROM old, other|OLD;OTHER"
    })
    void legitimateTablesWithDialectSpellingsStillRecover(String sql, String tables) throws IOException {
        var indexed = index("select", sql + UNPARSEABLE);

        // FR-004: exactly the 0.2.4 roles (checked against f708ff7a2's analyzer in the diff-gate fold).
        assertThat(roles(indexed)).containsExactlyInAnyOrderElementsOf(
                java.util.Arrays.stream(tables.split(";")).map(MyBatisDialectTokenFallbackTest::read).toList());
        assertIncompleteFallback(indexed, true);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "UPDATE ignore SET status = 1|IGNORE",
            "UPDATE low_priority SET status = 1|LOW_PRIORITY",
            "UPDATE ignore AS i SET status = 1|IGNORE"
    })
    void legitimateUpdateTargetsWithModifierSpellingsStillRecover(String sql, String table) throws IOException {
        var indexed = index("update", sql + UNPARSEABLE);

        assertThat(roles(indexed)).containsExactly(tuple("writes", table(table)));
        assertIncompleteFallback(indexed, true);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "select|SELECT x FROM \"ROWS\" FROM (generate_series(1, 3)) AS t(x)",
            "select|SELECT id FROM \"NEW\" TABLE (INSERT INTO audit (id) VALUES (1))",
            "update|UPDATE \"LOW_PRIORITY\" orders SET status = 1" + UNPARSEABLE,
            "update|UPDATE \"IGNORE\" orders SET status = 1" + UNPARSEABLE,
            "select|SELECT id FROM s.rows" + UNPARSEABLE,
            "update|UPDATE s.ignore SET status = 1" + UNPARSEABLE
    })
    void delimitedOrQualifiedSpellingsAreNeverReadAsKeywords(String tag, String sql) throws IOException {
        var indexed = index(tag, sql);

        assertThat(roles(indexed)).as("pinned 0.2.4 outcome for %s", sql)
                .containsExactlyElementsOf(QuotedPins.expected(sql));
    }

    private MyBatisSql420Fixture.Index index(String tag, String sql) throws IOException {
        var fixture = new MyBatisSql420Fixture(project);
        fixture.mapper("DialectMapper.xml", "sample.Dialect",
                "<" + tag + " id=\"q\">" + sql.replace("<", "&lt;") + "</" + tag + ">\n");
        return fixture.index();
    }

    private static String id() {
        return statementId("sample.Dialect", "q");
    }

    private static String table(String name) {
        return tableId("@missing", "@missing", "u:" + name);
    }

    private static Tuple read(String name) {
        return tuple("reads", table(name));
    }

    private static List<Tuple> roles(MyBatisSql420Fixture.Index indexed) {
        return indexed.from(id()).stream().map(link -> tuple(link.type(), link.targetId())).toList();
    }

    private static void assertIncompleteFallback(MyBatisSql420Fixture.Index indexed, boolean emitted) {
        assertThat(analysis(indexed.artifact(id()))).containsEntry("coverage", "INCOMPLETE")
                .containsEntry("reasonCodes", List.of("parse_error"));
        assertThat(indexed.diagnosticsFor(id())).extracting(Diagnostic::code,
                        diagnostic -> diagnostic.details().get("reason"),
                        diagnostic -> diagnostic.details().get("targetEmitted"))
                .containsExactlyInAnyOrder(tuple("mybatis.dynamic_sql_unresolved", "parse_error", emitted),
                        tuple("mybatis.sql_fallback", "parse_error", emitted));
        assertThat(indexed.from(id())).allSatisfy(link -> assertThat(link.confidence()).isEqualTo(Confidence.HEURISTIC));
    }

    /** The 0.2.4 outcome for each delimited or qualified spelling, captured in the RED run (evidence/red.txt). */
    private static final class QuotedPins {
        private static final Map<String, List<Tuple>> PINS = Map.of(
                "SELECT x FROM \"ROWS\" FROM (generate_series(1, 3)) AS t(x)",
                List.of(tuple("reads", tableId("@missing", "@missing", "q:ROWS"))),
                "SELECT id FROM \"NEW\" TABLE (INSERT INTO audit (id) VALUES (1))",
                List.of(tuple("reads", tableId("@missing", "@missing", "q:NEW"))),
                "UPDATE \"LOW_PRIORITY\" orders SET status = 1" + UNPARSEABLE,
                List.of(tuple("writes", tableId("@missing", "@missing", "q:LOW_PRIORITY"))),
                "UPDATE \"IGNORE\" orders SET status = 1" + UNPARSEABLE,
                List.of(tuple("writes", tableId("@missing", "@missing", "q:IGNORE"))),
                "SELECT id FROM s.rows" + UNPARSEABLE, List.of(tuple("reads", tableId("@missing", "u:S", "u:ROWS"))),
                "UPDATE s.ignore SET status = 1" + UNPARSEABLE,
                List.of(tuple("writes", tableId("@missing", "u:S", "u:IGNORE"))));

        static List<Tuple> expected(String sql) {
            assertThat(PINS).as("pin for %s", sql).containsKey(sql);
            return PINS.get(sql);
        }
    }
}
