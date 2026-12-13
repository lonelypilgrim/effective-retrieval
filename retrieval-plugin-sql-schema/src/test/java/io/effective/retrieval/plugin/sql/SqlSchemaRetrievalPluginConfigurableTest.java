package io.effective.retrieval.plugin.sql;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.ExtractionContext;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

class SqlSchemaRetrievalPluginConfigurableTest {

    private final SqlSchemaRetrievalPlugin plugin = new SqlSchemaRetrievalPlugin();

    @Test
    void descriptor_listsAllFourDiagnosticCodes() {
        assertThat(plugin.descriptor().diagnostics()).containsExactly(
                "sql.parse_failure",
                "sql.reduced_precision",
                "sql-schema.no_roots_match",
                "sql-schema.malformed_settings");
    }

    @Test
    void pluginReadsSettingsFromProjectProfile_andConfiguresExtractor(@TempDir Path projectRoot) throws IOException {
        Path schema = projectRoot.resolve("database/schema/customer.sql");
        Files.createDirectories(schema.getParent());
        Files.writeString(schema, "CREATE TABLE customer (id INT);\n");
        Map<String, Object> innerSettings = Map.of("roots", List.of("database/schema"));
        Map<String, Object> pluginSettings = Map.of("sql-schema", innerSettings);
        ExtractionContext context = context(projectRoot, pluginSettings);

        List<Artifact> artifacts = plugin.artifactExtractors().getFirst().extract(projectRoot, context);

        assertThat(context.diagnostics()).isEmpty();
        assertThat(artifacts).extracting(Artifact::id).containsExactly(
                "db.table:catalog=@missing;schema=@missing;table=u:CUSTOMER");
        assertThat(artifacts.get(0).evidence()).singleElement().satisfies(ev ->
                assertThat(ev.sourcePath()).isEqualTo("database/schema/customer.sql"));
    }

    @Test
    void pluginReadsEmptyPluginSettings_baselineBehaviourPreserved(@TempDir Path projectRoot) throws IOException {
        Path schema = projectRoot.resolve("db/customer.sql");
        Files.createDirectories(schema.getParent());
        Files.writeString(schema, "CREATE TABLE customer (id INT);\n");
        ExtractionContext context = context(projectRoot, Map.of());

        List<Artifact> artifacts = plugin.artifactExtractors().getFirst().extract(projectRoot, context);

        assertThat(context.diagnostics()).isEmpty();
        assertThat(artifacts).extracting(Artifact::id).containsExactly(
                "db.table:catalog=@missing;schema=@missing;table=u:CUSTOMER");
        assertThat(artifacts.get(0).evidence().get(0).sourcePath()).isEqualTo("db/customer.sql");
    }

    @Test
    void pluginEmitsMalformedSettingsDiagnosticThroughContext(@TempDir Path projectRoot) throws IOException {
        Path schema = projectRoot.resolve("db/customer.sql");
        Files.createDirectories(schema.getParent());
        Files.writeString(schema, "CREATE TABLE customer (id INT);\n");
        Map<String, Object> innerSettings = Map.of("roots", "db");
        Map<String, Object> pluginSettings = Map.of("sql-schema", innerSettings);
        ExtractionContext context = context(projectRoot, pluginSettings);

        List<Artifact> artifacts = plugin.artifactExtractors().getFirst().extract(projectRoot, context);

        assertThat(artifacts).extracting(Artifact::id).containsExactly(
                "db.table:catalog=@missing;schema=@missing;table=u:CUSTOMER");
        assertThat(context.diagnostics()).hasSize(1);
        Diagnostic d = context.diagnostics().get(0);
        assertThat(d.code()).isEqualTo("sql-schema.malformed_settings");
        assertThat(d.severity()).isEqualTo(io.effective.retrieval.core.api.model.DiagnosticSeverity.WARN);
        assertThat(d.producer()).isEqualTo("sql-schema");
        assertThat(d.sourceLocation()).isEqualTo("retrieval-profile.yml");
        assertThat(d.message()).contains("roots").contains("String").contains("List<String>");
        assertThat(d.recommendedAction())
                .isEqualTo("Set roots to a YAML list of project-root-relative paths, e.g., roots: [\"db\", \"database/schema\"].");
    }

    private ExtractionContext context(Path projectRoot, Map<String, Object> pluginSettings) {
        ProjectProfile profile = new ProjectProfile("test", projectRoot, List.of(), List.of(),
                pluginSettings, List.of(), Map.of(), "test");
        return new ExtractionContext(profile, query -> {
            throw new AssertionError("Artifact lookup was not expected");
        });
    }
}
