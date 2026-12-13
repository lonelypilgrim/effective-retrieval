package io.effective.retrieval.plugin.sql;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.plugin.sdk.FileSelector;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Feature 098 — the sql-schema walk honors the project-wide file selector (FR-002/FR-003). */
class SqlSchemaExtractorFileSelectionTest {

    @TempDir
    Path projectRoot;

    private static final String DDL = "CREATE TABLE keep_table (id INT PRIMARY KEY);\n";

    @Test
    void excludedSqlYieldsNoArtifact() throws IOException {
        write("db/schema.sql", DDL);
        write("db/excluded/schema.sql", DDL);

        List<Artifact> artifacts = new SqlSchemaExtractor()
                .extractWithDiagnostics(projectRoot, SqlSchemaConfig.DEFAULT,
                        FileSelector.of(List.of(), List.of("**/excluded/**"))::accepts)
                .artifacts();

        assertThat(artifacts).isNotEmpty();
        assertThat(artifacts).extracting(Artifact::sourceLocation)
                .noneMatch(path -> path.replace('\\', '/').contains("excluded/"));
    }

    private void write(String relative, String content) throws IOException {
        Path file = projectRoot.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }
}
