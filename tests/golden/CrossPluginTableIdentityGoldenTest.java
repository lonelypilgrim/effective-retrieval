package golden;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DatabaseTableIdentity;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import io.effective.retrieval.plugin.mybatis.MyBatisTableLinkExtractor;
import io.effective.retrieval.plugin.sql.SqlSchemaExtractor;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

class CrossPluginTableIdentityGoldenTest {
    @Test
    void sameNamedTablesInDifferentSchemasRemainSeparateGraphNodes() {
        Evidence evidence = new Evidence("golden", "db/schema.sql", 1, 1, "ORDERS", "fixture", Confidence.EXACT);
        DatabaseTableIdentity sales = DatabaseTableIdentity.qualified(null, "SALES", "ORDERS", "sql.ddl");
        DatabaseTableIdentity archive = DatabaseTableIdentity.qualified(null, "ARCHIVE", "ORDERS", "sql.ddl");
        Artifact salesTable = table(sales, evidence);
        Artifact archiveTable = table(archive, evidence);
        Artifact salesDao = artifact("java.class:com.acme.SalesOrderDao", "java.class", evidence);
        Artifact archiveDao = artifact("java.class:com.acme.ArchiveOrderDao", "java.class", evidence);
        Link salesLink = link(salesDao.id(), salesTable.id(), evidence);
        Link archiveLink = link(archiveDao.id(), archiveTable.id(), evidence);

        var snapshot = new GraphSnapshotStore().build("artifacts-1", "graph-1",
                List.of(salesDao, archiveDao, salesTable, archiveTable), List.of(salesLink, archiveLink));

        GraphTraversalService traversal = new GraphTraversalService();
        assertThat(salesTable.id()).isNotEqualTo(archiveTable.id());
        assertThat(traversal.forwardPaths(snapshot, salesDao.id(), salesTable.id(), 2))
                .containsExactly(List.of(salesDao.id(), salesTable.id()));
        assertThat(traversal.forwardPaths(snapshot, salesDao.id(), archiveTable.id(), 2)).isEmpty();
        assertThat(traversal.forwardPaths(snapshot, archiveDao.id(), archiveTable.id(), 2))
                .containsExactly(List.of(archiveDao.id(), archiveTable.id()));
    }

    @Test
    void sqlSchemaExtractorProducesLineAwareCanonicalTableGolden(@TempDir Path project) throws IOException {
        Path db = Files.createDirectories(project.resolve("db"));
        Files.writeString(db.resolve("schema.sql"), """
                -- ORDERS appears in a comment only
                CREATE TABLE SALES.ORDER_LINES (
                    ID BIGINT PRIMARY KEY,
                    ORDER_ID BIGINT NOT NULL
                );
                """);

        List<Artifact> artifacts = new SqlSchemaExtractor().extract(project);

        assertThat(artifacts).singleElement().satisfies(artifact -> {
            assertThat(artifact.id()).isEqualTo("db.table:catalog=@missing;schema=u:SALES;table=u:ORDER_LINES");
            assertThat(artifact.fields()).containsEntry("legacyId", "db.table:ORDER_LINES")
                    .containsEntry("schemaOriginal", "SALES")
                    .containsEntry("catalogMissing", true);
            assertThat(artifact.evidence()).singleElement().satisfies(evidence -> {
                assertThat(evidence.sourcePath()).isEqualTo("db/schema.sql");
                assertThat(evidence.lineStart()).isEqualTo(2);
                assertThat(evidence.lineEnd()).isEqualTo(5);
                assertThat(evidence.confidence()).isEqualTo(Confidence.EXACT);
            });
        });
    }

    @Test
    void myBatisExtractorKeepsStaticJoinLinksAndDynamicTargetsSeparateInGoldenGraph() {
        MyBatisTableLinkExtractor extractor = new MyBatisTableLinkExtractor();
        Artifact staticStatement = statement("selectJoined",
                "SELECT * FROM SALES.ORDERS o JOIN ARCHIVE.ORDER_AUDIT a USING (ORDER_ID)");
        Artifact dynamicStatement = statement("selectDynamic", "SELECT * FROM ${tenantTable}");

        List<Link> staticLinks = extractor.extract(List.of(staticStatement));
        List<Link> dynamicLinks = extractor.extract(List.of(dynamicStatement));
        List<Diagnostic> dynamicDiagnostics = extractor.diagnostics(List.of(dynamicStatement));

        assertThat(staticLinks).extracting(Link::targetId).containsExactly(
                "db.table:catalog=@missing;schema=u:SALES;table=u:ORDERS",
                "db.table:catalog=@missing;schema=u:ARCHIVE;table=u:ORDER_AUDIT");
        assertThat(dynamicLinks).isEmpty();
        assertThat(dynamicDiagnostics).singleElement().satisfies(diagnostic -> {
            assertThat(diagnostic.code()).isEqualTo("mybatis.dynamic_sql_unresolved");
            assertThat(diagnostic.details()).containsEntry("reason", "dynamic_table_substitution")
                    .containsEntry("targetEmitted", false);
        });
    }

    private Artifact table(DatabaseTableIdentity identity, Evidence evidence) {
        return new Artifact(identity.id(), "db.table", "orders", identity.table().original(), identity.qualifiedName(),
                "Database table " + identity.qualifiedName(), identity.qualifiedName(), "db/schema.sql",
                identity.fields(), "golden", "artifacts-1", List.of(evidence));
    }

    private Artifact artifact(String id, String kind, Evidence evidence) {
        return new Artifact(id, kind, "orders", id.substring(id.indexOf(':') + 1), id, "summary", id,
                evidence.sourcePath(), Map.of(), "golden", "artifacts-1", List.of(evidence));
    }

    private Link link(String source, String target, Evidence evidence) {
        return new Link(source + ":reads:" + target, source, target, "reads", Confidence.EXACT,
                "fixture", Map.of(), "golden", "graph-1", List.of(evidence));
    }

    private Artifact statement(String name, String sql) {
        Evidence evidence = new Evidence("mybatis", "src/main/resources/OrderMapper.xml", 3, 5, sql,
                "MyBatis select statement", Confidence.EXACT);
        return new Artifact("mybatis.statement:OrderMapper." + name, "mybatis.statement", "root", name,
                "OrderMapper." + name, "summary", sql, "src/main/resources/OrderMapper.xml:L3-L5",
                Map.of("sql", sql, "statementKind", "select"), "mybatis", "artifacts-1", List.of(evidence));
    }
}
