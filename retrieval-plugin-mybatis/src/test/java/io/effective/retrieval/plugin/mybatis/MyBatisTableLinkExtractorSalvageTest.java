package io.effective.retrieval.plugin.mybatis;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.Link;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 247 — per-reference salvage (A1). Exercises the {@link MyBatisTableLinkExtractor} +
 * {@link MyBatisTableSalvage} path with exact id/type/confidence/diagnostic assertions across
 * US1 (literal), US2 (dynamic-shaped, comma-join, CTE, schema-prefix) and US3 (table-position
 * {@code ${}} residue, include all-or-nothing, residue cardinality).
 *
 * <p>M-1: every statement fixture here sets the {@code sql} field EXPLICITLY (the extractor falls
 * back to {@code searchableText()} when {@code sql} is absent, which would silently change what is
 * salvaged). The {@link #statement} builder REQUIRES an explicit {@code sql} value.
 */
class MyBatisTableLinkExtractorSalvageTest {

    private final MyBatisTableLinkExtractor extractor = new MyBatisTableLinkExtractor();

    // ---- US1 / C1 / C8 — literal -> INFERRED ----

    @Test
    void literalInsertYieldsSingleWritesLinkInferred() {
        Artifact stmt = statement("insertAccount", "insert",
                "insert into account (id, name) values (#{id}, #{name})", null, false);

        List<Link> links = extractor.extract(List.of(stmt));

        assertThat(links).singleElement().satisfies(link -> {
            assertThat(link.type()).isEqualTo("writes");
            assertThat(link.targetId())
                    .isEqualTo("db.table:catalog=@missing;schema=@missing;table=u:ACCOUNT");
            assertThat(link.confidence()).isEqualTo(Confidence.INFERRED);
        });
        assertThat(extractor.diagnostics(List.of(stmt))).isEmpty();
    }

    @Test
    void literalSelectYieldsSingleReadsLinkInferred() {
        Artifact stmt = statement("selectAccount", "select", "select id, name from account", null, false);

        List<Link> links = extractor.extract(List.of(stmt));

        assertThat(links).singleElement().satisfies(link -> {
            assertThat(link.type()).isEqualTo("reads");
            assertThat(link.targetId())
                    .isEqualTo("db.table:catalog=@missing;schema=@missing;table=u:ACCOUNT");
            assertThat(link.confidence()).isEqualTo(Confidence.INFERRED);
        });
        assertThat(extractor.diagnostics(List.of(stmt))).isEmpty();
    }

    // ---- US2 / C2 — dynamic-XML-wrapped literal -> HEURISTIC, no diagnostic ----

    @Test
    void dynamicWrappedSelectSalvagesHeuristicWithoutDiagnostic() {
        // Mirror the persisted artifact: sql is tag-stripped, but the upstream extractor stamped
        // unsupportedReason="unsupported_statement_shape" because an <if> was present (C-1).
        Artifact stmt = statement("selectCustomer", "select",
                "select * from customer where active = #{active}", "unsupported_statement_shape", false);

        List<Link> links = extractor.extract(List.of(stmt));

        assertThat(links).singleElement().satisfies(link -> {
            assertThat(link.type()).isEqualTo("reads");
            assertThat(link.targetId())
                    .isEqualTo("db.table:catalog=@missing;schema=@missing;table=u:CUSTOMER");
            assertThat(link.confidence()).isEqualTo(Confidence.HEURISTIC);
            assertThat(link.evidence()).singleElement().satisfies(ev ->
                    assertThat(ev.reason()).contains("salvaged"));
        });
        assertThat(extractor.diagnostics(List.of(stmt))).isEmpty();
    }

    // ---- US2 / C3 — comma-join split ----

    @Test
    void commaJoinSplitsIntoOneReadsLinkPerTable() {
        Artifact stmt = statement("selectJoin", "select",
                "select o.id from orders o, line_item li where o.id = li.order_id", null, true);

        List<Link> links = extractor.extract(List.of(stmt));

        assertThat(links).extracting(Link::targetId).containsExactlyInAnyOrder(
                "db.table:catalog=@missing;schema=@missing;table=u:ORDERS",
                "db.table:catalog=@missing;schema=@missing;table=u:LINE_ITEM");
        assertThat(links).allSatisfy(link -> {
            assertThat(link.type()).isEqualTo("reads");
            // comma-join is a dynamic shape -> HEURISTIC.
            assertThat(link.confidence()).isEqualTo(Confidence.HEURISTIC);
        });
        assertThat(extractor.diagnostics(List.of(stmt))).isEmpty();
    }

    // ---- US2 / C6 — UPDATE/DELETE with dynamic set/where ----

    @Test
    void updateWithDynamicSetWritesAccount() {
        Artifact stmt = statement("updateAccount", "update",
                "update account set name = #{name}", "unsupported_statement_shape", false);

        assertThat(extractor.extract(List.of(stmt))).singleElement().satisfies(link -> {
            assertThat(link.type()).isEqualTo("writes");
            assertThat(link.targetId())
                    .isEqualTo("db.table:catalog=@missing;schema=@missing;table=u:ACCOUNT");
            assertThat(link.confidence()).isEqualTo(Confidence.HEURISTIC);
        });
        assertThat(extractor.diagnostics(List.of(stmt))).isEmpty();
    }

    @Test
    void deleteWithDynamicWhereWritesAccount() {
        Artifact stmt = statement("deleteAccount", "delete",
                "delete from account", "unsupported_statement_shape", false);

        assertThat(extractor.extract(List.of(stmt))).singleElement().satisfies(link -> {
            assertThat(link.type()).isEqualTo("writes");
            assertThat(link.targetId())
                    .isEqualTo("db.table:catalog=@missing;schema=@missing;table=u:ACCOUNT");
        });
        assertThat(extractor.diagnostics(List.of(stmt))).isEmpty();
    }

    // ---- US2 / C12 — CTE must not mint the CTE name ----

    @Test
    void cteDefinitionNameIsNotMinted() {
        Artifact stmt = statement("selectCte", "select",
                "WITH cte AS (select 1 as x) SELECT x FROM real_table", null, false);

        List<Link> links = extractor.extract(List.of(stmt));

        assertThat(links).extracting(Link::targetId).containsExactly(
                "db.table:catalog=@missing;schema=@missing;table=u:REAL_TABLE");
        assertThat(links).extracting(Link::targetId)
                .noneMatch(id -> id.contains("table=u:CTE"));
        assertThat(extractor.diagnostics(List.of(stmt))).isEmpty();
    }

    // ---- US2 / C13 — conditional schema prefix (H-1) ----

    @Test
    void conditionalSchemaPrefixMintsQualifiedHeuristic() {
        // After tag-strip the persisted sql is "SELECT * FROM ARCHIVE.ORDERS"; the <if> made the
        // upstream extractor stamp unsupported_statement_shape -> HEURISTIC, accepted-but-noisy.
        Artifact stmt = statement("selectArchive", "select",
                "SELECT * FROM ARCHIVE.ORDERS", "unsupported_statement_shape", false);

        assertThat(extractor.extract(List.of(stmt))).singleElement().satisfies(link -> {
            assertThat(link.type()).isEqualTo("reads");
            assertThat(link.targetId())
                    .isEqualTo("db.table:catalog=@missing;schema=u:ARCHIVE;table=u:ORDERS");
            assertThat(link.confidence()).isEqualTo(Confidence.HEURISTIC);
        });
        assertThat(extractor.diagnostics(List.of(stmt))).isEmpty();
    }

    // ---- US3 / C4 — table-position ${} -> residue, no link ----

    @Test
    void tablePositionMacroYieldsNoLinkAndOneDiagnostic() {
        Artifact stmt = statement("selectAudit", "select",
                "select * from ${tablePrefix}_audit", null, false);

        assertThat(extractor.extract(List.of(stmt))).isEmpty();
        assertThat(extractor.diagnostics(List.of(stmt))).singleElement().satisfies(diagnostic -> {
            assertThat(diagnostic.code()).isEqualTo("mybatis.dynamic_sql_unresolved");
            assertThat(diagnostic.affectedArtifactIds()).containsExactly(stmt.id());
            assertThat(diagnostic.details())
                    .containsEntry("reason", "dynamic_table_substitution");
        });
    }

    // ---- US3 / C5 — partial salvage: literal + table-position macro ----

    @Test
    void partialSalvageKeepsLiteralAndDiagnosesMacro() {
        Artifact stmt = statement("partial", "select",
                "select * from account a join ${dyn}_x d on a.id = d.id", null, false);

        List<Link> links = extractor.extract(List.of(stmt));

        assertThat(links).extracting(Link::targetId).containsExactly(
                "db.table:catalog=@missing;schema=@missing;table=u:ACCOUNT");
        assertThat(extractor.diagnostics(List.of(stmt))).singleElement().satisfies(diagnostic ->
                assertThat(diagnostic.code()).isEqualTo("mybatis.dynamic_sql_unresolved"));
    }

    // ---- US3 / FR-006 — ${} only in predicate must not suppress literal ----

    @Test
    void macroInPredicatePositionDoesNotSuppressLiteralOrDiagnose() {
        Artifact stmt = statement("predicateMacro", "select",
                "select * from account where col = ${val}", null, false);

        assertThat(extractor.extract(List.of(stmt))).singleElement().satisfies(link ->
                assertThat(link.targetId())
                        .isEqualTo("db.table:catalog=@missing;schema=@missing;table=u:ACCOUNT"));
        assertThat(extractor.diagnostics(List.of(stmt))).isEmpty();
    }

    // ---- US3 / C15 — residue cardinality ----

    @Test
    void twoDistinctTablePositionMacrosEmitTwoDiagnostics() {
        Artifact stmt = statement("twoMacros", "select",
                "select * from ${a}_t x join ${b}_t y on x.id = y.id", null, false);

        assertThat(extractor.extract(List.of(stmt))).isEmpty();
        assertThat(extractor.diagnostics(List.of(stmt))).hasSize(2)
                .allSatisfy(diagnostic ->
                        assertThat(diagnostic.code()).isEqualTo("mybatis.dynamic_sql_unresolved"));
    }

    @Test
    void repeatedSameTablePositionMacroEmitsOneDiagnostic() {
        Artifact stmt = statement("repeatMacro", "select",
                "select * from ${a}_t x join ${a}_t y on x.id = y.id", null, false);

        assertThat(extractor.extract(List.of(stmt))).isEmpty();
        assertThat(extractor.diagnostics(List.of(stmt))).hasSize(1);
    }

    // ---- H1 — table-valued / set-returning function calls in FROM/JOIN must NOT mint ----

    @Test
    void unnestFunctionInFromMintsNoTable() {
        Artifact stmt = statement("unnestFrom", "select",
                "select t.x from unnest(my_array) t", null, false);

        assertThat(extractor.extract(List.of(stmt))).isEmpty();
        assertThat(extractor.diagnostics(List.of(stmt))).isEmpty();
    }

    @Test
    void generateSeriesFunctionInFromMintsNoTable() {
        Artifact stmt = statement("genSeriesFrom", "select",
                "select g from generate_series(1,10) g", null, false);

        assertThat(extractor.extract(List.of(stmt))).isEmpty();
    }

    @Test
    void jsonTableFunctionInFromMintsNoTable() {
        Artifact stmt = statement("jsonTableFrom", "select",
                "select jt.* from json_table(data,'$') jt", null, false);

        assertThat(extractor.extract(List.of(stmt))).isEmpty();
    }

    @Test
    void schemaQualifiedFunctionInFromMintsNoTable() {
        Artifact stmt = statement("schemaFuncFrom", "select",
                "select f.* from schema.func(1) f", null, false);

        assertThat(extractor.extract(List.of(stmt))).isEmpty();
    }

    @Test
    void bareDualPseudoTableMintsNoTable() {
        Artifact stmt = statement("dualSelect", "select",
                "select 1 from dual", null, false);

        assertThat(extractor.extract(List.of(stmt))).isEmpty();
    }

    @Test
    void realTableBesideCommaFunctionStillMints() {
        // Positive control: a function ref in a FROM comma-list must not suppress a real table.
        Artifact stmt = statement("realPlusFunc", "select",
                "select * from real_table r, unnest(r.arr) u", null, true);

        assertThat(extractor.extract(List.of(stmt))).extracting(Link::targetId).containsExactly(
                "db.table:catalog=@missing;schema=@missing;table=u:REAL_TABLE");
    }

    @Test
    void functionInJoinPositionMintsNoTableButRealJoinTableMints() {
        // FROM real_table joined to a table-valued function: the real table mints, the function does not.
        Artifact stmt = statement("joinFunc", "select",
                "select * from real_table r join unnest(r.arr) u on true", null, false);

        assertThat(extractor.extract(List.of(stmt))).extracting(Link::targetId).containsExactly(
                "db.table:catalog=@missing;schema=@missing;table=u:REAL_TABLE");
    }

    // ---- M1 — <select> must not scan write-anchors (MERGE … UPDATE SET …) ----

    @Test
    void selectWithEmbeddedMergeUpdateSetMintsNoWritePhantom() {
        Artifact stmt = statement("selectMerge", "select",
                "select * from account a where exists "
                        + "(merge into target t using src s on (t.id = s.id) "
                        + "when matched then update set t.v = s.v)", null, false);

        List<Link> links = extractor.extract(List.of(stmt));

        // The select reads 'account'; no write phantom (no SET/TARGET writes link), no 'writes' at all.
        assertThat(links).allSatisfy(link -> assertThat(link.type()).isEqualTo("reads"));
        assertThat(links).extracting(Link::targetId).noneMatch(id -> id.contains("table=u:SET"));
        assertThat(links).extracting(Link::targetId)
                .contains("db.table:catalog=@missing;schema=@missing;table=u:ACCOUNT");
    }

    // ---- US3 / C14 — cross-file include all-or-nothing (M-3) ----

    @Test
    void crossFileIncludeBailsWholeStatementEvenWithLiteral() {
        Artifact stmt = statement("includeResidue", "select",
                "select * from account a <include refid=\"other.Cols\"/>", null, false);

        assertThat(extractor.extract(List.of(stmt))).isEmpty();
        assertThat(extractor.diagnostics(List.of(stmt))).singleElement().satisfies(diagnostic -> {
            assertThat(diagnostic.code()).isEqualTo("mybatis.dynamic_sql_unresolved");
            assertThat(diagnostic.details()).containsEntry("reason", "cross_file_include");
        });
    }

    /**
     * Build a {@code mybatis.statement} artifact with an EXPLICIT {@code sql} field (M-1). The
     * {@code unsupportedReason} mirrors the upstream stamp (null for fully-literal/comma-join, since
     * the upstream extractor only stamps when a DYNAMIC XML element is present). {@code statementKind}
     * supplies link direction.
     */
    private static Artifact statement(String name, String kind, String sql, String unsupportedReason,
            boolean ignored) {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("sql", sql);
        fields.put("statementKind", kind);
        if (unsupportedReason != null) {
            fields.put("unsupportedReason", unsupportedReason);
        }
        Evidence evidence = new Evidence("mybatis", "src/main/resources/AccountMapper.xml", 1, 3, sql,
                "Mapper statement", Confidence.EXACT);
        return new Artifact("mybatis.statement:AccountMapper." + name, "mybatis.statement", "root", name,
                "AccountMapper." + name, "Mapper statement " + name, sql,
                "src/main/resources/AccountMapper.xml", Map.copyOf(fields), "mybatis", "artifacts-1",
                List.of(evidence));
    }
}
