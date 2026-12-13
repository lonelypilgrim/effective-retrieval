package io.effective.retrieval.plugin.sql;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.EvidencePrecision;
import io.effective.retrieval.core.api.model.SearchContentTokens;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static io.effective.retrieval.plugin.sql.SqlScriptFixtures.AUDIT_LOG;
import static io.effective.retrieval.plugin.sql.SqlScriptFixtures.DELTA;
import static io.effective.retrieval.plugin.sql.SqlScriptFixtures.INVOICE;
import static io.effective.retrieval.plugin.sql.SqlScriptFixtures.LEGACY;
import static io.effective.retrieval.plugin.sql.SqlScriptFixtures.LINE;
import static io.effective.retrieval.plugin.sql.SqlScriptFixtures.ORDER;
import static io.effective.retrieval.plugin.sql.SqlScriptFixtures.SHIPMENT;
import static io.effective.retrieval.plugin.sql.SqlScriptFixtures.STOCK;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 509 (FR-002, FR-003, FR-005, FR-006): the sql-schema extractor over the synthetic
 * {@code 509/} fixtures. A script artifact exists only for a file with an ALTER, INDEX or MERGE
 * statement, and its fields are the per-table record the link pass reads.
 */
class SqlScriptArtifactTest {

    private static final SqlSchemaConfig DEFAULT = SqlSchemaConfig.DEFAULT;

    /**
     * The id today's extractor gives an UNQUALIFIED quoted {@code "IF"}: an unqualified name is taken as an
     * unquoted component with its quotes kept (only qualified names go through quote handling). US2
     * scenario 3 says the id is kept, so this pins today's form; changing it is not this feature's job.
     */
    private static final String QUOTED_IF = "db.table:catalog=@missing;schema=@missing;table=u:\"IF\"";

    @TempDir
    Path work;

    @Test
    void ifNotExistsNamesTheTableThatFollowsAndKeepsTheEvidence() {
        List<Artifact> artifacts = extract("scripts", DEFAULT).artifacts();

        List<Artifact> v1 = artifacts.stream()
                .filter(a -> a.kind().equals("db.table") && a.sourceLocation().equals("db/V1__base.sql")).toList();
        assertThat(v1).extracting(Artifact::id).containsExactly(
                ORDER, LINE, STOCK, DELTA,
                "db.table:catalog=@missing;schema=@missing;table=u:ACME_AUDIT",
                AUDIT_LOG,
                QUOTED_IF,
                "db.table:catalog=@missing;schema=u:PUBLIC;table=u:ACME_INVOICE");
        Artifact audit = v1.get(4);
        assertThat(audit.name()).isEqualTo("acme_audit");
        assertThat(audit.evidence()).singleElement().satisfies(e -> {
            assertThat(e.lineStart()).isEqualTo(9);
            assertThat(e.lineEnd()).isEqualTo(9);
            assertThat(e.snippet()).isEqualTo("CREATE TABLE IF NOT EXISTS acme_audit (ID INT);");
        });
        assertThat(artifacts).extracting(Artifact::id)
                .doesNotContain("db.table:catalog=@missing;schema=@missing;table=u:IF");
    }

    @Test
    void aBareTableNamedIfKeepsTheIdItHasToday() {
        Path project = SqlScriptFixtures.copy("inserts", work.resolve("p"));
        write(project, "db/if.sql", "CREATE TABLE IF (ID INT);\nCREATE TABLE IF NOT EXISTS \"IF\" (ID INT);\n");

        List<Artifact> artifacts = new SqlSchemaExtractor().extract(project, DEFAULT);

        assertThat(artifacts).extracting(Artifact::id).containsExactly(
                "db.table:catalog=@missing;schema=@missing;table=u:IF",
                QUOTED_IF);
    }

    @Test
    void onlyFilesWithAnAlterIndexOrMergeStatementGetAScript() {
        assertThat(SqlScriptFixtures.scriptIds(extract("scripts", DEFAULT).artifacts())).containsExactly(
                "sql.script:db/V2__orders.sql", "sql.script:db/V3__stock.sql", "sql.script:db/V6__same_file.sql");
        assertThat(SqlScriptFixtures.scriptIds(extract("createonly", DEFAULT).artifacts())).isEmpty();
        assertThat(SqlScriptFixtures.scriptIds(extract("inserts", DEFAULT).artifacts())).isEmpty();
    }

    @Test
    void theScriptFollowsItsFilesTables() {
        List<Artifact> artifacts = extract("scripts", DEFAULT).artifacts();

        List<String> v6 = artifacts.stream().filter(a -> a.sourceLocation().equals("db/V6__same_file.sql"))
                .map(Artifact::id).toList();
        assertThat(v6).containsExactly(SHIPMENT, "sql.script:db/V6__same_file.sql");
    }

    @Test
    void aMigrationScriptRecordsEveryTableItReferences() {
        Artifact script = SqlScriptFixtures.script(extract("scripts", DEFAULT).artifacts(), "db/V2__orders.sql");

        assertThat(script.kind()).isEqualTo("sql.script");
        assertThat(script.module()).isEqualTo("root");
        assertThat(script.name()).isEqualTo("V2__orders.sql");
        assertThat(script.qualifiedName()).isEqualTo("db/V2__orders.sql");
        assertThat(script.sourceLocation()).isEqualTo("db/V2__orders.sql");
        assertThat(script.producer()).isEqualTo("sql-schema");
        assertThat(script.summary()).isEqualTo("SQL script db/V2__orders.sql: 11 statement(s) over 7 table(s)");
        assertThat(script.evidence()).containsExactly(new Evidence("sql-schema", "db/V2__orders.sql", 1, 12,
                "alter_table=6 create_index=5", "SQL script statements", Confidence.EXACT,
                EvidencePrecision.EXACT_RANGE));
        Map<String, Object> f = script.fields();
        assertThat(f.get("scriptPath")).isEqualTo("db/V2__orders.sql");
        assertThat(f.get("createsTables")).isEqualTo(List.of());
        assertThat(f.get("referencesTables")).isEqualTo(List.of("ACME_ORDER", "ACME_ORDER_LINE", "ACME_STOCK",
                "ACME_STOCK_DELTA", "acme.audit_log", "ACME_LEGACY", "ACME_INVOICE"));
        assertThat(f.get("createsIndexes")).isEqualTo(
                List.of("IDX_ACME_ORDER_DATE", "IDX_ACME_STOCK_SKU", "IDX_ACME_DELTA", "acme.IDX_AUDIT_ID"));
        assertThat(f.get("statementCounts")).isEqualTo(Map.of("alter_table", 6, "create_index", 5));
        assertThat(f.get("tableRefs")).isEqualTo(List.of(
                ref(ORDER, "references", List.of("alter_table", "create_index"),
                        List.of(List.of(1, 1), List.of(2, 3), List.of(5, 5), List.of(11, 11)), 4, true),
                ref(LINE, "references", List.of("alter_table", "create_index"),
                        List.of(List.of(2, 3), List.of(7, 7)), 2, true),
                ref(STOCK, "references", List.of("alter_table", "create_index"),
                        List.of(List.of(4, 4), List.of(6, 6)), 2, true),
                ref(DELTA, "references", List.of("create_index"), List.of(List.of(8, 8)), 1, true),
                ref(AUDIT_LOG, "references", List.of("create_index"), List.of(List.of(9, 9)), 1, true),
                ref(LEGACY, "references", List.of("alter_table"), List.of(List.of(10, 10)), 1, true),
                ref(INVOICE, "references", List.of("alter_table"), List.of(List.of(12, 12)), 1, true)));
        assertThat(f.get(SearchContentTokens.FIELD)).isEqualTo(List.of("ACME_ORDER", "ACME_ORDER_LINE",
                "ACME_STOCK", "ACME_STOCK_DELTA", "audit_log", "ACME_LEGACY", "ACME_INVOICE",
                "IDX_ACME_ORDER_DATE", "IDX_ACME_STOCK_SKU", "IDX_ACME_DELTA", "IDX_AUDIT_ID"));
        assertThat(f.get(SearchContentTokens.DEFINING_FIELD)).isEqualTo(
                List.of("IDX_ACME_ORDER_DATE", "IDX_ACME_STOCK_SKU", "IDX_ACME_DELTA", "IDX_AUDIT_ID"));
        assertThat(f.get(SearchContentTokens.SOURCE_STATUS_FIELD)).isEqualTo("PRIMARY");
        assertThat(script.searchableText()).isEqualTo(
                "db/V2__orders.sql IDX_ACME_ORDER_DATE IDX_ACME_STOCK_SKU IDX_ACME_DELTA IDX_AUDIT_ID");
    }

    @Test
    void aMergeScriptWithAnUnterminatedTailIsInferred() {
        Artifact script = SqlScriptFixtures.script(extract("scripts", DEFAULT).artifacts(), "db/V3__stock.sql");

        assertThat(script.evidence()).singleElement().satisfies(e -> {
            assertThat(e.lineStart()).isEqualTo(1);
            assertThat(e.lineEnd()).isEqualTo(5);
            assertThat(e.confidence()).isEqualTo(Confidence.INFERRED);
            assertThat(e.snippet()).isEqualTo("alter_table=1 merge=2");
        });
        assertThat(script.fields().get("referencesTables")).isEqualTo(List.of("ACME_STOCK", "ACME_STOCK_DELTA"));
        assertThat(script.fields().get("statementCounts")).isEqualTo(Map.of("alter_table", 1, "merge", 2));
        assertThat(script.fields().get("tableRefs")).isEqualTo(List.of(
                ref(STOCK, "references", List.of("merge", "alter_table"),
                        List.of(List.of(1, 2), List.of(3, 4), List.of(5, 5)), 3, false),
                ref(DELTA, "references", List.of("merge"), List.of(List.of(1, 2)), 1, true)));
        assertThat(script.fields()).doesNotContainKey(SearchContentTokens.DEFINING_FIELD);
    }

    @Test
    void aTableTheScriptCreatesIsCreatedOnlyAndTheLineListIsBoundedAtEight() {
        Artifact script = SqlScriptFixtures.script(extract("scripts", DEFAULT).artifacts(), "db/V6__same_file.sql");

        assertThat(script.fields().get("createsTables")).isEqualTo(List.of("ACME_SHIPMENT"));
        assertThat(script.fields().get("referencesTables")).isEqualTo(List.of("ACME_ORDER"));
        assertThat(script.fields().get("createsIndexes")).isEqualTo(List.of("IDX_ACME_SHIPMENT_ID"));
        assertThat(script.fields().get("statementCounts"))
                .isEqualTo(Map.of("create_table", 1, "alter_table", 10, "create_index", 1));
        assertThat(script.fields().get("tableRefs")).isEqualTo(List.of(
                ref(SHIPMENT, "creates", List.of("create_table", "create_index"),
                        List.of(List.of(1, 1), List.of(2, 2)), 2, true),
                ref(ORDER, "references", List.of("alter_table"),
                        List.of(List.of(3, 3), List.of(4, 4), List.of(5, 5), List.of(6, 6), List.of(7, 7),
                                List.of(8, 8), List.of(9, 9), List.of(10, 10)), 10, true)));
        assertThat(script.fields().get(SearchContentTokens.DEFINING_FIELD))
                .isEqualTo(List.of("ACME_SHIPMENT", "IDX_ACME_SHIPMENT_ID"));
        assertThat(script.searchableText()).isEqualTo("db/V6__same_file.sql ACME_SHIPMENT IDX_ACME_SHIPMENT_ID");
    }

    @Test
    void lookAlikesYieldNoFactAndNoDiagnostic() {
        SqlSchemaExtractionResult result = extract("scripts", DEFAULT);

        assertThat(result.artifacts()).noneMatch(a -> a.sourceLocation().equals("db/V4__lookalikes.sql"));
        assertThat(result.diagnostics()).noneMatch(d -> d.sourceLocation().equals("db/V4__lookalikes.sql"));
    }

    @Test
    void anUnparseableTargetIsAParseFailureWithItsRange() {
        SqlSchemaExtractionResult result = extract("scripts", DEFAULT);

        List<Diagnostic> v5 = result.diagnostics().stream()
                .filter(d -> d.sourceLocation().equals("db/V5__unparsed.sql")).toList();
        assertThat(v5).extracting(Diagnostic::code).containsOnly("sql.parse_failure");
        assertThat(v5).extracting(d -> d.evidence().get(0).lineStart()).containsExactly(1, 2, 3);
        assertThat(v5).extracting(d -> d.details().get("reason")).containsOnly("unparsed_statement_target");
        assertThat(v5).extracting(Diagnostic::message)
                .containsOnly("SQL statement target could not be parsed");
        assertThat(result.artifacts()).noneMatch(a -> a.sourceLocation().equals("db/V5__unparsed.sql"));
        // No other file of the fixture reports a parse failure, and an unresolved reference is not diagnosed.
        assertThat(result.diagnostics()).allMatch(d -> d.sourceLocation().equals("db/V5__unparsed.sql")
                || d.code().equals("sql.reduced_precision"));
    }

    @Test
    void theOwnerVariablePatternAppliesToTheNewStatements() {
        SqlSchemaConfig owner = new SqlSchemaConfig(List.of("db"), List.of(".sql"), List.of(),
                Pattern.compile("\\$\\{[^}]+\\}\\."));

        Artifact script = SqlScriptFixtures.script(extract("owner", owner).artifacts(), "db/owner.sql");
        SqlSchemaExtractionResult unstripped = extract("owner", DEFAULT);

        assertThat(script.fields().get("tableRefs")).isEqualTo(List.of(
                ref(ORDER, "creates", List.of("create_table", "alter_table"),
                        List.of(List.of(1, 1), List.of(2, 2)), 2, true)));
        assertThat(SqlScriptFixtures.scriptIds(unstripped.artifacts())).isEmpty();
        assertThat(unstripped.diagnostics()).extracting(d -> d.details().get("reason"))
                .containsExactly("unparsed_statement_target");
    }

    @Test
    void excludePatternsDropTheScript() {
        SqlSchemaConfig exclude = new SqlSchemaConfig(List.of("db"), List.of(".sql"), List.of("**/V2__*.sql"), null);

        assertThat(SqlScriptFixtures.scriptIds(extract("scripts", exclude).artifacts()))
                .containsExactly("sql.script:db/V3__stock.sql", "sql.script:db/V6__same_file.sql");
    }

    @Test
    void extractionIsDeterministic() {
        List<Artifact> first = extract("scripts", DEFAULT).artifacts();
        List<Artifact> second = new SqlSchemaExtractor().extractWithDiagnostics(work.resolve("scripts"), DEFAULT)
                .artifacts();

        assertThat(second).isEqualTo(first);
    }

    static Map<String, Object> ref(String tableId, String role, List<String> verbs, List<List<Integer>> lines,
            int statementCount, boolean exact) {
        return Map.of("tableId", tableId, "role", role, "verbs", verbs, "lines", lines,
                "statementCount", statementCount, "exact", exact);
    }

    private SqlSchemaExtractionResult extract(String fixture, SqlSchemaConfig config) {
        Path project = work.resolve(fixture);
        if (!project.toFile().exists()) {
            SqlScriptFixtures.copy(fixture, project);
        }
        return new SqlSchemaExtractor().extractWithDiagnostics(project, config);
    }

    private static void write(Path project, String relative, String text) {
        try {
            java.nio.file.Files.createDirectories(project.resolve(relative).getParent());
            java.nio.file.Files.writeString(project.resolve(relative), text);
        } catch (java.io.IOException ex) {
            throw new java.io.UncheckedIOException(ex);
        }
    }
}
