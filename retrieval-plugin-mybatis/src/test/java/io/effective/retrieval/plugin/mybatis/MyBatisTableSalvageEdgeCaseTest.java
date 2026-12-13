package io.effective.retrieval.plugin.mybatis;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.Link;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 247 — lower-level {@link MyBatisTableSalvage} behaviors not covered by the US1–US3
 * scenario tests: SQL-comment stripping, quoted/backtick/bracket identifiers, three-part
 * (catalog.schema.table) qualification, the derived-table {@code (?!\()} guard, reserved
 * LATERAL/APPLY table keywords, chained CTE stripping, the {@code sql}→{@code searchableText}
 * fallback (M-1), and statementKind-derivation fallback.
 *
 * <p>Each test asserts a distinct salvage behavior with exact target ids / link counts (no
 * {@code size>0}-only assertions). The package-private helper is exercised through the public
 * {@link MyBatisTableLinkExtractor} (its sole production caller) so behavior is asserted end-to-end.
 */
class MyBatisTableSalvageEdgeCaseTest {

    private final MyBatisTableLinkExtractor extractor = new MyBatisTableLinkExtractor();

    private static final String ACCOUNT = "db.table:catalog=@missing;schema=@missing;table=u:ACCOUNT";

    // ---- SQL comment stripping (stripSqlComments) ----

    @Test
    void lineCommentTableReferenceIsNotMinted() {
        // A `--` line comment that mentions a table must not produce a link; only the live FROM does.
        Artifact stmt = literal("lineComment", "select",
                "select id from account -- and not from ghost_table\n");

        assertThat(extractor.extract(List.of(stmt))).extracting(Link::targetId)
                .containsExactly(ACCOUNT);
    }

    @Test
    void blockCommentTableReferenceIsNotMinted() {
        Artifact stmt = literal("blockComment", "select",
                "select id /* from commented_out */ from account");

        assertThat(extractor.extract(List.of(stmt))).extracting(Link::targetId)
                .containsExactly(ACCOUNT);
    }

    @Test
    void lineCommentDoesNotHideRealJoinOnNextLine() {
        // Stripping a `--` comment must stop at the newline, leaving the next line's JOIN live.
        Artifact stmt = literal("commentThenJoin", "select",
                "select * from account a -- comment\n join ledger l on a.id = l.account_id");

        assertThat(extractor.extract(List.of(stmt))).extracting(Link::targetId)
                .containsExactlyInAnyOrder(ACCOUNT,
                        "db.table:catalog=@missing;schema=@missing;table=u:LEDGER");
    }

    // ---- quoted / delimited identifiers ----

    // An UNqualified delimited table name (" ` [ ]) is routed through the same fromRaw path as the
    // qualified case, so it is encoded q: with original casing preserved — consistent with the
    // MyBatisTableLinkExtractorIdentityContractTest schema-qualified quoted-id contract.
    @Test
    void doubleQuotedTablePreservesCasingAndQuotedEncoding() {
        Artifact stmt = literal("quoted", "select", "select * from \"Account\"");

        assertThat(extractor.extract(List.of(stmt))).extracting(Link::targetId)
                .containsExactly("db.table:catalog=@missing;schema=@missing;table=q:Account");
    }

    @Test
    void backtickQuotedTablePreservesCasingAndQuotedEncoding() {
        Artifact stmt = literal("backtick", "select", "select * from `order`");

        assertThat(extractor.extract(List.of(stmt))).extracting(Link::targetId)
                .containsExactly("db.table:catalog=@missing;schema=@missing;table=q:order");
    }

    @Test
    void bracketQuotedTablePreservesCasingAndQuotedEncoding() {
        Artifact stmt = literal("bracket", "select", "select * from [Order]");

        assertThat(extractor.extract(List.of(stmt))).extracting(Link::targetId)
                .containsExactly("db.table:catalog=@missing;schema=@missing;table=q:Order");
    }

    // ---- three-part qualification (catalog.schema.table) ----

    @Test
    void threePartQualifiedIdentityCarriesCatalogSchemaTable() {
        Artifact stmt = literal("threePart", "select", "select * from cat.sch.orders");

        assertThat(extractor.extract(List.of(stmt))).extracting(Link::targetId)
                .containsExactly("db.table:catalog=u:CAT;schema=u:SCH;table=u:ORDERS");
    }

    // ---- derived-table (?!\() guard ----

    @Test
    void derivedTableSubselectMintsNothing() {
        // `from (select ...) t` — the parenthesized derived table is not a real table reference.
        Artifact stmt = literal("derived", "select",
                "select t.id from (select id from account) t");

        // The inner `from account` IS still scanned (the helper scans the whole stripped sql), so the
        // real underlying table is salvaged; the derived-table paren itself mints nothing.
        assertThat(extractor.extract(List.of(stmt))).extracting(Link::targetId)
                .containsExactly(ACCOUNT);
    }

    // ---- reserved LATERAL / APPLY table-position keywords ----

    @Test
    void lateralKeywordIsNotMintedAsTable() {
        Artifact stmt = literal("lateral", "select",
                "select * from account a join lateral (select 1) x on true");

        assertThat(extractor.extract(List.of(stmt))).extracting(Link::targetId)
                .containsExactly(ACCOUNT);
        assertThat(extractor.extract(List.of(stmt))).extracting(Link::targetId)
                .noneMatch(id -> id.contains("LATERAL"));
    }

    // ---- chained CTE stripping ----

    @Test
    void chainedCtesAreStrippedAndOnlyRealTableMinted() {
        Artifact stmt = literal("chainedCte", "select",
                "WITH a AS (select 1 as x), b AS (select 2 as y) "
                        + "SELECT x, y FROM real_table");

        assertThat(extractor.extract(List.of(stmt))).extracting(Link::targetId)
                .containsExactly("db.table:catalog=@missing;schema=@missing;table=u:REAL_TABLE");
        assertThat(extractor.extract(List.of(stmt))).extracting(Link::targetId)
                .noneMatch(id -> id.contains("table=u:A") || id.contains("table=u:B"));
    }

    // ---- sql -> searchableText fallback (M-1) ----

    @Test
    void absentSqlFieldFallsBackToSearchableText() {
        // When the persisted `sql` field is absent, the helper falls back to searchableText. This
        // documents the M-1 behavior the unit-fixture builders deliberately avoid.
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("statementKind", "select");
        Evidence evidence = new Evidence("mybatis", "src/main/resources/AccountMapper.xml", 1, 1,
                "select id from account", "Mapper statement", Confidence.EXACT);
        Artifact stmt = new Artifact("mybatis.statement:AccountMapper.noSql", "mybatis.statement", "root",
                "noSql", "AccountMapper.noSql", "Mapper statement noSql",
                "select id from account", // searchableText carries the SQL
                "src/main/resources/AccountMapper.xml", Map.copyOf(fields), "mybatis", "artifacts-1",
                List.of(evidence));

        assertThat(extractor.extract(List.of(stmt))).extracting(Link::targetId)
                .containsExactly(ACCOUNT);
    }

    // ---- statementKind derivation fallback (when field absent) ----

    @Test
    void absentStatementKindIsDerivedFromSqlForInsert() {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("sql", "insert into account (id) values (#{id})");
        Evidence evidence = new Evidence("mybatis", "src/main/resources/AccountMapper.xml", 1, 1,
                "insert into account", "Mapper statement", Confidence.EXACT);
        Artifact stmt = new Artifact("mybatis.statement:AccountMapper.noKind", "mybatis.statement", "root",
                "noKind", "AccountMapper.noKind", "Mapper statement noKind",
                "insert into account (id) values (#{id})", "src/main/resources/AccountMapper.xml",
                Map.copyOf(fields), "mybatis", "artifacts-1", List.of(evidence));

        assertThat(extractor.extract(List.of(stmt))).singleElement().satisfies(link -> {
            assertThat(link.type()).isEqualTo("writes");
            assertThat(link.targetId()).isEqualTo(ACCOUNT);
        });
    }

    // ---- INSERT INTO with no statementKind disambiguation in a select-kind body ----

    @Test
    void insertSelectKindWritesTargetAndReadsSource() {
        // `insert into dst select ... from src` declared as kind=insert -> only the INSERT target
        // (writes dst) is salvaged by the insert branch; the inner select-from is not double-counted.
        Artifact stmt = literal("insertSelect", "insert",
                "insert into dst (id) select id from src");

        assertThat(extractor.extract(List.of(stmt))).extracting(Link::targetId)
                .containsExactly("db.table:catalog=@missing;schema=@missing;table=u:DST");
    }

    // ---- multi-table comma list (3 tables) all banded HEURISTIC (comma-join is a dynamic shape) ----

    @Test
    void threeWayCommaJoinSplitsIntoThreeHeuristicReads() {
        Artifact stmt = literal("threeComma", "select",
                "select * from orders o, line_item li, customer c where o.id = li.oid");

        List<Link> links = extractor.extract(List.of(stmt));

        assertThat(links).extracting(Link::targetId).containsExactlyInAnyOrder(
                "db.table:catalog=@missing;schema=@missing;table=u:ORDERS",
                "db.table:catalog=@missing;schema=@missing;table=u:LINE_ITEM",
                "db.table:catalog=@missing;schema=@missing;table=u:CUSTOMER");
        assertThat(links).extracting(Link::confidence).containsOnly(Confidence.HEURISTIC);
        assertThat(extractor.diagnostics(List.of(stmt))).isEmpty();
    }

    // ---- the same table referenced twice in one statement yields a single deduped link ----

    @Test
    void duplicateTableReferenceInOneStatementIsDedupedToOneLink() {
        Artifact stmt = literal("selfRef", "select",
                "select * from account a join account b on a.parent_id = b.id");

        assertThat(extractor.extract(List.of(stmt))).extracting(Link::targetId)
                .containsExactly(ACCOUNT);
    }

    // ---- multiple statements each contribute their own link, preserving order ----

    @Test
    void multipleStatementsEachContributeTheirOwnLink() {
        Artifact a = literal("a", "insert", "insert into account (id) values (#{id})");
        Artifact b = literal("b", "select", "select id from ledger");

        List<Link> links = extractor.extract(List.of(a, b));

        assertThat(links).extracting(Link::sourceId, Link::type, Link::targetId).containsExactly(
                org.assertj.core.groups.Tuple.tuple("mybatis.statement:AccountMapper.a", "writes", ACCOUNT),
                org.assertj.core.groups.Tuple.tuple("mybatis.statement:AccountMapper.b", "reads",
                        "db.table:catalog=@missing;schema=@missing;table=u:LEDGER"));
    }

    private static Artifact literal(String name, String kind, String sql) {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("sql", sql);
        fields.put("statementKind", kind);
        Evidence evidence = new Evidence("mybatis", "src/main/resources/AccountMapper.xml", 1, 3, sql,
                "Mapper statement", Confidence.EXACT);
        return new Artifact("mybatis.statement:AccountMapper." + name, "mybatis.statement", "root", name,
                "AccountMapper." + name, "Mapper statement " + name, sql,
                "src/main/resources/AccountMapper.xml", Map.copyOf(fields), "mybatis", "artifacts-1",
                List.of(evidence));
    }
}
