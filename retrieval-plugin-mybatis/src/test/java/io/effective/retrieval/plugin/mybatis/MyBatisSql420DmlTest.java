package io.effective.retrieval.plugin.mybatis;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.Link;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static io.effective.retrieval.plugin.mybatis.MyBatisSql420Fixture.analysis;
import static io.effective.retrieval.plugin.mybatis.MyBatisSql420Fixture.assertComplete;
import static io.effective.retrieval.plugin.mybatis.MyBatisSql420Fixture.assertSingleSupport;
import static io.effective.retrieval.plugin.mybatis.MyBatisSql420Fixture.dependency;
import static io.effective.retrieval.plugin.mybatis.MyBatisSql420Fixture.path;
import static io.effective.retrieval.plugin.mybatis.MyBatisSql420Fixture.statementId;
import static io.effective.retrieval.plugin.mybatis.MyBatisSql420Fixture.table;
import static io.effective.retrieval.plugin.mybatis.MyBatisSql420Fixture.tableId;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

/** Dialect-specific DML through the plugin artifact and link entry points. */
class MyBatisSql420DmlTest {
    @TempDir Path project;

    @Test
    void postgresqlUpdateTraversesParenthesizedJoinAndKeepsReturningOnTheWriteTarget() throws IOException {
        var fixture = new MyBatisSql420Fixture(project);
        fixture.mapper("OrdersMapper.xml", "sample.PostgreSqlOrders", """
                <update id="applyScores">UPDATE audit.orders AS dest SET score=stage.score FROM (sales.orders AS base INNER JOIN sales.scores AS stage ON base.id=stage.id) WHERE dest.id=stage.id RETURNING dest.id</update>
                """);

        var indexed = fixture.index();
        String statement = statementId("sample.PostgreSqlOrders", "applyScores");
        String destination = table("AUDIT", "ORDERS");
        String inputOrders = table("SALES", "ORDERS");
        String scores = table("SALES", "SCORES");
        assertThat(indexed.tableIds()).containsExactlyInAnyOrder(destination, inputOrders, scores);
        assertThat(indexed.from(statement)).extracting(Link::type, Link::targetId, link -> link.confidence().weight())
                .containsExactlyInAnyOrder(tuple("writes", destination, 0.85),
                        tuple("reads", inputOrders, 0.85), tuple("reads", scores, 0.85));
        assertThat(indexed.from(statement)).allSatisfy(link -> {
            assertSingleSupport(link, path("OrdersMapper.xml"), 2, Confidence.INFERRED);
            assertThat(dependency(link)).containsEntry("applicability", "COMMON");
        });
        var artifact = indexed.artifact(statement);
        assertComplete(artifact);
        assertThat(artifact.fields()).containsEntry("sqlType", "UPDATE")
                .containsEntry("tables", List.of("orders", "scores"));
        assertThat(indexed.diagnosticsFor(statement)).isEmpty();
        assertThat(indexed.artifact(destination).fields()).containsEntry("schemaNormalized", "AUDIT");
        assertThat(indexed.artifact(inputOrders).fields()).containsEntry("schemaNormalized", "SALES");
    }

    @Test
    void postgresqlDeleteUsingListKeepsEverySourceAndNeverTreatsReturningAsAnotherRead() throws IOException {
        var fixture = new MyBatisSql420Fixture(project);
        fixture.mapper("ExpiryMapper.xml", "sample.PostgreSqlExpiry", """
                <delete id="purge">DELETE FROM audit.orders AS dest USING sales.orders AS src, sales.expiry e WHERE dest.id=src.id AND src.id=e.id RETURNING dest.id</delete>
                """);

        var indexed = fixture.index();
        String statement = statementId("sample.PostgreSqlExpiry", "purge");
        String deleted = table("AUDIT", "ORDERS");
        String orderSource = table("SALES", "ORDERS");
        String expiry = table("SALES", "EXPIRY");
        assertThat(indexed.from(statement)).extracting(Link::targetId, Link::type, Link::confidence)
                .containsExactlyInAnyOrder(tuple(deleted, "writes", Confidence.INFERRED),
                        tuple(orderSource, "reads", Confidence.INFERRED), tuple(expiry, "reads", Confidence.INFERRED));
        assertThat(indexed.tableIds()).containsExactlyInAnyOrder(deleted, orderSource, expiry);
        assertThat(indexed.from(statement)).allSatisfy(link ->
                assertSingleSupport(link, path("ExpiryMapper.xml"), 2, Confidence.INFERRED));
        var delete = indexed.artifact(statement);
        assertComplete(delete);
        assertThat((List<?>) analysis(delete).get("dependencies")).hasSize(3);
        assertThat(delete.fields()).containsEntry("tables", List.of("expiry", "orders"));
        assertThat(indexed.diagnosticsFor(statement)).isEmpty();
    }

    @Test
    void tSqlOutputNamesStayPseudoTablesEvenWhenAnotherMappingReadsTheirPhysicalNames() throws IOException {
        var fixture = new MyBatisSql420Fixture(project);
        fixture.mapper("SqlServerMapper.xml", "sample.SqlServer", """
                <update id="change">UPDATE [Audit].[Orders] SET flag=1 OUTPUT deleted.flag, inserted.flag WHERE id=3</update>
                <select id="actualNames">SELECT 1 FROM dbo.inserted CROSS JOIN dbo.deleted</select>
                """);

        var indexed = fixture.index();
        String change = statementId("sample.SqlServer", "change");
        String actual = statementId("sample.SqlServer", "actualNames");
        String written = tableId("@missing", "q:Audit", "q:Orders");
        String inserted = table("DBO", "INSERTED");
        String deleted = table("DBO", "DELETED");
        assertThat(indexed.from(change)).extracting(Link::type, Link::targetId, Link::confidence)
                .containsExactly(tuple("writes", written, Confidence.INFERRED));
        assertThat(indexed.from(actual)).extracting(Link::type, Link::targetId, Link::confidence)
                .containsExactlyInAnyOrder(tuple("reads", inserted, Confidence.INFERRED),
                        tuple("reads", deleted, Confidence.INFERRED));
        assertThat(indexed.tableIds()).containsExactlyInAnyOrder(written, inserted, deleted);
        assertThat(indexed.artifact(written).fields()).containsEntry("schemaQuoted", true)
                .containsEntry("tableQuoted", true).containsEntry("tableOriginal", "Orders");
        assertSingleSupport(indexed.link(change, "writes", written), path("SqlServerMapper.xml"), 2,
                Confidence.INFERRED);
        assertThat(indexed.from(actual)).allSatisfy(link ->
                assertSingleSupport(link, path("SqlServerMapper.xml"), 3, Confidence.INFERRED));
        assertComplete(indexed.artifact(change));
        assertComplete(indexed.artifact(actual));
        assertThat(indexed.diagnostics()).isEmpty();
    }

    @Test
    void mysqlLimitedUpdateKeepsPredicateSourceAndItsOwnEvidence() throws IOException {
        var fixture = new MyBatisSql420Fixture(project);
        fixture.mapper("LimitedUpdateMapper.xml", "sample.LimitedUpdate", """
                <update id="apply">UPDATE audit.orders SET flag=1 WHERE score &gt; (SELECT AVG(score) FROM sales.scores) ORDER BY id LIMIT 4</update>
                """);

        var indexed = fixture.index();
        String statement = statementId("sample.LimitedUpdate", "apply");
        String orders = table("AUDIT", "ORDERS");
        String scores = table("SALES", "SCORES");
        assertThat(indexed.from(statement)).extracting(Link::type, Link::targetId, Link::confidence)
                .containsExactlyInAnyOrder(tuple("writes", orders, Confidence.INFERRED),
                        tuple("reads", scores, Confidence.INFERRED));
        assertThat(indexed.tableIds()).containsExactlyInAnyOrder(orders, scores);
        assertThat(indexed.from(statement)).allSatisfy(link ->
                assertSingleSupport(link, path("LimitedUpdateMapper.xml"), 2, Confidence.INFERRED));
        assertComplete(indexed.artifact(statement));
        assertThat(indexed.diagnosticsFor(statement)).isEmpty();
    }

    @Test
    void mysqlLimitedDeleteDoesNotTurnOrderByOrLimitIntoATableReference() throws IOException {
        var fixture = new MyBatisSql420Fixture(project);
        fixture.mapper("LimitedDeleteMapper.xml", "sample.LimitedDelete", """
                <delete id="purge">DELETE FROM audit.orders WHERE id IN (SELECT id FROM stage.stale) ORDER BY id LIMIT 5</delete>
                """);

        var indexed = fixture.index();
        String statement = statementId("sample.LimitedDelete", "purge");
        String orders = table("AUDIT", "ORDERS");
        String stale = table("STAGE", "STALE");
        assertThat(indexed.from(statement)).extracting(Link::type, Link::targetId, Link::confidence)
                .containsExactlyInAnyOrder(tuple("writes", orders, Confidence.INFERRED),
                        tuple("reads", stale, Confidence.INFERRED));
        assertThat(indexed.tableIds()).containsExactlyInAnyOrder(orders, stale);
        assertThat(indexed.from(statement)).allSatisfy(link ->
                assertSingleSupport(link, path("LimitedDeleteMapper.xml"), 2, Confidence.INFERRED));
        var artifact = indexed.artifact(statement);
        assertComplete(artifact);
        assertThat(artifact.fields()).containsEntry("statementKind", "delete")
                .containsEntry("tables", List.of("orders", "stale"));
    }

    @Test
    void postgresqlReturningInsertStillVisitsScalarReadsInsideEveryValuesRow() throws IOException {
        var fixture = new MyBatisSql420Fixture(project);
        fixture.mapper("DefaultIdsMapper.xml", "sample.DefaultIds", """
                <insert id="save">INSERT INTO audit.orders (id) VALUES (1), ((SELECT id FROM stage.defaults)), ((SELECT id FROM stage.next_batch)) RETURNING id</insert>
                """);

        var indexed = fixture.index();
        String statement = statementId("sample.DefaultIds", "save");
        String orders = table("AUDIT", "ORDERS");
        String defaults = table("STAGE", "DEFAULTS");
        String batch = table("STAGE", "NEXT_BATCH");
        assertThat(indexed.tableIds()).containsExactlyInAnyOrder(orders, defaults, batch);
        assertThat(indexed.from(statement)).extracting(Link::type, Link::targetId, Link::confidence)
                .containsExactlyInAnyOrder(tuple("writes", orders, Confidence.INFERRED),
                        tuple("reads", defaults, Confidence.INFERRED), tuple("reads", batch, Confidence.INFERRED));
        assertThat(indexed.from(statement)).allSatisfy(link ->
                assertSingleSupport(link, path("DefaultIdsMapper.xml"), 2, Confidence.INFERRED));
        assertComplete(indexed.artifact(statement));
    }

    @Test
    void oracleMergeUsingIsUnsupportedAndCannotBorrowOtherMappingsForItsRoles() throws IOException {
        var fixture = new MyBatisSql420Fixture(project);
        fixture.mapper("MergeMapper.xml", "sample.Merge", """
                <update id="mergeBatch">MERGE INTO audit.orders dst USING (SELECT id FROM stage.feed) src ON (src.id=dst.id) WHEN MATCHED THEN UPDATE SET dst.flag=1 WHEN NOT MATCHED THEN INSERT (id, flag) VALUES (src.id, 0)</update>
                """);
        fixture.mapper("ReportsMapper.xml", "sample.Reports", """
                <select id="inspect">SELECT 1 FROM audit.orders JOIN stage.feed ON 1=1</select>
                """);

        var indexed = fixture.index();
        String merge = statementId("sample.Merge", "mergeBatch");
        String inspect = statementId("sample.Reports", "inspect");
        String target = table("AUDIT", "ORDERS");
        String source = table("STAGE", "FEED");
        assertThat(indexed.tableIds()).containsExactlyInAnyOrder(target, source);
        assertThat(indexed.from(merge)).isEmpty();
        assertThat(indexed.from(inspect)).extracting(Link::type, Link::targetId, Link::confidence)
                .containsExactlyInAnyOrder(tuple("reads", target, Confidence.INFERRED),
                        tuple("reads", source, Confidence.INFERRED));
        assertThat(indexed.from(inspect)).allSatisfy(link ->
                assertSingleSupport(link, path("ReportsMapper.xml"), 2, Confidence.INFERRED));
        Artifact mergeDeclaration = indexed.artifact(merge);
        assertThat(analysis(mergeDeclaration)).containsEntry("coverage", "INCOMPLETE")
                .containsEntry("reasonCodes", List.of("unsupported_sql"))
                .containsEntry("dependencies", List.of());
        assertThat(mergeDeclaration.fields()).containsEntry("tables", List.of());
        assertThat(mergeDeclaration.evidence()).singleElement().satisfies(evidence -> {
            assertThat(evidence.sourcePath()).isEqualTo(path("MergeMapper.xml"));
            assertThat(evidence.lineStart()).isEqualTo(2);
            assertThat(evidence.lineEnd()).isEqualTo(2);
        });
        assertThat(indexed.diagnosticsFor(merge)).extracting(Diagnostic::code,
                d -> d.details().get("reason"), d -> d.details().get("targetEmitted"))
                .containsExactlyInAnyOrder(tuple("mybatis.dynamic_sql_unresolved", "unsupported_sql", false),
                        tuple("mybatis.sql_fallback", "unsupported_sql", false));
        assertThat(indexed.tableEvidence(source)).extracting(Evidence::sourcePath)
                .containsExactly(path("ReportsMapper.xml"));
        assertThat(indexed.diagnosticsFor(inspect)).isEmpty();
        assertComplete(indexed.artifact(inspect));
    }
}
