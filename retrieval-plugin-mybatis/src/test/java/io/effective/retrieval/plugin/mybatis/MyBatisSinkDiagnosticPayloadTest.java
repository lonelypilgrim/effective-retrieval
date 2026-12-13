package io.effective.retrieval.plugin.mybatis;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.Evidence;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 247 — completeness of the {@code mybatis.dynamic_sql_unresolved} diagnostic payload and the
 * include-residue reason variants routed through the shared {@link MyBatisTableSalvage} helper, plus
 * the self-describing shape of the minted {@code db.table} node (qualifiedName / searchableText /
 * description / per-component identity fields). These behaviors are observable through the public
 * extractor / factory surface and were not asserted by the scenario tests.
 */
class MyBatisSinkDiagnosticPayloadTest {

    private final MyBatisTableLinkExtractor extractor = new MyBatisTableLinkExtractor();

    // ---- diagnostic payload completeness (table-position ${}) ----

    @Test
    void tablePositionMacroDiagnosticCarriesFullLocatedPayload() {
        Artifact stmt = statement("auditSelect", "select", "select * from ${prefix}_audit", null, null);

        Diagnostic diagnostic = extractor.diagnostics(List.of(stmt)).getFirst();

        assertThat(diagnostic.code()).isEqualTo("mybatis.dynamic_sql_unresolved");
        assertThat(diagnostic.severity()).isEqualTo(DiagnosticSeverity.WARN);
        assertThat(diagnostic.producer()).isEqualTo("mybatis");
        assertThat(diagnostic.sourceLocation()).isEqualTo("src/main/resources/M.xml");
        assertThat(diagnostic.recommendedAction()).isEqualTo("Add a manual link or profile hint");
        assertThat(diagnostic.affectedArtifactIds()).containsExactly(stmt.id());
        assertThat(diagnostic.details())
                .containsEntry("reason", "dynamic_table_substitution")
                .containsEntry("statementId", stmt.id())
                .containsEntry("statementKind", "select")
                .containsEntry("sourcePath", "src/main/resources/M.xml")
                .containsEntry("lineStart", 7)
                .containsEntry("lineEnd", 9)
                .containsEntry("targetEmitted", false)
                // no include in this statement -> includeRefId must be absent.
                .doesNotContainKey("includeRefId");
    }

    @Test
    void includeResidueDiagnosticSurfacesIncludeRefIdWhenPresent() {
        // The statement carries an includeRefId field (the persisted include) -> diagnostic echoes it.
        Artifact stmt = statement("includeStmt", "select",
                "select * from account a <include refid=\"other.Cols\"/>", null, "other.Cols");

        Diagnostic diagnostic = extractor.diagnostics(List.of(stmt)).getFirst();

        assertThat(diagnostic.details())
                .containsEntry("reason", "cross_file_include")
                .containsEntry("includeRefId", "other.Cols")
                .containsEntry("targetEmitted", false);
    }

    // ---- include reason variants via the salvage path (all-or-nothing bail) ----

    @Test
    void missingRefidIncludeBailsWithMissingIncludeReason() {
        Artifact stmt = statement("missingRefid", "select",
                "select * from account a <include/>", null, null);

        assertThat(extractor.extract(List.of(stmt))).isEmpty();
        assertThat(extractor.diagnostics(List.of(stmt))).singleElement().satisfies(d ->
                assertThat(d.details()).containsEntry("reason", "missing_include"));
    }

    @Test
    void dynamicRefidIncludeBailsWithDynamicIncludeReason() {
        Artifact stmt = statement("dynamicRefid", "select",
                "select * from account a <include refid=\"${frag}\"/>", null, null);

        assertThat(extractor.extract(List.of(stmt))).isEmpty();
        assertThat(extractor.diagnostics(List.of(stmt))).singleElement().satisfies(d ->
                assertThat(d.details()).containsEntry("reason", "dynamic_include"));
    }

    @Test
    void localRefidIncludeBailsWithMissingIncludeReason() {
        // A same-file refid (no dot, not a ${}) is still unresolved at this layer -> missing_include.
        Artifact stmt = statement("localRefid", "select",
                "select * from account a <include refid=\"SharedCols\"/>", null, null);

        assertThat(extractor.extract(List.of(stmt))).isEmpty();
        assertThat(extractor.diagnostics(List.of(stmt))).singleElement().satisfies(d ->
                assertThat(d.details()).containsEntry("reason", "missing_include"));
    }

    // ---- whole-statement upstream bail reasons are honored (not salvaged) ----

    @Test
    void stampedDynamicTableSubstitutionReasonBailsWholeStatement() {
        // Even though the sql contains a literal `account`, an upstream-stamped dynamic_table_substitution
        // reason bails the whole statement (no partial salvage) and emits one diagnostic.
        Artifact stmt = statement("stampedBail", "select",
                "select * from account", "dynamic_table_substitution", null);

        assertThat(extractor.extract(List.of(stmt))).isEmpty();
        assertThat(extractor.diagnostics(List.of(stmt))).singleElement().satisfies(d ->
                assertThat(d.details()).containsEntry("reason", "dynamic_table_substitution"));
    }

    // ---- minted node self-describing shape ----

    @Test
    void mintedQualifiedTableNodeCarriesQualifiedNameSearchTextAndComponentFields() {
        Artifact stmt = statement("qualifiedSelect", "select",
                "select * from sales.orders", null, null);

        Artifact table = MyBatisTableArtifactFactory.tablesFromStatements(List.of(stmt)).getFirst();

        assertThat(table.id()).isEqualTo("db.table:catalog=@missing;schema=u:SALES;table=u:ORDERS");
        // name/qualifiedName preserve the ORIGINAL casing of the components; the id uses normalized.
        assertThat(table.name()).isEqualTo("orders");
        assertThat(table.qualifiedName()).isEqualTo("sales.orders");
        assertThat(table.summary()).isEqualTo("Database table sales.orders");
        assertThat(table.searchableText()).contains("orders").contains("sales.orders");
        assertThat(table.fields())
                .containsEntry("tableProvenance", "mybatis.sql")
                .containsEntry("tableOriginal", "orders")
                .containsEntry("tableNormalized", "ORDERS")
                .containsEntry("schemaOriginal", "sales")
                .containsEntry("schemaNormalized", "SALES")
                .containsEntry("qualifierSource", "mybatis.sql");
    }

    @Test
    void sameTableAcrossManyStatementsMintsExactlyOneNode() {
        Artifact insert = statement("ins", "insert", "insert into account (id) values (#{id})", null, null);
        Artifact select = statement("sel", "select", "select id from account", null, null);
        Artifact update = statement("upd", "update", "update account set x = #{x}", null, null);

        List<Artifact> tables = MyBatisTableArtifactFactory.tablesFromStatements(
                List.of(insert, select, update));

        assertThat(tables).singleElement().satisfies(t ->
                assertThat(t.id()).isEqualTo("db.table:catalog=@missing;schema=@missing;table=u:ACCOUNT"));
    }

    @Test
    void noStatementsMintNoTablesAndNoDiagnostics() {
        assertThat(MyBatisTableArtifactFactory.tablesFromStatements(List.of())).isEmpty();
        assertThat(extractor.extract(List.of())).isEmpty();
        assertThat(extractor.diagnostics(List.of())).isEmpty();
    }

    private static Artifact statement(String name, String kind, String sql, String unsupportedReason,
            String includeRefId) {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("sql", sql);
        fields.put("statementKind", kind);
        if (unsupportedReason != null) {
            fields.put("unsupportedReason", unsupportedReason);
        }
        if (includeRefId != null) {
            fields.put("includeRefId", includeRefId);
        }
        Evidence evidence = new Evidence("mybatis", "src/main/resources/M.xml", 7, 9, sql,
                "Mapper statement", Confidence.EXACT);
        return new Artifact("mybatis.statement:M." + name, "mybatis.statement", "root", name,
                "M." + name, "Mapper statement " + name, sql, "src/main/resources/M.xml",
                Map.copyOf(fields), "mybatis", "artifacts-1", List.of(evidence));
    }
}
