package io.effective.retrieval.plugin.mybatis;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.Link;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class MyBatisTableLinkExtractorIdentityContractTest {
    @Test
    void unqualifiedReadUsesFixedCanonicalTargetAndMissingQualifierFields() {
        Artifact statement = statement("selectOrders", "SELECT * FROM ORDERS WHERE ID = #{id}");

        Link link = new MyBatisTableLinkExtractor().extract(List.of(statement)).getFirst();

        assertThat(link.type()).isEqualTo("reads");
        assertThat(link.sourceId()).isEqualTo(statement.id());
        assertThat(link.targetId()).isEqualTo("db.table:catalog=@missing;schema=@missing;table=u:ORDERS");
        assertThat(link.id()).isEqualTo(statement.id() + ":reads:" + link.targetId());
        assertThat(link.confidence()).isEqualTo(Confidence.INFERRED);
        assertThat(link.reason()).isEqualTo("Statement reads ORDERS");
        assertThat(link.fields())
                .containsEntry("legacyId", "db.table:ORDERS")
                .containsEntry("table", "ORDERS")
                .containsEntry("tableOriginal", "ORDERS")
                .containsEntry("tableNormalized", "ORDERS")
                .containsEntry("schemaMissing", true)
                .containsEntry("catalogMissing", true)
                .containsEntry("qualifierSource", "mybatis.sql");
    }

    @Test
    void schemaQualifiedReadUsesSchemaComponentAndKeepsLegacyId() {
        Artifact statement = statement("selectOrders", "SELECT * FROM SALES.ORDERS WHERE ID = #{id}");

        Link link = new MyBatisTableLinkExtractor().extract(List.of(statement)).getFirst();

        assertThat(link.type()).isEqualTo("reads");
        assertThat(link.targetId()).isEqualTo("db.table:catalog=@missing;schema=u:SALES;table=u:ORDERS");
        assertThat(link.fields())
                .containsEntry("legacyId", "db.table:ORDERS")
                .containsEntry("schemaOriginal", "SALES")
                .containsEntry("schemaNormalized", "SALES")
                .containsEntry("schemaMissing", false)
                .containsEntry("catalogMissing", true);
    }

    @Test
    void catalogSchemaQualifiedReadUsesAllKnownComponents() {
        Artifact statement = statement("selectOrders", "SELECT * FROM ERP.SALES.ORDERS WHERE ID = #{id}");

        Link link = new MyBatisTableLinkExtractor().extract(List.of(statement)).getFirst();

        assertThat(link.type()).isEqualTo("reads");
        assertThat(link.targetId()).isEqualTo("db.table:catalog=u:ERP;schema=u:SALES;table=u:ORDERS");
        assertThat(link.fields())
                .containsEntry("catalogOriginal", "ERP")
                .containsEntry("catalogNormalized", "ERP")
                .containsEntry("catalogMissing", false)
                .containsEntry("schemaOriginal", "SALES")
                .containsEntry("schemaNormalized", "SALES")
                .containsEntry("schemaMissing", false);
    }

    @Test
    void updateStatementCreatesWriteLinkWithCanonicalTarget() {
        Artifact statement = statement("updateOrders", "UPDATE ARCHIVE.ORDERS SET STATUS = 'CLOSED'");

        Link link = new MyBatisTableLinkExtractor().extract(List.of(statement)).getFirst();

        assertThat(link.type()).isEqualTo("writes");
        assertThat(link.targetId()).isEqualTo("db.table:catalog=@missing;schema=u:ARCHIVE;table=u:ORDERS");
        assertThat(link.reason()).isEqualTo("Statement writes ARCHIVE.ORDERS");
        assertThat(link.fields())
                .containsEntry("legacyId", "db.table:ORDERS")
                .containsEntry("schemaOriginal", "ARCHIVE")
                .containsEntry("tableOriginal", "ORDERS");
    }

    @Test
    void quotedIdentifiersPreserveExactCaseAndQuoteFlags() {
        Artifact statement = statement("selectOrders", "SELECT * FROM \"Sales\".\"Orders\"");

        Link link = new MyBatisTableLinkExtractor().extract(List.of(statement)).getFirst();

        assertThat(link.targetId()).isEqualTo("db.table:catalog=@missing;schema=q:Sales;table=q:Orders");
        assertThat(link.fields())
                .containsEntry("legacyId", "db.table:Orders")
                .containsEntry("schemaOriginal", "Sales")
                .containsEntry("schemaNormalized", "Sales")
                .containsEntry("schemaQuoted", true)
                .containsEntry("tableOriginal", "Orders")
                .containsEntry("tableNormalized", "Orders")
                .containsEntry("tableQuoted", true);
    }

    @Test
    void bracketAndBacktickIdentifiersAreTreatedAsQuoted() {
        Artifact bracket = statement("selectBracket", "SELECT * FROM [Sales].[Orders]");
        Artifact backtick = statement("selectBacktick", "SELECT * FROM `Archive`.`Orders`");

        List<Link> links = new MyBatisTableLinkExtractor().extract(List.of(bracket, backtick));

        assertThat(links).extracting(Link::targetId).containsExactly(
                "db.table:catalog=@missing;schema=q:Sales;table=q:Orders",
                "db.table:catalog=@missing;schema=q:Archive;table=q:Orders");
        assertThat(links.get(0).fields()).containsEntry("schemaQuoted", true)
                .containsEntry("tableQuoted", true);
        assertThat(links.get(1).fields()).containsEntry("schemaQuoted", true)
                .containsEntry("tableQuoted", true);
    }

    @Test
    void extractorFindsMultipleReadAndWriteReferencesInOneStatementArtifact() {
        // M1: a <select> never scans write anchors, so a read+write blob must carry a non-select
        // kind (here unknown, the multi-anchor default path) to exercise both directions. This is
        // the identity-encoding contract across read AND write refs, not statement-kind routing.
        Artifact statement = statement("moveOrders", "unknown",
                "SELECT * FROM SALES.ORDERS WHERE EXISTS (SELECT 1 FROM ARCHIVE.ORDERS); "
                        + "UPDATE AUDIT.ORDERS SET STATUS = 'SEEN'");

        List<Link> links = new MyBatisTableLinkExtractor().extract(List.of(statement));

        assertThat(links).extracting(Link::type).containsExactly("reads", "reads", "writes");
        assertThat(links).extracting(Link::targetId).containsExactly(
                "db.table:catalog=@missing;schema=u:SALES;table=u:ORDERS",
                "db.table:catalog=@missing;schema=u:ARCHIVE;table=u:ORDERS",
                "db.table:catalog=@missing;schema=u:AUDIT;table=u:ORDERS");
    }

    @Test
    void selectJoinsCreateReadLinksForStaticTargetsWithAliasesAndUsingClauses() {
        Artifact statement = statement("selectJoinedOrders", """
                SELECT *
                FROM SALES.ORDERS o
                LEFT JOIN SALES.CUSTOMERS AS c ON c.ID = o.CUSTOMER_ID
                INNER JOIN ARCHIVE.ORDER_AUDIT a USING (ID)
                """);

        List<Link> links = new MyBatisTableLinkExtractor().extract(List.of(statement));

        assertThat(links).extracting(Link::type).containsExactly("reads", "reads", "reads");
        assertThat(links).extracting(Link::targetId).containsExactly(
                "db.table:catalog=@missing;schema=u:SALES;table=u:ORDERS",
                "db.table:catalog=@missing;schema=u:SALES;table=u:CUSTOMERS",
                "db.table:catalog=@missing;schema=u:ARCHIVE;table=u:ORDER_AUDIT");
    }

    @Test
    void selfJoinCreatesOneReadLinkForDistinctCanonicalTarget() {
        Artifact statement = statement("selectSelfJoin", """
                SELECT *
                FROM SALES.ORDERS parent
                JOIN SALES.ORDERS child ON child.PARENT_ID = parent.ID
                """);

        List<Link> links = new MyBatisTableLinkExtractor().extract(List.of(statement));

        assertThat(links).singleElement().satisfies(link ->
                assertThat(link.targetId()).isEqualTo("db.table:catalog=@missing;schema=u:SALES;table=u:ORDERS"));
    }

    @Test
    void commaJoinNowSplitsPerTableAndLateralStillExcluded() {
        // Feature 247 (FR-002/M-2): old-style comma-joins now SPLIT into one HEURISTIC reads link per
        // table (the dynamic comma-join shape -> HEURISTIC). A LATERAL derived-table alias is still NOT
        // minted as a table; with no literal table left to salvage, the lateral statement yields no link
        // and no residue diagnostic (its only FROM table SALES.ORDERS IS salvaged though).
        Artifact comma = statement("selectComma", "SELECT * FROM SALES.ORDERS o, SALES.CUSTOMERS c");
        Artifact lateral = statement("selectLateral",
                "SELECT * FROM SALES.ORDERS o LEFT JOIN LATERAL (SELECT 1) x ON true");
        MyBatisTableLinkExtractor extractor = new MyBatisTableLinkExtractor();

        List<Link> commaLinks = extractor.extract(List.of(comma));
        assertThat(commaLinks).extracting(Link::targetId).containsExactlyInAnyOrder(
                "db.table:catalog=@missing;schema=u:SALES;table=u:ORDERS",
                "db.table:catalog=@missing;schema=u:SALES;table=u:CUSTOMERS");
        assertThat(commaLinks).allSatisfy(link ->
                assertThat(link.confidence()).isEqualTo(Confidence.HEURISTIC));

        // LATERAL is excluded as a table; the literal SALES.ORDERS is still salvaged from the lateral stmt.
        List<Link> lateralLinks = extractor.extract(List.of(lateral));
        assertThat(lateralLinks).extracting(Link::targetId).containsExactly(
                "db.table:catalog=@missing;schema=u:SALES;table=u:ORDERS");
        assertThat(extractor.diagnostics(List.of(comma, lateral))).isEmpty();
    }

    @Test
    void insertAndDeleteStatementsCreateWriteLinks() {
        Artifact insert = statement("insertOrder", "INSERT INTO SALES.ORDERS (ID) VALUES (#{id})");
        Artifact delete = statement("deleteOrder", "DELETE FROM ARCHIVE.ORDERS WHERE ID = #{id}");

        List<Link> links = new MyBatisTableLinkExtractor().extract(List.of(insert, delete));

        assertThat(links).extracting(Link::type).containsExactly("writes", "writes");
        assertThat(links).extracting(Link::targetId).containsExactly(
                "db.table:catalog=@missing;schema=u:SALES;table=u:ORDERS",
                "db.table:catalog=@missing;schema=u:ARCHIVE;table=u:ORDERS");
    }

    @Test
    void sqlCommentsDoNotCreateFalseTableLinks() {
        Artifact statement = statement("selectOrders", """
                SELECT *
                FROM SALES.ORDERS
                -- JOIN AUDIT.FAKE_TABLE ON fake.ID = o.ID
                /* FROM ARCHIVE.FAKE_TABLE */
                WHERE ID = #{id}
                """);

        List<Link> links = new MyBatisTableLinkExtractor().extract(List.of(statement));

        assertThat(links).singleElement().satisfies(link ->
                assertThat(link.targetId()).isEqualTo("db.table:catalog=@missing;schema=u:SALES;table=u:ORDERS"));
    }

    @Test
    void evidenceRemainsSourceBackedForEachGeneratedLink() {
        Artifact statement = statement("selectOrders", "SELECT * FROM SALES.ORDERS");

        Link link = new MyBatisTableLinkExtractor().extract(List.of(statement)).getFirst();

        assertThat(link.producer()).isEqualTo("mybatis");
        assertThat(link.generationId()).isEqualTo("graph-1");
        assertThat(link.evidence()).singleElement().satisfies(evidence -> {
            assertThat(evidence.producer()).isEqualTo("mybatis");
            assertThat(evidence.sourcePath()).isEqualTo("src/main/resources/OrderMapper.xml");
            assertThat(evidence.lineStart()).isEqualTo(1);
            assertThat(evidence.lineEnd()).isEqualTo(1);
            assertThat(evidence.snippet()).isEqualTo("FROM SALES.ORDERS");
            assertThat(evidence.reason()).isEqualTo("SQL table reference");
            assertThat(evidence.confidence()).isEqualTo(Confidence.INFERRED);
        });
    }

    @Test
    void dynamicSqlStillReportsUnresolvedDiagnosticWithoutInventingTableTarget() {
        Artifact statement = statement("selectDynamic", "SELECT * FROM ${tenantTable}");
        MyBatisTableLinkExtractor extractor = new MyBatisTableLinkExtractor();

        List<Link> links = extractor.extract(List.of(statement));
        List<Diagnostic> diagnostics = extractor.diagnostics(List.of(statement));

        assertThat(links).isEmpty();
        assertThat(diagnostics).singleElement().satisfies(diagnostic -> {
            assertThat(diagnostic.code()).isEqualTo("mybatis.dynamic_sql_unresolved");
            assertThat(diagnostic.severity().name()).isEqualTo("WARN");
            assertThat(diagnostic.affectedArtifactIds()).containsExactly(statement.id());
            assertThat(diagnostic.recommendedAction()).isEqualTo("Add a manual link or profile hint");
            assertThat(diagnostic.producer()).isEqualTo("mybatis");
            assertThat(diagnostic.details()).containsEntry("targetEmitted", false);
        });
    }

    private Artifact statement(String name, String sql) {
        Evidence evidence = new Evidence("mybatis", "src/main/resources/OrderMapper.xml", 1, 1, sql,
                "Mapper statement", Confidence.EXACT);
        return new Artifact("mybatis.statement:OrderMapper." + name, "mybatis.statement", "root", name,
                "OrderMapper." + name, "Mapper statement " + name, sql,
                "src/main/resources/OrderMapper.xml", Map.of("sql", sql), "mybatis", "artifacts-1",
                List.of(evidence));
    }

    private Artifact statement(String name, String kind, String sql) {
        Evidence evidence = new Evidence("mybatis", "src/main/resources/OrderMapper.xml", 1, 1, sql,
                "Mapper statement", Confidence.EXACT);
        return new Artifact("mybatis.statement:OrderMapper." + name, "mybatis.statement", "root", name,
                "OrderMapper." + name, "Mapper statement " + name, sql,
                "src/main/resources/OrderMapper.xml", Map.of("sql", sql, "statementKind", kind), "mybatis",
                "artifacts-1", List.of(evidence));
    }
}
