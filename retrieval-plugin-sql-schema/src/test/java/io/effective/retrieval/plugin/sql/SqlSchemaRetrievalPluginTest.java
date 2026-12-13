package io.effective.retrieval.plugin.sql;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSummary;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.ExtractionContext;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.ServiceLoader;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

class SqlSchemaRetrievalPluginTest {
    @Test
    void serviceLoaderDiscoversSqlSchemaPluginWithoutMyBatisDependency() {
        List<RetrievalPlugin> plugins = sqlSchemaPlugins();

        assertThat(plugins).singleElement().satisfies(plugin -> {
            assertThat(plugin.getClass().getName())
                    .isEqualTo("io.effective.retrieval.plugin.sql.SqlSchemaRetrievalPlugin");
            assertThat(plugin.descriptor().id()).isEqualTo("sql-schema");
            // Feature 509 (FR-009): 0.2.0, so an index built by 0.1.0 re-extracts its SQL files.
            assertThat(plugin.descriptor().version()).isEqualTo("0.2.0");
            assertThat(plugin.descriptor().artifactKinds()).containsExactly("db.table", "sql.script");
            // Feature 049 D12 added table.read_by + table.written_by reverse links.
            // Feature 178 (FR-016) dropped the DEAD "reads"/"writes" declaration (never emitted by
            // sql-schema; those forward types are mybatis-owned single-owner types).
            assertThat(plugin.descriptor().linkTypes())
                    .containsExactly("table.read_by", "table.written_by", "script.creates_table",
                            "script.references_table");
            assertThat(plugin.descriptor().diagnostics())
                    .containsExactly("sql.parse_failure", "sql.reduced_precision",
                            "sql-schema.no_roots_match", "sql-schema.malformed_settings");
            // Feature 162 (FR-005): PER_FILE_SAFE appended to the existing schema-model capability.
            assertThat(plugin.descriptor().capabilities()).containsExactlyInAnyOrder("sql.schema-model",
                    io.effective.retrieval.core.api.plugin.IncrementalCapabilities.PER_FILE_SAFE);
            assertThat(plugin.artifactExtractors()).hasSize(1);
            // Feature 049: linkExtractors() is no longer empty — sql-schema now emits
            // the table.read_by + table.written_by reverse links.
            assertThat(plugin.linkExtractors()).hasSize(1);
        });
        assertThat(serviceProviderTypeNames()).noneMatch(name -> name.contains(".mybatis."));
    }

    @Test
    void runtimeDiscoveredPluginExtractsCanonicalTableArtifacts(@TempDir Path project) throws IOException {
        Path schema = writeSchema(project, """
                CREATE TABLE SALES.ORDERS (
                  ID BIGINT PRIMARY KEY,
                  STATUS VARCHAR(32)
                );
                """);
        ExtractionContext context = context(project);

        List<Artifact> artifacts = sqlSchemaPlugin().artifactExtractors().getFirst().extract(project, context);

        assertThat(context.diagnostics()).isEmpty();
        assertThat(artifacts).singleElement().satisfies(artifact -> {
            assertThat(artifact.id()).isEqualTo("db.table:catalog=@missing;schema=u:SALES;table=u:ORDERS");
            assertThat(artifact.kind()).isEqualTo("db.table");
            assertThat(artifact.producer()).isEqualTo("sql-schema");
            assertThat(artifact.generationId()).isEqualTo("artifacts-1");
            assertThat(artifact.sourceLocation()).isEqualTo(project.relativize(schema).toString());
            assertThat(artifact.fields())
                    .containsEntry("catalogMissing", true)
                    .containsEntry("schemaMissing", false)
                    .containsEntry("schemaOriginal", "SALES")
                    .containsEntry("schemaNormalized", "SALES")
                    .containsEntry("tableOriginal", "ORDERS")
                    .containsEntry("tableNormalized", "ORDERS")
                    .containsEntry("qualifierSource", "sql.ddl")
                    .containsEntry("legacyId", "db.table:ORDERS");
            assertThat(artifact.evidence()).singleElement().satisfies(evidence -> {
                assertThat(evidence.producer()).isEqualTo("sql-schema");
                assertThat(evidence.sourcePath()).isEqualTo("db/schema.sql");
                assertThat(evidence.lineStart()).isEqualTo(1);
                assertThat(evidence.lineEnd()).isEqualTo(4);
                assertThat(evidence.reason()).isEqualTo("DDL table declaration");
                assertThat(evidence.confidence()).isEqualTo(Confidence.EXACT);
            });
        });
    }

    @Test
    void runtimeDiscoveredPluginEmitsSqlDiagnosticsThroughExtractionContext(@TempDir Path project)
            throws IOException {
        writeSchema(project, """
                CREATE TABLE REDUCED_PRECISION (
                  ID BIGINT
                )
                /* unterminated comment
                """);
        ExtractionContext context = context(project);

        sqlSchemaPlugin().artifactExtractors().getFirst().extract(project, context);

        assertThat(context.diagnostics()).extracting(Diagnostic::code).containsExactly(
                "sql.reduced_precision",
                "sql.parse_failure");
        Diagnostic reduced = context.diagnostics().get(0);
        assertThat(reduced.severity()).isEqualTo(io.effective.retrieval.core.api.model.DiagnosticSeverity.WARN);
        assertThat(reduced.producer()).isEqualTo("sql-schema");
        assertThat(reduced.sourceLocation()).isEqualTo("db/schema.sql");
        assertThat(reduced.recommendedAction()).isEqualTo("Terminate the SQL statement or verify the inferred range");
        assertThat(reduced.details())
                .containsEntry("reason", "unterminated_statement")
                .containsEntry("sourcePath", "db/schema.sql")
                .containsEntry("lineStart", 1)
                .containsEntry("lineEnd", 5);
        assertThat(reduced.evidence()).singleElement().satisfies(evidence -> {
            assertThat(evidence.producer()).isEqualTo("sql-schema");
            assertThat(evidence.confidence()).isEqualTo(Confidence.INFERRED);
            assertThat(evidence.lineStart()).isEqualTo(1);
            assertThat(evidence.lineEnd()).isEqualTo(5);
        });

        Diagnostic parseFailure = context.diagnostics().get(1);
        assertThat(parseFailure.severity()).isEqualTo(io.effective.retrieval.core.api.model.DiagnosticSeverity.WARN);
        assertThat(parseFailure.producer()).isEqualTo("sql-schema");
        assertThat(parseFailure.sourceLocation()).isEqualTo("db/schema.sql");
        assertThat(parseFailure.recommendedAction()).isEqualTo("Fix the unterminated SQL comment or string");
        assertThat(parseFailure.details())
                .containsEntry("reason", "unterminated_lexical_region")
                .containsEntry("sourcePath", "db/schema.sql")
                .containsEntry("lineStart", 1)
                .containsEntry("lineEnd", 5);
        assertThat(parseFailure.evidence()).singleElement().satisfies(evidence -> {
            assertThat(evidence.producer()).isEqualTo("sql-schema");
            assertThat(evidence.confidence()).isEqualTo(Confidence.INFERRED);
            assertThat(evidence.lineStart()).isEqualTo(1);
            assertThat(evidence.lineEnd()).isEqualTo(5);
        });
        assertThat(context.diagnosticSummaries()).extracting(DiagnosticSummary::code).containsExactly(
                "sql.parse_failure",
                "sql.reduced_precision");
        assertThat(context.diagnosticSummaries()).allSatisfy(summary -> {
            assertThat(summary.sampledCount()).isEqualTo(1);
            assertThat(summary.omittedCount()).isZero();
            assertThat(summary.totalCount()).isEqualTo(1);
        });
    }

    @Test
    void runtimeDiscoveredPluginIsActiveButSilentWhenProjectHasNoSqlFiles(@TempDir Path project) {
        ExtractionContext context = context(project);

        List<Artifact> artifacts = sqlSchemaPlugin().artifactExtractors().getFirst().extract(project, context);

        assertThat(artifacts).isEmpty();
        assertThat(context.diagnostics()).isEmpty();
    }

    private RetrievalPlugin sqlSchemaPlugin() {
        return sqlSchemaPlugins().stream()
                .findFirst()
                .orElseThrow(() -> new AssertionError("SQL-Schema plugin not found on ServiceLoader classpath"));
    }

    private List<RetrievalPlugin> sqlSchemaPlugins() {
        return ServiceLoader.load(RetrievalPlugin.class)
                .stream()
                .map(ServiceLoader.Provider::get)
                .filter(plugin -> plugin.descriptor().id().equals("sql-schema"))
                .toList();
    }

    private List<String> serviceProviderTypeNames() {
        return ServiceLoader.load(RetrievalPlugin.class)
                .stream()
                .map(ServiceLoader.Provider::type)
                .map(Class::getName)
                .toList();
    }

    private ExtractionContext context(Path project) {
        return new ExtractionContext(profile(project), query -> {
            throw new AssertionError("Artifact lookup was not expected");
        });
    }

    private ProjectProfile profile(Path project) {
        return new ProjectProfile("test", project, List.of(), List.of(), Map.of(), List.of(), Map.of(), "test");
    }

    private Path writeSchema(Path project, String sql) throws IOException {
        Path schema = project.resolve("db/schema.sql");
        Files.createDirectories(schema.getParent());
        Files.writeString(schema, sql);
        return schema;
    }
}
