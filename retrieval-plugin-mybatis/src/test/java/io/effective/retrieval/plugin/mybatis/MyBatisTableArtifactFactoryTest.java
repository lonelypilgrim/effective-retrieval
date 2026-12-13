package io.effective.retrieval.plugin.mybatis;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 247 — A2 node minting. The factory derives {@code db.table} artifacts from the
 * {@code mybatis.statement} artifacts' {@code sql} field (the SHARED salvage helper, H-2), so the
 * minted node id is byte-identical to the link target id. Exact field/confidence/producer/evidence
 * assertions.
 */
class MyBatisTableArtifactFactoryTest {

    @Test
    void literalStatementMintsOneInferredTableWithProvenanceField() {
        Artifact stmt = statement("insertAccount", "insert",
                "insert into account (id) values (#{id})", null);

        List<Artifact> tables = MyBatisTableArtifactFactory.tablesFromStatements(List.of(stmt));

        assertThat(tables).singleElement().satisfies(table -> {
            assertThat(table.id())
                    .isEqualTo("db.table:catalog=@missing;schema=@missing;table=u:ACCOUNT");
            assertThat(table.kind()).isEqualTo("db.table");
            assertThat(table.module()).isEqualTo("root");
            assertThat(table.producer()).isEqualTo("mybatis");
            assertThat(table.fields()).containsEntry("tableProvenance", "mybatis.sql");
            assertThat(table.evidence()).singleElement().satisfies(ev -> {
                assertThat(ev.producer()).isEqualTo("mybatis");
                assertThat(ev.sourcePath()).isEqualTo("src/main/resources/AccountMapper.xml");
                assertThat(ev.confidence()).isEqualTo(Confidence.INFERRED);
            });
        });
    }

    @Test
    void factoryMintedNodeIdEqualsLinkTargetId() {
        Artifact stmt = statement("selectAccount", "select", "select id from account", null);

        String nodeId = MyBatisTableArtifactFactory.tablesFromStatements(List.of(stmt)).getFirst().id();
        String linkTargetId = new MyBatisTableLinkExtractor().extract(List.of(stmt)).getFirst().targetId();

        assertThat(nodeId).isEqualTo(linkTargetId);
    }

    @Test
    void dynamicShapedOnlyReferenceMintsHeuristicTable() {
        Artifact stmt = statement("selectCustomer", "select",
                "select * from customer where active = #{a}", "unsupported_statement_shape");

        assertThat(MyBatisTableArtifactFactory.tablesFromStatements(List.of(stmt)))
                .singleElement().satisfies(table -> {
                    assertThat(table.id())
                            .isEqualTo("db.table:catalog=@missing;schema=@missing;table=u:CUSTOMER");
                    assertThat(table.evidence().getFirst().confidence()).isEqualTo(Confidence.HEURISTIC);
                });
    }

    @Test
    void strongestReferencingConfidenceWinsForDistinctStatements() {
        // account referenced literally (INFERRED) by one statement and dynamic (HEURISTIC) by another
        // -> the minted node confidence must be INFERRED.
        Artifact literal = statement("insertAccount", "insert",
                "insert into account (id) values (#{id})", null);
        Artifact dynamic = statement("selectAccount", "select",
                "select * from account where x = #{x}", "unsupported_statement_shape");

        List<Artifact> tables = MyBatisTableArtifactFactory.tablesFromStatements(List.of(literal, dynamic));

        assertThat(tables).singleElement().satisfies(table ->
                assertThat(table.evidence().getFirst().confidence()).isEqualTo(Confidence.INFERRED));
    }

    @Test
    void tablePositionMacroMintsNoTable() {
        Artifact stmt = statement("selectAudit", "select", "select * from ${prefix}_audit", null);

        assertThat(MyBatisTableArtifactFactory.tablesFromStatements(List.of(stmt))).isEmpty();
    }

    private static Artifact statement(String name, String kind, String sql, String unsupportedReason) {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("sql", sql);
        fields.put("statementKind", kind);
        if (unsupportedReason != null) {
            fields.put("unsupportedReason", unsupportedReason);
        }
        Evidence evidence = new Evidence("mybatis", "src/main/resources/AccountMapper.xml", 1, 3, sql,
                "Mapper statement", Confidence.EXACT);
        return new Artifact("mybatis.statement:AccountMapper." + name, "mybatis.statement", "root", name,
                "AccountMapper." + name, "Mapper statement " + name, sql,
                "src/main/resources/AccountMapper.xml", Map.copyOf(fields), "mybatis", "artifacts-1",
                List.of(evidence));
    }
}
