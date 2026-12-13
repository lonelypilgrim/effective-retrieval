package io.effective.retrieval.distribution;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSummary;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.LinkExtractionScope;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.model.RetrievalStatus;
import io.effective.retrieval.core.api.plugin.ExtractionContext;
import io.effective.retrieval.core.api.plugin.LinkContext;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.ServiceLoader;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

class SqlSchemaDistributionRuntimeTest {
    @Test
    void distributionRuntimeDiscoversAndRunsSqlSchemaPlugin(@TempDir Path project) throws IOException {
        write(project.resolve("db/schema.sql"), """
                CREATE TABLE SALES.ORDERS (
                  ID BIGINT PRIMARY KEY,
                  STATUS VARCHAR(32)
                );
                """);
        RetrievalPlugin plugin = plugin("sql-schema");
        ExtractionContext context = extractionContext(project);

        List<Artifact> artifacts = plugin.artifactExtractors().getFirst().extract(project, context);

        // Feature 178 (FR-016): dropped the DEAD "reads"/"writes" declaration (mybatis-owned, never
        // emitted by sql-schema); sql-schema declares only its reverse table.* types. Feature 509 (FR-004)
        // added its own script.* types; a CREATE-only file still emits none of them.
        assertThat(plugin.descriptor().linkTypes())
                .containsExactly("table.read_by", "table.written_by", "script.creates_table",
                        "script.references_table");
        // 049: sql-schema plugin now owns a reverse-link extractor that materializes
        // table.read_by / table.written_by edges from upstream mybatis.statement reads/writes.
        assertThat(plugin.linkExtractors()).hasSize(1);
        assertThat(artifacts).singleElement().satisfies(artifact -> {
            assertThat(artifact.id()).isEqualTo("db.table:catalog=@missing;schema=u:SALES;table=u:ORDERS");
            assertThat(artifact.producer()).isEqualTo("sql-schema");
            assertThat(artifact.evidence().getFirst().confidence()).isEqualTo(Confidence.EXACT);
        });
        assertThat(context.diagnostics()).isEmpty();
    }

    @Test
    void distributionRuntimeEmitsSqlSchemaDiagnostics(@TempDir Path project) throws IOException {
        write(project.resolve("db/schema.sql"), """
                CREATE TABLE REDUCED_PRECISION (
                  ID BIGINT
                )
                """);
        RetrievalPlugin plugin = plugin("sql-schema");
        ExtractionContext context = extractionContext(project);

        plugin.artifactExtractors().getFirst().extract(project, context);

        assertThat(context.diagnostics()).singleElement().satisfies(diagnostic -> {
            assertThat(diagnostic.code()).isEqualTo("sql.reduced_precision");
            assertThat(diagnostic.producer()).isEqualTo("sql-schema");
            assertThat(diagnostic.sourceLocation()).isEqualTo("db/schema.sql");
            assertThat(diagnostic.details()).containsEntry("reason", "unterminated_statement");
        });
        assertThat(context.diagnosticSummaries()).singleElement().satisfies(summary -> {
            assertThat(summary.code()).isEqualTo("sql.reduced_precision");
            assertThat(summary.sampledCount()).isEqualTo(1);
            assertThat(summary.omittedCount()).isZero();
            assertThat(summary.totalCount()).isEqualTo(1);
        });
    }

    @Test
    void sqlSchemaActivationDoesNotChangeMyBatisTableLinks(@TempDir Path project) throws IOException {
        write(project.resolve("src/main/resources/mappers/OrderMapper.xml"), """
                <mapper namespace="OrderMapper">
                  <select id="selectOrder">
                    SELECT * FROM SALES.ORDERS WHERE ID = #{id}
                  </select>
                </mapper>
                """);
        RetrievalPlugin myBatis = plugin("mybatis");
        ExtractionContext extractionContext = extractionContext(project);

        List<Artifact> artifacts = myBatis.artifactExtractors().getFirst().extract(project, extractionContext);
        LinkContext linkContext = linkContext(project, artifacts);
        List<Link> links = myBatis.linkExtractors().getFirst().extract(linkContext);

        // Feature 247: the MyBatis artifact phase now also mints the db.table sink node. The reads
        // link itself is unchanged — sql-schema activation does not alter the MyBatis-side link.
        assertThat(artifacts).extracting(Artifact::id)
                .containsExactly("mybatis.statement:OrderMapper.selectOrder", "mybatis.mapper:OrderMapper",
                        "db.table:catalog=@missing;schema=u:SALES;table=u:ORDERS");
        assertThat(links).singleElement().satisfies(link -> {
            assertThat(link.type()).isEqualTo("reads");
            assertThat(link.targetId()).isEqualTo("db.table:catalog=@missing;schema=u:SALES;table=u:ORDERS");
            assertThat(link.producer()).isEqualTo("mybatis");
        });
        assertThat(extractionContext.diagnostics()).isEmpty();
        assertThat(linkContext.diagnostics()).isEmpty();
    }

    @Test
    void distributionRuntimeIndexingSummaryIncludesSqlSchemaDiagnosticSummary(@TempDir Path project)
            throws IOException {
        write(project.resolve("pom.xml"), """
                <project>
                  <modelVersion>4.0.0</modelVersion>
                  <groupId>synthetic</groupId>
                  <artifactId>sql-schema-distribution</artifactId>
                  <version>1.0.0</version>
                </project>
                """);
        write(project.resolve("db/schema.sql"), """
                CREATE TABLE REDUCED_PRECISION (
                  ID BIGINT
                )
                """);

        RetrievalStatus status = RetrievalRuntimeFactory.localDefault().create(project).indexProject(project);

        assertThat(status.validationSummary().activePlugins()).contains("sql-schema");
        assertThat(status.validationSummary().diagnosticCounts()).containsEntry("sql.reduced_precision", 1);
        assertThat(status.validationSummary().diagnosticSummaries()).extracting(DiagnosticSummary::code)
                .contains("sql.reduced_precision");
        assertThat(status.validationSummary().pluginStatuses()).anySatisfy(pluginStatus -> {
            assertThat(pluginStatus.pluginId()).isEqualTo("sql-schema");
            assertThat(pluginStatus.artifactCount()).isEqualTo(1);
            assertThat(pluginStatus.diagnosticCount()).isEqualTo(2);
        });
    }

    private RetrievalPlugin plugin(String pluginId) {
        return ServiceLoader.load(RetrievalPlugin.class)
                .stream()
                .map(ServiceLoader.Provider::get)
                .filter(plugin -> plugin.descriptor().id().equals(pluginId))
                .findFirst()
                .orElseThrow(() -> new AssertionError(pluginId + " plugin not found on distribution runtime classpath"));
    }

    private ExtractionContext extractionContext(Path project) {
        return new ExtractionContext(profile(project), query -> {
            throw new AssertionError("Artifact lookup was not expected");
        });
    }

    private LinkContext linkContext(Path project, List<Artifact> artifacts) {
        return new LinkContext(profile(project), query -> {
            throw new AssertionError("Artifact lookup was not expected");
        }, artifacts, LinkExtractionScope.PROJECT_WIDE);
    }

    private ProjectProfile profile(Path project) {
        return new ProjectProfile("test", project, List.of(), List.of(), Map.of(), List.of(), Map.of(), "test");
    }

    private void write(Path path, String content) throws IOException {
        Files.createDirectories(path.getParent());
        Files.writeString(path, content);
    }
}
