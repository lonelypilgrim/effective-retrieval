package io.effective.retrieval.plugin.sql;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

class SqlSchemaExtractorEvidenceHardeningTest {
    @Test
    void extractsMultiLineDeclarationsWithExactEvidenceAndIgnoresCommentsAndStrings(@TempDir Path project)
            throws IOException {
        Path schema = writeSchema(project, """
                -- CREATE TABLE COMMENT_ONLY (ID int);
                INSERT INTO LOGS(TEXT) VALUES ('CREATE TABLE STRING_ONLY (ID int)');
                CREATE TABLE SALES.ORDERS (
                    ID int,
                    STATUS varchar(20)
                );

                /* CREATE TABLE BLOCK_COMMENT (ID int); */
                CREATE TABLE "Sales"."OrderLine" (
                    ID int
                );
                """);

        List<Artifact> artifacts = new SqlSchemaExtractor().extract(project);

        assertThat(artifacts).extracting(Artifact::id).containsExactly(
                "db.table:catalog=@missing;schema=u:SALES;table=u:ORDERS",
                "db.table:catalog=@missing;schema=q:Sales;table=q:OrderLine");
        assertThat(artifacts.get(0).evidence()).singleElement().satisfies(evidence -> {
            assertThat(evidence.sourcePath()).isEqualTo(project.relativize(schema).toString());
            assertThat(evidence.lineStart()).isEqualTo(3);
            assertThat(evidence.lineEnd()).isEqualTo(6);
            assertThat(evidence.snippet()).contains("CREATE TABLE SALES.ORDERS");
            assertThat(evidence.confidence()).isEqualTo(Confidence.EXACT);
        });
        assertThat(artifacts.get(1).evidence()).singleElement().satisfies(evidence -> {
            assertThat(evidence.lineStart()).isEqualTo(9);
            assertThat(evidence.lineEnd()).isEqualTo(11);
            assertThat(evidence.confidence()).isEqualTo(Confidence.EXACT);
        });
    }

    @Test
    void reportsMalformedAndReducedPrecisionSqlWithoutStoppingOtherDeclarations(@TempDir Path project)
            throws IOException {
        writeSchema(project, """
                CREATE TABLE VALID_TABLE (ID int);
                CREATE TABLE ;
                CREATE TABLE NO_TERMINATOR (
                    ID int
                )
                """);

        SqlSchemaExtractor extractor = new SqlSchemaExtractor();

        assertThat(extractor.extract(project)).extracting(Artifact::id).containsExactly(
                "db.table:catalog=@missing;schema=@missing;table=u:VALID_TABLE",
                "db.table:catalog=@missing;schema=@missing;table=u:NO_TERMINATOR");
        assertThat(extractor.diagnostics(project)).extracting(Diagnostic::code).containsExactly(
                "sql.parse_failure",
                "sql.reduced_precision");
        assertThat(extractor.diagnostics(project)).allSatisfy(diagnostic -> {
            assertThat(diagnostic.producer()).isEqualTo("sql-schema");
            assertThat(diagnostic.sourceLocation()).endsWith("db/schema.sql");
        });
    }

    @Test
    void repeatedExtractionReturnsDeterministicArtifactsAndDiagnostics(@TempDir Path project) throws IOException {
        writeSchema(project, """
                CREATE TABLE SALES.ORDERS (ID int);
                CREATE TABLE NO_TERMINATOR (ID int)
                """);

        SqlSchemaExtractor extractor = new SqlSchemaExtractor();

        assertThat(extractor.extract(project)).extracting(Artifact::id)
                .containsExactlyElementsOf(extractor.extract(project).stream().map(Artifact::id).toList());
        assertThat(extractor.diagnostics(project)).extracting(Diagnostic::code)
                .containsExactlyElementsOf(extractor.diagnostics(project).stream().map(Diagnostic::code).toList());
    }

    @Test
    void escapedQuotesAndSemicolonsInsideStringsDoNotSplitStatementsOrCreateTables(@TempDir Path project)
            throws IOException {
        writeSchema(project, """
                INSERT INTO LOGS(TEXT) VALUES ('it''s not DDL; CREATE TABLE FAKE (ID int)');
                CREATE TABLE REAL_TABLE (
                    ID int
                );
                """);

        List<Artifact> artifacts = new SqlSchemaExtractor().extract(project);

        assertThat(artifacts).singleElement().satisfies(artifact -> {
            assertThat(artifact.id()).isEqualTo("db.table:catalog=@missing;schema=@missing;table=u:REAL_TABLE");
            assertThat(artifact.evidence().getFirst().lineStart()).isEqualTo(2);
            assertThat(artifact.evidence().getFirst().lineEnd()).isEqualTo(4);
        });
    }

    @Test
    void quotesInsideMaskedCommentsAndStringsDoNotCorruptStatementBoundaries(@TempDir Path project)
            throws IOException {
        writeSchema(project, """
                -- Comment contains " and ; but is not an identifier
                INSERT INTO LOGS(TEXT) VALUES ('string contains " and ; but is not an identifier');
                CREATE TABLE FIRST_TABLE (ID int);
                /* Block comment contains ` and [ plus ; */
                CREATE TABLE SECOND_TABLE (ID int);
                """);

        List<Artifact> artifacts = new SqlSchemaExtractor().extract(project);

        assertThat(artifacts).extracting(Artifact::id).containsExactly(
                "db.table:catalog=@missing;schema=@missing;table=u:FIRST_TABLE",
                "db.table:catalog=@missing;schema=@missing;table=u:SECOND_TABLE");
        assertThat(artifacts).allSatisfy(artifact ->
                assertThat(artifact.evidence().getFirst().confidence()).isEqualTo(Confidence.EXACT));
    }

    private Path writeSchema(Path project, String sql) throws IOException {
        Path schema = project.resolve("db/schema.sql");
        Files.createDirectories(schema.getParent());
        Files.writeString(schema, sql);
        return schema;
    }
}
