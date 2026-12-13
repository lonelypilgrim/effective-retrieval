package io.effective.retrieval.plugin.sql;

import io.effective.retrieval.core.api.model.Artifact;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

class SqlSchemaExtractorTest {
    @Test
    void extractsDdlTablesAndIgnoresNoTableScripts() {
        SqlSchemaExtractor extractor = new SqlSchemaExtractor();
        List<Artifact> artifacts = extractor.extract(Path.of("samples/sample-enterprise-app"));

        assertThat(artifacts).extracting(Artifact::id)
                .contains("db.table:catalog=@missing;schema=@missing;table=u:ORDERS");
    }

    @Test
    void extractsQualifiedAndQuotedTableIdentities(@TempDir Path project) throws IOException {
        Path file = project.resolve("db/schema.sql");
        Files.createDirectories(file.getParent());
        Files.writeString(file, """
                CREATE TABLE ORDERS (ID int);
                CREATE TABLE SALES.ORDERS (ID int);
                CREATE TABLE ERP.SALES.ORDERS (ID int);
                CREATE TABLE "Sales"."OrderLine" (ID int);
                """);

        List<Artifact> artifacts = new SqlSchemaExtractor().extract(project);

        assertThat(artifacts).extracting(Artifact::id).containsExactly(
                "db.table:catalog=@missing;schema=@missing;table=u:ORDERS",
                "db.table:catalog=@missing;schema=u:SALES;table=u:ORDERS",
                "db.table:catalog=u:ERP;schema=u:SALES;table=u:ORDERS",
                "db.table:catalog=@missing;schema=q:Sales;table=q:OrderLine");
        Artifact schemaQualified = artifacts.get(1);
        assertThat(schemaQualified.fields())
                .containsEntry("legacyId", "db.table:ORDERS")
                .containsEntry("schemaOriginal", "SALES")
                .containsEntry("tableNormalized", "ORDERS")
                .containsEntry("qualifierSource", "sql.ddl");
    }
}
