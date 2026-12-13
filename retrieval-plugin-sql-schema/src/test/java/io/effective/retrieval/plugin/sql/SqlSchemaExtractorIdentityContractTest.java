package io.effective.retrieval.plugin.sql;

import io.effective.retrieval.core.api.model.Artifact;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

class SqlSchemaExtractorIdentityContractTest {
    @Test
    void unqualifiedSchemaAndCatalogQualifiedTablesEmitOneFixedShapeContract(@TempDir Path project)
            throws IOException {
        Path schema = writeSchema(project, """
                CREATE TABLE ORDERS (ID int);
                CREATE TABLE SALES.ORDERS (ID int);
                CREATE TABLE ERP.SALES.ORDERS (ID int);
                """);

        List<Artifact> artifacts = new SqlSchemaExtractor().extract(project);

        assertThat(artifacts).hasSize(3);
        assertThat(artifacts).extracting(Artifact::id).containsExactly(
                "db.table:catalog=@missing;schema=@missing;table=u:ORDERS",
                "db.table:catalog=@missing;schema=u:SALES;table=u:ORDERS",
                "db.table:catalog=u:ERP;schema=u:SALES;table=u:ORDERS");
        assertTable(artifacts.get(0), "ORDERS", "ORDERS", "db.table:ORDERS",
                true, true, null, null, schema);
        assertTable(artifacts.get(1), "ORDERS", "SALES.ORDERS", "db.table:ORDERS",
                false, true, "SALES", null, schema);
        assertTable(artifacts.get(2), "ORDERS", "ERP.SALES.ORDERS", "db.table:ORDERS",
                false, false, "SALES", "ERP", schema);
    }

    @Test
    void sameNamedTablesInDifferentSchemasRemainDistinctArtifacts(@TempDir Path project) throws IOException {
        writeSchema(project, """
                CREATE TABLE SALES.ORDERS (ID int);
                CREATE TABLE ARCHIVE.ORDERS (ID int);
                CREATE TABLE AUDIT.ORDERS (ID int);
                """);

        List<Artifact> artifacts = new SqlSchemaExtractor().extract(project);

        assertThat(artifacts).extracting(Artifact::id).containsExactly(
                "db.table:catalog=@missing;schema=u:SALES;table=u:ORDERS",
                "db.table:catalog=@missing;schema=u:ARCHIVE;table=u:ORDERS",
                "db.table:catalog=@missing;schema=u:AUDIT;table=u:ORDERS");
        assertThat(artifacts).extracting(artifact -> artifact.fields().get("legacyId"))
                .containsExactly("db.table:ORDERS", "db.table:ORDERS", "db.table:ORDERS");
        assertThat(artifacts).extracting(Artifact::qualifiedName)
                .containsExactly("SALES.ORDERS", "ARCHIVE.ORDERS", "AUDIT.ORDERS");
    }

    @Test
    void quotedIdentifiersPreserveExactCaseAndQuoteFlags(@TempDir Path project) throws IOException {
        writeSchema(project, """
                CREATE TABLE "Sales"."Orders" (ID int);
                CREATE TABLE `Archive`.`Orders` (ID int);
                CREATE TABLE [Audit].[Orders] (ID int);
                """);

        List<Artifact> artifacts = new SqlSchemaExtractor().extract(project);

        assertThat(artifacts).extracting(Artifact::id).containsExactly(
                "db.table:catalog=@missing;schema=q:Sales;table=q:Orders",
                "db.table:catalog=@missing;schema=q:Archive;table=q:Orders",
                "db.table:catalog=@missing;schema=q:Audit;table=q:Orders");
        assertQuoted(artifacts.get(0), "Sales", "Orders");
        assertQuoted(artifacts.get(1), "Archive", "Orders");
        assertQuoted(artifacts.get(2), "Audit", "Orders");
    }

    @Test
    void reservedCharactersAreEncodedInSqlTableIdentity(@TempDir Path project) throws IOException {
        writeSchema(project, """
                CREATE TABLE "sa=les"."order;line%2026" (ID int);
                """);

        Artifact artifact = new SqlSchemaExtractor().extract(project).getFirst();

        assertThat(artifact.id()).isEqualTo(
                "db.table:catalog=@missing;schema=q:sa%3Dles;table=q:order%3Bline%252026");
        assertThat(artifact.qualifiedName()).isEqualTo("sa=les.order;line%2026");
        assertThat(artifact.fields())
                .containsEntry("schemaOriginal", "sa=les")
                .containsEntry("tableOriginal", "order;line%2026")
                .containsEntry("schemaQuoted", true)
                .containsEntry("tableQuoted", true)
                .containsEntry("legacyId", "db.table:order;line%2026");
    }

    @Test
    void evidenceAndProducerStaySourceBackedAfterIdentityMigration(@TempDir Path project) throws IOException {
        Path schema = writeSchema(project, "CREATE TABLE SALES.ORDERS (ID int);");

        Artifact artifact = new SqlSchemaExtractor().extract(project).getFirst();

        assertThat(artifact.producer()).isEqualTo("sql-schema");
        assertThat(artifact.generationId()).isEqualTo("artifacts-1");
        assertThat(artifact.sourceLocation()).isEqualTo(project.relativize(schema).toString());
        assertThat(artifact.evidence()).singleElement().satisfies(evidence -> {
            assertThat(evidence.producer()).isEqualTo("sql-schema");
            assertThat(evidence.sourcePath()).isEqualTo(project.relativize(schema).toString());
            assertThat(evidence.lineStart()).isEqualTo(1);
            assertThat(evidence.lineEnd()).isEqualTo(1);
            assertThat(evidence.reason()).isEqualTo("DDL table declaration");
            assertThat(evidence.confidence().name()).isEqualTo("EXACT");
        });
    }

    @Test
    void extractorIgnoresNonCreateTableStatementsWithoutInventingTables(@TempDir Path project) throws IOException {
        writeSchema(project, """
                CREATE INDEX IDX_ORDERS ON SALES.ORDERS(ID);
                ALTER TABLE SALES.ORDERS ADD STATUS varchar(20);
                DROP TABLE ARCHIVE.ORDERS;
                """);

        List<Artifact> artifacts = new SqlSchemaExtractor().extract(project);

        // Feature 509 (FR-003) moved this expectation: ALTER TABLE and CREATE INDEX now make the file a
        // sql.script that REFERENCES SALES.ORDERS, but the contract this test names still holds: no
        // db.table is invented for a table the file never creates.
        assertThat(artifacts).noneMatch(a -> a.kind().equals("db.table"));
        assertThat(artifacts).extracting(Artifact::id).containsExactly("sql.script:db/schema.sql");
    }

    private Path writeSchema(Path project, String sql) throws IOException {
        Path schema = project.resolve("db/schema.sql");
        Files.createDirectories(schema.getParent());
        Files.writeString(schema, sql);
        return schema;
    }

    private void assertTable(
            Artifact artifact,
            String name,
            String qualifiedName,
            String legacyId,
            boolean schemaMissing,
            boolean catalogMissing,
            String schema,
            String catalog,
            Path source
    ) {
        assertThat(artifact.kind()).isEqualTo("db.table");
        assertThat(artifact.module()).isEqualTo("root");
        assertThat(artifact.name()).isEqualTo(name);
        assertThat(artifact.qualifiedName()).isEqualTo(qualifiedName);
        assertThat(artifact.summary()).isEqualTo("Database table " + qualifiedName);
        assertThat(artifact.searchableText()).contains("CREATE TABLE");
        assertThat(artifact.sourceLocation()).endsWith(source.getFileName().toString());
        assertThat(artifact.fields())
                .containsEntry("legacyId", legacyId)
                .containsEntry("tableOriginal", name)
                .containsEntry("tableNormalized", name)
                .containsEntry("tableQuoted", false)
                .containsEntry("schemaMissing", schemaMissing)
                .containsEntry("catalogMissing", catalogMissing)
                .containsEntry("qualifierSource", "sql.ddl");
        if (schema == null) {
            assertThat(artifact.fields()).doesNotContainKeys("schemaOriginal", "schemaNormalized");
        } else {
            assertThat(artifact.fields()).containsEntry("schemaOriginal", schema)
                    .containsEntry("schemaNormalized", schema);
        }
        if (catalog == null) {
            assertThat(artifact.fields()).doesNotContainKeys("catalogOriginal", "catalogNormalized");
        } else {
            assertThat(artifact.fields()).containsEntry("catalogOriginal", catalog)
                    .containsEntry("catalogNormalized", catalog);
        }
    }

    private void assertQuoted(Artifact artifact, String schema, String table) {
        assertThat(artifact.fields())
                .containsEntry("schemaOriginal", schema)
                .containsEntry("schemaNormalized", schema)
                .containsEntry("schemaQuoted", true)
                .containsEntry("tableOriginal", table)
                .containsEntry("tableNormalized", table)
                .containsEntry("tableQuoted", true)
                .containsEntry("legacyId", "db.table:" + table);
    }
}
