package io.effective.retrieval.plugin.mybatis;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.Evidence;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class MyBatisDynamicSqlDiagnosticTest {
    @Test
    void dynamicTableSubstitutionEmitsReasonAndNoLink() {
        Artifact statement = statement("selectDynamic", "SELECT * FROM ${tenantTable}");
        MyBatisTableLinkExtractor extractor = new MyBatisTableLinkExtractor();

        assertThat(extractor.extract(List.of(statement))).isEmpty();
        assertThat(extractor.diagnostics(List.of(statement))).singleElement().satisfies(diagnostic -> {
            assertThat(diagnostic.code()).isEqualTo("mybatis.dynamic_sql_unresolved");
            assertThat(diagnostic.details()).containsEntry("reason", "dynamic_table_substitution")
                    .containsEntry("statementKind", "select")
                    .containsEntry("statementId", statement.id())
                    .containsEntry("targetEmitted", false);
        });
    }

    @Test
    void missingCrossFileAndDynamicIncludesEmitDistinctReasons() {
        Artifact missing = statement("missingInclude", "SELECT * FROM <include refid=\"MissingTable\"/>");
        Artifact crossFile = statement("crossFileInclude", "SELECT * FROM <include refid=\"other.Table\"/>");
        Artifact dynamic = statement("dynamicInclude", "SELECT * FROM <include refid=\"${tableFragment}\"/>");
        MyBatisTableLinkExtractor extractor = new MyBatisTableLinkExtractor();

        assertThat(extractor.extract(List.of(missing, crossFile, dynamic))).isEmpty();
        List<Diagnostic> diagnostics = extractor.diagnostics(List.of(missing, crossFile, dynamic));
        assertThat(diagnostics).extracting(Diagnostic::details)
                .extracting(details -> details.get("reason"))
                .containsExactly("missing_include", "cross_file_include", "dynamic_include");
        assertThat(diagnostics).allSatisfy(diagnostic ->
                assertThat(diagnostic.details()).containsEntry("targetEmitted", false));
    }

    @Test
    void conditionalSchemaPrefixDynamicXmlSalvagesQualifiedTableAtHeuristic() {
        // Feature 247 (C-1/H-1, FR-006a/FR-006d): the FLIP of the old no-link behavior. Mirror the REAL
        // persisted artifact: sql is tag-stripped to "SELECT * FROM ARCHIVE.ORDERS" and the upstream
        // extractor stamped unsupportedReason="unsupported_statement_shape" (because an <if> was present).
        // The link extractor IGNORES the stamp and salvages the qualified ARCHIVE.ORDERS at HEURISTIC,
        // emitting NO mybatis.dynamic_sql_unresolved diagnostic for this statement.
        Artifact statement = statement("conditionalTable", "SELECT * FROM ARCHIVE.ORDERS",
                "unsupported_statement_shape");
        MyBatisTableLinkExtractor extractor = new MyBatisTableLinkExtractor();

        assertThat(extractor.extract(List.of(statement))).singleElement().satisfies(link -> {
            assertThat(link.type()).isEqualTo("reads");
            assertThat(link.targetId())
                    .isEqualTo("db.table:catalog=@missing;schema=u:ARCHIVE;table=u:ORDERS");
            assertThat(link.confidence()).isEqualTo(Confidence.HEURISTIC);
        });
        assertThat(extractor.diagnostics(List.of(statement))).isEmpty();
    }

    private Artifact statement(String name, String sql) {
        return statement(name, sql, null);
    }

    private Artifact statement(String name, String sql, String unsupportedReason) {
        Evidence evidence = new Evidence("mybatis", "src/main/resources/OrderMapper.xml", 1, 1, sql,
                "Mapper statement", Confidence.EXACT);
        java.util.Map<String, Object> fields = new java.util.LinkedHashMap<>();
        fields.put("sql", sql);
        fields.put("statementKind", "select");
        if (unsupportedReason != null) {
            fields.put("unsupportedReason", unsupportedReason);
        }
        return new Artifact("mybatis.statement:OrderMapper." + name, "mybatis.statement", "root", name,
                "OrderMapper." + name, "Mapper statement " + name, sql,
                "src/main/resources/OrderMapper.xml",
                Map.copyOf(fields), "mybatis", "artifacts-1",
                List.of(evidence));
    }
}
