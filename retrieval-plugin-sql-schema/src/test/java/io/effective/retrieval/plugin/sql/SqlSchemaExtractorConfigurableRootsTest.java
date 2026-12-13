package io.effective.retrieval.plugin.sql;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.Evidence;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

class SqlSchemaExtractorConfigurableRootsTest {

    // Unquoted identifiers are normalized to uppercase in the artifact ID
    // per DatabaseIdentifierComponent.unquoted (normalized = original.toUpperCase).
    private static final String CUSTOMER_TABLE_ID =
            "db.table:catalog=@missing;schema=@missing;table=u:CUSTOMER";
    private static final String ORDERS_TABLE_ID =
            "db.table:catalog=@missing;schema=@missing;table=u:ORDERS";
    private static final String EVENT_TABLE_ID =
            "db.table:catalog=@missing;schema=@missing;table=u:EVENT";
    private static final String EVENT_LOG_TABLE_ID =
            "db.table:catalog=@missing;schema=@missing;table=u:EVENT_LOG";
    private static final String SEED_META_TABLE_ID =
            "db.table:catalog=@missing;schema=@missing;table=u:SEED_META";

    private final SqlSchemaExtractor extractor = new SqlSchemaExtractor();

    // -------- User Story 1: configure non-default roots --------

    @Test
    void defaultConfig_walksDbRoot_byteForByte_identical_to_baseline(@TempDir Path projectRoot) throws IOException {
        writeFile(projectRoot, "db/v1.sql", "CREATE TABLE customer (id INT);\n");

        SqlSchemaExtractionResult result = extractor.extractWithDiagnostics(projectRoot, SqlSchemaConfig.DEFAULT);

        assertThat(result.artifacts()).extracting(Artifact::id).containsExactly(CUSTOMER_TABLE_ID);
        assertThat(result.artifacts().get(0).evidence()).singleElement()
                .satisfies(ev -> assertThat(ev.sourcePath()).isEqualTo("db/v1.sql"));
        assertThat(result.diagnostics()).isEmpty();
        assertThat(result.ownerPatternCapHits()).isZero();
    }

    @Test
    void singleConfiguredRoot_emitsArtifactsForThatRoot(@TempDir Path projectRoot) throws IOException {
        writeFile(projectRoot, "database/schema/customer.sql", "CREATE TABLE customer (id INT);\n");
        SqlSchemaConfig config = new SqlSchemaConfig(List.of("database/schema"), List.of(".sql"), List.of(), null);

        SqlSchemaExtractionResult result = extractor.extractWithDiagnostics(projectRoot, config);

        assertThat(result.artifacts()).extracting(Artifact::id).containsExactly(CUSTOMER_TABLE_ID);
        Evidence ev = result.artifacts().get(0).evidence().get(0);
        assertThat(ev.sourcePath()).isEqualTo("database/schema/customer.sql");
        assertThat(ev.lineStart()).isEqualTo(1);
        assertThat(result.diagnostics()).isEmpty();
    }

    @Test
    void multipleConfiguredRoots_walkAllAndSortByPath(@TempDir Path projectRoot) throws IOException {
        writeFile(projectRoot, "database/schema/customer.sql", "CREATE TABLE customer (id INT);\n");
        writeFile(projectRoot, "database/schema/order.sql", "CREATE TABLE orders (id INT);\n");
        writeFile(projectRoot, "extra/sql/event.sql", "CREATE TABLE event (id INT);\n");
        SqlSchemaConfig config = new SqlSchemaConfig(
                List.of("database/schema", "extra/sql"), List.of(".sql"), List.of(), null);

        SqlSchemaExtractionResult result = extractor.extractWithDiagnostics(projectRoot, config);

        assertThat(result.artifacts()).extracting(Artifact::id)
                .containsExactly(CUSTOMER_TABLE_ID, ORDERS_TABLE_ID, EVENT_TABLE_ID);
        assertThat(result.artifacts()).extracting(a -> a.evidence().get(0).sourcePath())
                .containsExactly("database/schema/customer.sql",
                        "database/schema/order.sql",
                        "extra/sql/event.sql");
    }

    @Test
    void customExtensions_parseDdlFiles(@TempDir Path projectRoot) throws IOException {
        writeFile(projectRoot, "extra/sql/event.sql", "CREATE TABLE event (id INT);\n");
        writeFile(projectRoot, "extra/sql/event.ddl", "CREATE TABLE event_log (id INT);\n");
        SqlSchemaConfig config = new SqlSchemaConfig(
                List.of("extra/sql"), List.of(".sql", ".ddl"), List.of(), null);

        SqlSchemaExtractionResult result = extractor.extractWithDiagnostics(projectRoot, config);

        assertThat(result.artifacts()).extracting(Artifact::id)
                .containsExactlyInAnyOrder(EVENT_TABLE_ID, EVENT_LOG_TABLE_ID);
    }

    @Test
    void duplicateRoots_walkUniquePathsOnce(@TempDir Path projectRoot) throws IOException {
        writeFile(projectRoot, "db/customer.sql", "CREATE TABLE customer (id INT);\n");
        SqlSchemaConfig config = new SqlSchemaConfig(
                List.of("db", "db", "db/customer.sql"), List.of(".sql"), List.of(), null);

        SqlSchemaExtractionResult result = extractor.extractWithDiagnostics(projectRoot, config);

        assertThat(result.artifacts()).extracting(Artifact::id).containsExactly(CUSTOMER_TABLE_ID);
    }

    // -------- User Story 2: exclude globs --------

    @Test
    void excludePattern_dropsMatchingFile(@TempDir Path projectRoot) throws IOException {
        writeFile(projectRoot, "db/seed/schema.sql", "CREATE TABLE seed_meta (id INT);\n");
        writeFile(projectRoot, "db/seed/seed-customer.sql", "CREATE TABLE seed_customer (id INT);\n");
        SqlSchemaConfig config = new SqlSchemaConfig(
                List.of("db"), List.of(".sql"), List.of("**/seed-*.sql"), null);

        SqlSchemaExtractionResult result = extractor.extractWithDiagnostics(projectRoot, config);

        assertThat(result.artifacts()).extracting(Artifact::id).containsExactly(SEED_META_TABLE_ID);
        assertThat(result.artifacts().get(0).evidence().get(0).sourcePath())
                .isEqualTo("db/seed/schema.sql");
    }

    @Test
    void excludePatternNoMatch_no_change_and_no_warning(@TempDir Path projectRoot) throws IOException {
        writeFile(projectRoot, "db/schema.sql", "CREATE TABLE seed_meta (id INT);\n");
        SqlSchemaConfig config = new SqlSchemaConfig(
                List.of("db"), List.of(".sql"), List.of("**/never-matches-*.sql"), null);

        SqlSchemaExtractionResult result = extractor.extractWithDiagnostics(projectRoot, config);

        assertThat(result.artifacts()).hasSize(1);
        assertThat(result.diagnostics()).isEmpty();
    }

    // -------- User Story 3: owner-variable normalization + cap --------

    @Test
    void ownerPrefixedDdl_normalizesToCanonicalId(@TempDir Path projectRoot) throws IOException {
        writeFile(projectRoot, "db/owner-table.sql", "CREATE TABLE ${OWNER}.CUSTOMER (id INT);\n");
        SqlSchemaConfig config = new SqlSchemaConfig(
                List.of("db"), List.of(".sql"), List.of(),
                Pattern.compile("\\$\\{[^}]+\\}\\."));

        SqlSchemaExtractionResult result = extractor.extractWithDiagnostics(projectRoot, config);

        assertThat(result.artifacts()).extracting(Artifact::id).containsExactly(CUSTOMER_TABLE_ID);
        Evidence ev = result.artifacts().get(0).evidence().get(0);
        assertThat(ev.snippet()).contains("${OWNER}.CUSTOMER");
        assertThat(result.ownerPatternCapHits()).isZero();
    }

    @Test
    void noOwnerPattern_preservesBaselineBehaviour(@TempDir Path projectRoot) throws IOException {
        writeFile(projectRoot, "db/owner-table.sql", "CREATE TABLE ${OWNER}.CUSTOMER (id INT);\n");
        SqlSchemaConfig config = new SqlSchemaConfig(
                List.of("db"), List.of(".sql"), List.of(), null);

        SqlSchemaExtractionResult result = extractor.extractWithDiagnostics(projectRoot, config);

        assertThat(result.diagnostics()).extracting(Diagnostic::code).containsExactly("sql.parse_failure");
        Diagnostic d = result.diagnostics().get(0);
        assertThat(d.severity()).isEqualTo(DiagnosticSeverity.WARN);
        assertThat(d.producer()).isEqualTo("sql-schema");
        assertThat(d.sourceLocation()).isEqualTo("db/owner-table.sql");
        assertThat(d.message()).contains("SQL table declaration").contains("could not be parsed");
        assertThat(d.recommendedAction()).isEqualTo("Check CREATE TABLE syntax");
        assertThat(result.ownerPatternCapHits()).isZero();
    }

    @Test
    void ownerVariablePatternCap_takenForOversizedStatement_noException(@TempDir Path projectRoot) throws IOException {
        StringBuilder padding = new StringBuilder(140 * 1024);
        for (int i = 0; i < 140 * 1024 / 4; i++) {
            padding.append("aaaa");
        }
        String oversized = "CREATE TABLE giant_" + padding + " (id INT);\n";
        writeFile(projectRoot, "db/giant.sql", oversized);
        SqlSchemaConfig backtracking = new SqlSchemaConfig(
                List.of("db"), List.of(".sql"), List.of(), Pattern.compile("(a+)+"));
        SqlSchemaConfig noPattern = new SqlSchemaConfig(
                List.of("db"), List.of(".sql"), List.of(), null);

        assertThatCode(() -> extractor.extractWithDiagnostics(projectRoot, backtracking))
                .doesNotThrowAnyException();
        SqlSchemaExtractionResult capped = extractor.extractWithDiagnostics(projectRoot, backtracking);
        SqlSchemaExtractionResult uncapped = extractor.extractWithDiagnostics(projectRoot, noPattern);

        assertThat(capped.ownerPatternCapHits()).isGreaterThanOrEqualTo(1);
        assertThat(capped.artifacts()).isEqualTo(uncapped.artifacts());
        assertThat(capped.diagnostics()).isEqualTo(uncapped.diagnostics());
    }

    @Test
    void idempotency_twoRunsProduceEqualArtifacts(@TempDir Path projectRoot) throws IOException {
        writeFile(projectRoot, "db/customer.sql", "CREATE TABLE customer (id INT);\n");
        SqlSchemaConfig config = new SqlSchemaConfig(
                List.of("db"), List.of(".sql"), List.of(), null);

        SqlSchemaExtractionResult run1 = extractor.extractWithDiagnostics(projectRoot, config);
        SqlSchemaExtractionResult run2 = extractor.extractWithDiagnostics(projectRoot, config);

        assertThat(run1.artifacts()).isEqualTo(run2.artifacts());
        assertThat(run1.diagnostics()).isEqualTo(run2.diagnostics());
    }

    // -------- User Story 4: actionable diagnostics --------

    @Test
    void allRootsMissing_emitsNoRootsMatchDiagnostic_andZeroArtifacts(@TempDir Path projectRoot) {
        SqlSchemaConfig config = new SqlSchemaConfig(
                List.of("does-not-exist", "also-missing"), List.of(".sql"), List.of(), null);

        SqlSchemaExtractionResult result = extractor.extractWithDiagnostics(projectRoot, config);

        assertThat(result.artifacts()).isEmpty();
        assertThat(result.diagnostics()).hasSize(1);
        Diagnostic d = result.diagnostics().get(0);
        assertThat(d.code()).isEqualTo(SqlSchemaDiagnosticCodes.NO_ROOTS_MATCH);
        assertThat(d.severity()).isEqualTo(DiagnosticSeverity.WARN);
        assertThat(d.producer()).isEqualTo(SqlSchemaDiagnosticCodes.PRODUCER);
        assertThat(d.sourceLocation()).isEqualTo(SqlSchemaDiagnosticCodes.SETTINGS_SOURCE_LOCATION);
        assertThat(d.message()).contains("does-not-exist").contains("also-missing");
        assertThat(d.recommendedAction()).isEqualTo(SqlSchemaDiagnosticCodes.NO_ROOTS_MATCH_RECOVERY_HINT);
    }

    @Test
    void partialMissingRoots_walksValidSubset_noWarning(@TempDir Path projectRoot) throws IOException {
        writeFile(projectRoot, "database/schema/customer.sql", "CREATE TABLE customer (id INT);\n");
        SqlSchemaConfig config = new SqlSchemaConfig(
                List.of("database/schema", "nonexistent"), List.of(".sql"), List.of(), null);

        SqlSchemaExtractionResult result = extractor.extractWithDiagnostics(projectRoot, config);

        assertThat(result.artifacts()).extracting(Artifact::id).containsExactly(CUSTOMER_TABLE_ID);
        assertThat(result.diagnostics()).isEmpty();
    }

    // -------- public-API delegation parity (FR-001/FR-001b) --------

    @Test
    void perCallExtract_andExtractWithDiagnostics_agreeOnArtifacts(@TempDir Path projectRoot) throws IOException {
        writeFile(projectRoot, "database/schema/customer.sql", "CREATE TABLE customer (id INT);\n");
        SqlSchemaConfig config = new SqlSchemaConfig(
                List.of("database/schema"), List.of(".sql"), List.of(), null);

        List<Artifact> viaExtract = extractor.extract(projectRoot, config);
        SqlSchemaExtractionResult combined = extractor.extractWithDiagnostics(projectRoot, config);

        assertThat(viaExtract).isEqualTo(combined.artifacts());
    }

    @Test
    void perCallDiagnostics_andExtractWithDiagnostics_agreeOnDiagnostics(@TempDir Path projectRoot) throws IOException {
        SqlSchemaConfig config = new SqlSchemaConfig(
                List.of("nonexistent"), List.of(".sql"), List.of(), null);

        List<Diagnostic> viaDiagnostics = extractor.diagnostics(projectRoot, config);
        SqlSchemaExtractionResult combined = extractor.extractWithDiagnostics(projectRoot, config);

        assertThat(viaDiagnostics).isEqualTo(combined.diagnostics());
        assertThat(viaDiagnostics).extracting(Diagnostic::code)
                .containsExactly(SqlSchemaDiagnosticCodes.NO_ROOTS_MATCH);
    }

    @Test
    void noArgExtract_delegatesToDefaultConfig(@TempDir Path projectRoot) throws IOException {
        writeFile(projectRoot, "db/customer.sql", "CREATE TABLE customer (id INT);\n");

        List<Artifact> viaNoArg = extractor.extract(projectRoot);
        SqlSchemaExtractionResult viaCombined =
                extractor.extractWithDiagnostics(projectRoot, SqlSchemaConfig.DEFAULT);

        assertThat(viaNoArg).isEqualTo(viaCombined.artifacts());
        assertThat(viaNoArg).extracting(Artifact::id).containsExactly(CUSTOMER_TABLE_ID);
    }

    // -------- additional edge cases (REVIEW-5 O1 + spec edge cases) --------

    @Test
    void extensionMatch_isCaseInsensitive_atWalkLayer(@TempDir Path projectRoot) throws IOException {
        writeFile(projectRoot, "db/SCHEMA.SQL", "CREATE TABLE customer (id INT);\n");
        SqlSchemaConfig config = new SqlSchemaConfig(
                List.of("db"), List.of(".sql"), List.of(), null);

        SqlSchemaExtractionResult result = extractor.extractWithDiagnostics(projectRoot, config);

        assertThat(result.artifacts()).extracting(Artifact::id).containsExactly(CUSTOMER_TABLE_ID);
        assertThat(result.artifacts().get(0).evidence().get(0).sourcePath()).isEqualTo("db/SCHEMA.SQL");
    }

    @Test
    void mixedExtensions_caseInsensitive_pickUpsAllConfigured(@TempDir Path projectRoot) throws IOException {
        writeFile(projectRoot, "db/a.SQL", "CREATE TABLE customer (id INT);\n");
        writeFile(projectRoot, "db/b.Ddl", "CREATE TABLE event (id INT);\n");
        writeFile(projectRoot, "db/c.txt", "CREATE TABLE other (id INT);\n");
        SqlSchemaConfig config = new SqlSchemaConfig(
                List.of("db"), List.of(".sql", ".ddl"), List.of(), null);

        SqlSchemaExtractionResult result = extractor.extractWithDiagnostics(projectRoot, config);

        assertThat(result.artifacts()).extracting(Artifact::id)
                .containsExactlyInAnyOrder(CUSTOMER_TABLE_ID, EVENT_TABLE_ID);
    }

    @Test
    void excludePattern_matchesAcrossDepthLevels(@TempDir Path projectRoot) throws IOException {
        writeFile(projectRoot, "db/top.sql", "CREATE TABLE top (id INT);\n");
        writeFile(projectRoot, "db/nested/seed-mid.sql", "CREATE TABLE seed_mid (id INT);\n");
        writeFile(projectRoot, "db/very/deeply/nested/seed-leaf.sql", "CREATE TABLE seed_leaf (id INT);\n");
        SqlSchemaConfig config = new SqlSchemaConfig(
                List.of("db"), List.of(".sql"), List.of("**/seed-*.sql"), null);

        SqlSchemaExtractionResult result = extractor.extractWithDiagnostics(projectRoot, config);

        assertThat(result.artifacts()).extracting(Artifact::id).containsExactly(
                "db.table:catalog=@missing;schema=@missing;table=u:TOP");
    }

    @Test
    void multipleExcludePatterns_anyMatchDropsFile(@TempDir Path projectRoot) throws IOException {
        writeFile(projectRoot, "db/keep.sql", "CREATE TABLE keep (id INT);\n");
        writeFile(projectRoot, "db/generated/auto.sql", "CREATE TABLE auto (id INT);\n");
        writeFile(projectRoot, "db/backup/old.sql", "CREATE TABLE old (id INT);\n");
        SqlSchemaConfig config = new SqlSchemaConfig(
                List.of("db"), List.of(".sql"),
                List.of("**/generated/**", "**/backup/**"), null);

        SqlSchemaExtractionResult result = extractor.extractWithDiagnostics(projectRoot, config);

        assertThat(result.artifacts()).extracting(Artifact::id).containsExactly(
                "db.table:catalog=@missing;schema=@missing;table=u:KEEP");
    }

    @Test
    void emptyProject_defaultConfig_emitsNoArtifacts_andNoDiagnostic(@TempDir Path projectRoot) {
        SqlSchemaExtractionResult result =
                extractor.extractWithDiagnostics(projectRoot, SqlSchemaConfig.DEFAULT);

        assertThat(result.artifacts()).isEmpty();
        assertThat(result.diagnostics()).isEmpty();
        assertThat(result.ownerPatternCapHits()).isZero();
    }

    @Test
    void ownerVariablePattern_pre_stripPreservesEvidenceLineRange(@TempDir Path projectRoot) throws IOException {
        String fixture = "-- header comment\nCREATE TABLE ${OWNER}.CUSTOMER (\n  id INT\n);\n";
        writeFile(projectRoot, "db/multiline.sql", fixture);
        SqlSchemaConfig config = new SqlSchemaConfig(
                List.of("db"), List.of(".sql"), List.of(),
                Pattern.compile("\\$\\{[^}]+\\}\\."));

        SqlSchemaExtractionResult result = extractor.extractWithDiagnostics(projectRoot, config);

        assertThat(result.artifacts()).extracting(Artifact::id).containsExactly(CUSTOMER_TABLE_ID);
        Evidence ev = result.artifacts().get(0).evidence().get(0);
        assertThat(ev.lineStart()).isEqualTo(2);
        assertThat(ev.lineEnd()).isEqualTo(4);
        assertThat(ev.snippet()).contains("${OWNER}.CUSTOMER");
    }

    @Test
    void perCallNoArgDiagnostics_delegatesToDefaultConfig_unchangedBaseline(@TempDir Path projectRoot) throws IOException {
        writeFile(projectRoot, "db/parse-fail.sql",
                "CREATE TABLE valid_one (id INT);\n/* unterminated comment\n");

        List<Diagnostic> viaNoArg = extractor.diagnostics(projectRoot);
        SqlSchemaExtractionResult viaCombined =
                extractor.extractWithDiagnostics(projectRoot, SqlSchemaConfig.DEFAULT);

        assertThat(viaNoArg).isEqualTo(viaCombined.diagnostics());
        assertThat(viaNoArg).extracting(Diagnostic::code).containsExactly("sql.parse_failure");
        Diagnostic d = viaNoArg.get(0);
        assertThat(d.severity()).isEqualTo(DiagnosticSeverity.WARN);
        assertThat(d.producer()).isEqualTo("sql-schema");
        assertThat(d.sourceLocation()).isEqualTo("db/parse-fail.sql");
        assertThat(d.recommendedAction()).isEqualTo("Fix the unterminated SQL comment or string");
    }

    @Test
    void ownerVariablePattern_underCap_isAppliedNotCounted(@TempDir Path projectRoot) throws IOException {
        writeFile(projectRoot, "db/owner-table.sql", "CREATE TABLE ${OWNER}.CUSTOMER (id INT);\n");
        SqlSchemaConfig config = new SqlSchemaConfig(
                List.of("db"), List.of(".sql"), List.of(),
                Pattern.compile("\\$\\{[^}]+\\}\\."));

        SqlSchemaExtractionResult result = extractor.extractWithDiagnostics(projectRoot, config);

        assertThat(result.artifacts()).hasSize(1);
        assertThat(result.ownerPatternCapHits()).isZero();
    }

    // -------- helper --------

    private static void writeFile(Path projectRoot, String relativePath, String contents) throws IOException {
        Path target = projectRoot.resolve(relativePath);
        Files.createDirectories(target.getParent());
        Files.writeString(target, contents);
    }
}
