package io.effective.retrieval.core.runtime.integration;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSummary;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.IndexingValidationSummary;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.model.RetrievalStatus;
import io.effective.retrieval.core.api.plugin.ArtifactExtractor;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

class SqlSchemaRuntimeIndexingTest {
    @TempDir
    Path projectRoot;

    @Test
    void localDefaultIndexingSummaryIncludesSqlSchemaStatusAndTableCounts() throws Exception {
        write(projectRoot.resolve("pom.xml"), pom());
        write(projectRoot.resolve("db/schema.sql"), """
                CREATE TABLE SALES.ORDERS (
                  ID BIGINT PRIMARY KEY,
                  STATUS VARCHAR(32)
                );
                """);
        RetrievalService service = RetrievalRuntimeFactory.withPlugins(List.of(new SqlSchemaSummaryFixturePlugin()))
                .create(projectRoot);

        RetrievalStatus status = service.indexProject(projectRoot);

        IndexingValidationSummary summary = status.validationSummary();
        assertThat(summary.activePlugins()).containsExactly("sql-schema");
        assertThat(summary.artifactKindCounts()).containsEntry("db.table", 1);
        assertThat(summary.pluginStatuses()).anySatisfy(pluginStatus -> {
            assertThat(pluginStatus.pluginId()).isEqualTo("sql-schema");
            assertThat(pluginStatus.runStatus()).isEqualTo("COMPLETED");
            assertThat(pluginStatus.artifactCount()).isEqualTo(1);
            assertThat(pluginStatus.linkCount()).isZero();
            assertThat(pluginStatus.diagnosticCount()).isEqualTo(1);
        });
        assertThat(status.artifactGenerationId()).startsWith("generation-");
        assertThat(status.graphGenerationId()).isEqualTo(status.artifactGenerationId());
        assertThat(summary.freshness().name()).isEqualTo("CURRENT");
    }

    @Test
    void localDefaultIndexingSummaryIncludesSqlSchemaDiagnosticSummaries() throws Exception {
        write(projectRoot.resolve("pom.xml"), pom());
        write(projectRoot.resolve("db/schema.sql"), """
                CREATE TABLE SALES.ORDERS (
                  ID BIGINT
                )
                """);
        RetrievalService service = RetrievalRuntimeFactory.withPlugins(List.of(new SqlSchemaSummaryFixturePlugin()))
                .create(projectRoot);

        RetrievalStatus status = service.indexProject(projectRoot);

        assertThat(status.validationSummary().diagnosticCounts()).containsEntry("sql.reduced_precision", 1);
        assertThat(status.validationSummary().pluginStatuses()).anySatisfy(pluginStatus -> {
            assertThat(pluginStatus.pluginId()).isEqualTo("sql-schema");
            assertThat(pluginStatus.runStatus()).isEqualTo("COMPLETED");
            assertThat(pluginStatus.artifactCount()).isEqualTo(1);
            assertThat(pluginStatus.diagnosticCount()).isEqualTo(2);
        });
        assertThat(status.validationSummary().diagnosticSummaries())
                .singleElement()
                .satisfies(summary -> {
                    assertThat(summary.code()).isEqualTo("sql.reduced_precision");
                    assertThat(summary.sampledCount()).isEqualTo(1);
                    assertThat(summary.omittedCount()).isZero();
                    assertThat(summary.totalCount()).isEqualTo(1);
                });
    }

    private void write(Path path, String content) throws Exception {
        Files.createDirectories(path.getParent());
        Files.writeString(path, content);
    }

    private String pom() {
        return """
                <project>
                  <modelVersion>4.0.0</modelVersion>
                  <groupId>synthetic</groupId>
                  <artifactId>sql-schema-runtime</artifactId>
                  <version>1.0.0</version>
                </project>
                """;
    }

    private static final class SqlSchemaSummaryFixturePlugin implements RetrievalPlugin {
        @Override
        public PluginDescriptor descriptor() {
            return new PluginDescriptor("sql-schema", "0.1.0", List.of(), List.of(), List.of("db.table"),
                    List.of(), List.of("sql.reduced_precision"), List.of(), List.of(), List.of());
        }

        @Override
        public List<ArtifactExtractor> artifactExtractors() {
            return List.of((root, context) -> {
                String sql;
                try {
                    sql = Files.readString(root.resolve("db/schema.sql"));
                } catch (java.io.IOException ex) {
                    throw new IllegalStateException(ex);
                }
                Evidence evidence = new Evidence("sql-schema", "db/schema.sql", 1, sql.lines().toList().size(),
                        sql.trim(), "DDL table declaration", Confidence.EXACT);
                Artifact artifact = new Artifact("db.table:catalog=@missing;schema=u:SALES;table=u:ORDERS",
                        "db.table", "root", "ORDERS", "SALES.ORDERS", "Database table SALES.ORDERS", sql,
                        "db/schema.sql", Map.of("schemaOriginal", "SALES", "tableOriginal", "ORDERS"),
                        "sql-schema", "artifacts-1", List.of(evidence));
                if (!sql.trim().endsWith(";")) {
                    Diagnostic diagnostic = new Diagnostic("sql.reduced_precision", DiagnosticSeverity.WARN,
                            "SQL table declaration has reduced-precision evidence", List.of(), "db/schema.sql",
                            List.of(evidence), "Terminate the SQL statement or verify the inferred range",
                            "artifacts-1", "sql-schema", Map.of("reason", "unterminated_statement"));
                    context.emit(diagnostic);
                    context.summarize(new DiagnosticSummary("sql.reduced_precision", 1, 0, 1));
                }
                return List.of(artifact);
            });
        }
    }
}
