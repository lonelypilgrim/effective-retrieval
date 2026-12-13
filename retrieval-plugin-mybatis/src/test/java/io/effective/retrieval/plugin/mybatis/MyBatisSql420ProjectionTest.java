package io.effective.retrieval.plugin.mybatis;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.Link;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static io.effective.retrieval.plugin.mybatis.MyBatisSql420Fixture.analysis;
import static io.effective.retrieval.plugin.mybatis.MyBatisSql420Fixture.assertComplete;
import static io.effective.retrieval.plugin.mybatis.MyBatisSql420Fixture.assertSingleSupport;
import static io.effective.retrieval.plugin.mybatis.MyBatisSql420Fixture.dependency;
import static io.effective.retrieval.plugin.mybatis.MyBatisSql420Fixture.path;
import static io.effective.retrieval.plugin.mybatis.MyBatisSql420Fixture.statementId;
import static io.effective.retrieval.plugin.mybatis.MyBatisSql420Fixture.support;
import static io.effective.retrieval.plugin.mybatis.MyBatisSql420Fixture.table;
import static io.effective.retrieval.plugin.mybatis.MyBatisSql420Fixture.tableId;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

/** Pins projection when multiple SQL roles or source segments touch one table identity. */
class MyBatisSql420ProjectionTest {
    @TempDir Path project;

    @Test
    void tupleAssignmentCanReadAndWriteTheSameCanonicalTableWithoutCollapsingRoles() throws IOException {
        var fixture = new MyBatisSql420Fixture(project);
        fixture.mapper("TupleUpdateMapper.xml", "sample.TupleUpdate", """
                <update id="change">UPDATE audit.orders AS dest SET (status, score) = (SELECT src.status, src.score FROM audit.orders src WHERE src.id=dest.id) RETURNING dest.id</update>
                """);

        var indexed = fixture.index();
        String change = statementId("sample.TupleUpdate", "change");
        String orders = table("AUDIT", "ORDERS");
        assertThat(indexed.tableIds()).containsExactly(orders);
        assertThat(indexed.from(change)).extracting(Link::type, Link::targetId, Link::confidence)
                .containsExactlyInAnyOrder(tuple("writes", orders, Confidence.INFERRED),
                        tuple("reads", orders, Confidence.INFERRED));
        Link reader = indexed.link(change, "reads", orders);
        Link writer = indexed.link(change, "writes", orders);
        assertSingleSupport(reader, path("TupleUpdateMapper.xml"), 2, Confidence.INFERRED);
        assertSingleSupport(writer, path("TupleUpdateMapper.xml"), 2, Confidence.INFERRED);
        assertThat(dependency(reader)).containsEntry("direction", "reads");
        assertThat(dependency(writer)).containsEntry("direction", "writes");
        assertThat(indexed.artifact(change).fields()).containsEntry("tables", List.of("orders"));
        assertComplete(indexed.artifact(change));
        assertThat(indexed.tableEvidence(orders)).containsExactlyElementsOf(writer.evidence());
    }

    @Test
    void mysqlDuplicateKeyAssignmentsAndValuesBothCarryProvenReadsDespiteUnsupportedUpsert() throws IOException {
        var fixture = new MyBatisSql420Fixture(project);
        fixture.mapper("DuplicateKeyMapper.xml", "sample.DuplicateKey", """
                <insert id="apply">INSERT INTO audit.rows(id,x) VALUES(1, (SELECT v FROM stage.new_values)) ON DUPLICATE KEY UPDATE x=(SELECT v FROM stage.changed_values)</insert>
                """);

        var indexed = fixture.index();
        String apply = statementId("sample.DuplicateKey", "apply");
        String rows = table("AUDIT", "ROWS");
        String values = table("STAGE", "NEW_VALUES");
        String changed = table("STAGE", "CHANGED_VALUES");
        assertThat(indexed.tableIds()).containsExactlyInAnyOrder(rows, values, changed);
        assertThat(indexed.from(apply)).extracting(Link::type, Link::targetId, Link::confidence)
                .containsExactlyInAnyOrder(tuple("writes", rows, Confidence.INFERRED),
                        tuple("reads", values, Confidence.INFERRED), tuple("reads", changed, Confidence.INFERRED));
        assertThat(indexed.from(apply)).allSatisfy(link -> {
            assertSingleSupport(link, path("DuplicateKeyMapper.xml"), 2, Confidence.INFERRED);
            assertThat(dependency(link)).containsEntry("applicability", "UNKNOWN");
            assertThat(support(link).getFirst()).doesNotContainKey("fallbackReason");
        });
        assertIncomplete(indexed, apply, "unsupported_sql", true);
    }

    @Test
    void mysqlInsertSetPreservesPhysicalWriteAndScalarReadWithoutTreatingAssignmentColumnAsTable() throws IOException {
        var fixture = new MyBatisSql420Fixture(project);
        fixture.mapper("InsertSetMapper.xml", "sample.InsertSet", """
                <insert id="write">INSERT INTO audit.rows SET id=1, x=(SELECT v FROM stage.new_values)</insert>
                """);

        var indexed = fixture.index();
        String write = statementId("sample.InsertSet", "write");
        String rows = table("AUDIT", "ROWS");
        String values = table("STAGE", "NEW_VALUES");
        assertThat(indexed.from(write)).extracting(Link::type, Link::targetId, Link::confidence)
                .containsExactlyInAnyOrder(tuple("writes", rows, Confidence.INFERRED),
                        tuple("reads", values, Confidence.INFERRED));
        assertThat(indexed.tableIds()).containsExactlyInAnyOrder(rows, values);
        assertThat(indexed.from(write)).allSatisfy(link ->
                assertSingleSupport(link, path("InsertSetMapper.xml"), 2, Confidence.INFERRED));
        assertThat(indexed.artifact(write).fields()).containsEntry("tables", List.of("new_values", "rows"));
        assertIncomplete(indexed, write, "unsupported_sql", true);
    }

    @Test
    void outputIntoUnmodeledDestinationDoesNotBorrowExistingTableFromAnotherStatement() throws IOException {
        var fixture = new MyBatisSql420Fixture(project);
        fixture.mapper("OutputMapper.xml", "sample.Output", """
                <update id="change">UPDATE [Audit].[Orders] SET flag=1 OUTPUT inserted.flag INTO [Audit].[Trail] WHERE id=3</update>
                <select id="review">SELECT flag FROM [Audit].[Trail]</select>
                """);

        var indexed = fixture.index();
        String change = statementId("sample.Output", "change");
        String review = statementId("sample.Output", "review");
        String orders = tableId("@missing", "q:Audit", "q:Orders");
        String trail = tableId("@missing", "q:Audit", "q:Trail");
        assertThat(indexed.tableIds()).containsExactlyInAnyOrder(orders, trail);
        assertThat(indexed.from(change)).extracting(Link::type, Link::targetId, Link::confidence)
                .containsExactly(tuple("writes", orders, Confidence.INFERRED));
        assertThat(indexed.from(review)).extracting(Link::type, Link::targetId, Link::confidence)
                .containsExactly(tuple("reads", trail, Confidence.INFERRED));
        assertSingleSupport(indexed.link(change, "writes", orders), path("OutputMapper.xml"), 2,
                Confidence.INFERRED);
        assertSingleSupport(indexed.link(review, "reads", trail), path("OutputMapper.xml"), 3,
                Confidence.INFERRED);
        assertThat(indexed.tableEvidence(trail)).extracting(Evidence::lineStart, Evidence::lineEnd)
                .containsExactly(tuple(3, 3));
        assertIncomplete(indexed, change, "unsupported_sql", true);
        assertComplete(indexed.artifact(review));
    }

    @Test
    void dataModifyingCteParseFailureDoesNotGuessAnyRoleInsideTheWithBody() throws IOException {
        var fixture = new MyBatisSql420Fixture(project);
        fixture.mapper("MoveMapper.xml", "sample.Move", """
                <select id="result">WITH moved AS (DELETE FROM audit.orders RETURNING id) SELECT s.id FROM stage.inventory s JOIN moved m ON s.id=m.id</select>
                """);

        var indexed = fixture.index();
        String result = statementId("sample.Move", "result");
        String inventory = table("STAGE", "INVENTORY");
        assertThat(indexed.tableIds()).containsExactly(inventory);
        assertThat(indexed.from(result)).extracting(Link::type, Link::targetId, Link::confidence)
                .containsExactly(tuple("reads", inventory, Confidence.HEURISTIC));
        assertSingleSupport(indexed.link(result, "reads", inventory), path("MoveMapper.xml"), 2,
                Confidence.HEURISTIC);
        assertThat(indexed.artifact(result).fields()).containsEntry("tables", List.of("inventory"));
        assertIncomplete(indexed, result, "parse_error", true);
    }

    @Test
    void nonrecursiveForwardCteNameCannotBecomeAPhysicalReadInAnIncompleteScope() throws IOException {
        var fixture = new MyBatisSql420Fixture(project);
        fixture.mapper("ForwardCteMapper.xml", "sample.Forward", """
                <select id="find">WITH first_cte AS (SELECT * FROM later_cte JOIN stage.safe ON 1=1), later_cte AS (SELECT * FROM stage.later) SELECT * FROM first_cte</select>
                <select id="physical">SELECT * FROM later_cte</select>
                """);

        var indexed = fixture.index();
        String find = statementId("sample.Forward", "find");
        String physical = statementId("sample.Forward", "physical");
        String laterCte = tableId("@missing", "@missing", "u:LATER_CTE");
        String safe = table("STAGE", "SAFE");
        String later = table("STAGE", "LATER");
        assertThat(indexed.tableIds()).containsExactlyInAnyOrder(laterCte, safe, later);
        assertThat(indexed.from(find)).extracting(Link::type, Link::targetId, Link::confidence)
                .containsExactlyInAnyOrder(tuple("reads", safe, Confidence.INFERRED),
                        tuple("reads", later, Confidence.INFERRED));
        assertThat(indexed.from(physical)).extracting(Link::type, Link::targetId)
                .containsExactly(tuple("reads", laterCte));
        assertThat(indexed.tableEvidence(laterCte)).extracting(Evidence::lineStart).containsExactly(3);
        assertIncomplete(indexed, find, "unsupported_sql", true);
        assertComplete(indexed.artifact(physical));
    }

    @Test
    void qualifiedExpressionTableKeepsEachFragmentWitnessWhenItsSpanCrossesTwoFiles() throws IOException {
        var fixture = new MyBatisSql420Fixture(project);
        fixture.mapper("QualifierMapper.xml", "sample.Qualifier", """
                <sql id="schema">cat.sales.</sql>
                """);
        fixture.mapper("RelationMapper.xml", "sample.Relation", """
                <sql id="name">"MiXeD"</sql>
                """);
        fixture.mapper("ComposedMapper.xml", "sample.Composed", """
                <select id="read">SELECT (SELECT id FROM <include refid="sample.Qualifier.schema"/><include refid="sample.Relation.name"/>)</select>
                """);

        var indexed = fixture.index();
        String read = statementId("sample.Composed", "read");
        String mixed = tableId("u:CAT", "u:SALES", "q:MiXeD");
        assertThat(indexed.tableIds()).containsExactly(mixed);
        assertThat(indexed.from(read)).extracting(Link::type, Link::targetId, Link::confidence)
                .containsExactly(tuple("reads", mixed, Confidence.INFERRED));
        Link link = indexed.link(read, "reads", mixed);
        assertSingleSupport(link, path("ComposedMapper.xml"), 2, Confidence.INFERRED);
        assertThat(dependency(link)).containsEntry("sourceInputs",
                List.of(path("QualifierMapper.xml"), path("RelationMapper.xml")));
        assertThat((List<?>) support(link).getFirst().get("conditions")).hasSize(2);
        assertThat(indexed.artifact(mixed).fields()).containsEntry("catalogNormalized", "CAT")
                .containsEntry("schemaNormalized", "SALES").containsEntry("tableNormalized", "MiXeD")
                .containsEntry("tableQuoted", true);
        assertThat(indexed.artifact(read).fields()).containsEntry("tables", List.of("MiXeD"));
        assertComplete(indexed.artifact(read));
    }

    @Test
    void standaloneTableStatementDoesNotTurnItsUnclassifiedTableNodeIntoARead() throws IOException {
        var fixture = new MyBatisSql420Fixture(project);
        fixture.mapper("StandaloneMapper.xml", "sample.Standalone", """
                <select id="bare">TABLE stage.orders</select>
                <select id="regular">SELECT id FROM stage.orders</select>
                """);

        var indexed = fixture.index();
        String bare = statementId("sample.Standalone", "bare");
        String regular = statementId("sample.Standalone", "regular");
        String orders = table("STAGE", "ORDERS");
        assertThat(indexed.tableIds()).containsExactly(orders);
        assertThat(indexed.from(bare)).isEmpty();
        assertThat(analysis(indexed.artifact(bare))).containsEntry("dependencies", List.of());
        assertIncomplete(indexed, bare, "unsupported_sql", false);
        assertSingleSupport(indexed.link(regular, "reads", orders), path("StandaloneMapper.xml"), 3,
                Confidence.INFERRED);
        assertThat(indexed.tableEvidence(orders)).extracting(Evidence::lineStart).containsExactly(3);
    }

    @Test
    void crossAndOuterApplyReadCorrelatedSourcesWithoutPromotingTheirAliases() throws IOException {
        var fixture = new MyBatisSql420Fixture(project);
        fixture.mapper("ApplyMapper.xml", "sample.Apply", """
                <select id="correlated">
                <![CDATA[SELECT e.id FROM stage.employees e]]>
                <![CDATA[OUTER APPLY (SELECT h.kind FROM stage.history h WHERE h.id=e.id) past]]>
                <![CDATA[CROSS APPLY (SELECT p.status FROM stage.payroll p WHERE p.id=e.id) current_pay]]>
                </select>
                """);

        var indexed = fixture.index();
        String statement = statementId("sample.Apply", "correlated");
        String employees = table("STAGE", "EMPLOYEES");
        String history = table("STAGE", "HISTORY");
        String payroll = table("STAGE", "PAYROLL");
        assertThat(indexed.tableIds()).containsExactlyInAnyOrder(employees, history, payroll);
        assertThat(indexed.from(statement)).extracting(Link::type, Link::targetId, Link::confidence)
                .containsExactlyInAnyOrder(tuple("reads", employees, Confidence.INFERRED),
                        tuple("reads", history, Confidence.INFERRED), tuple("reads", payroll, Confidence.INFERRED));
        assertSingleSupport(indexed.link(statement, "reads", employees), path("ApplyMapper.xml"), 3,
                Confidence.INFERRED);
        assertSingleSupport(indexed.link(statement, "reads", history), path("ApplyMapper.xml"), 4,
                Confidence.INFERRED);
        assertSingleSupport(indexed.link(statement, "reads", payroll), path("ApplyMapper.xml"), 5,
                Confidence.INFERRED);
        assertComplete(indexed.artifact(statement));
        assertThat(indexed.diagnosticsFor(statement)).isEmpty();
    }

    private static void assertIncomplete(
            MyBatisSql420Fixture.Index indexed, String source, String reason, boolean targetEmitted) {
        assertThat(analysis(indexed.artifact(source))).containsEntry("coverage", "INCOMPLETE")
                .containsEntry("reasonCodes", List.of(reason));
        assertThat(indexed.diagnosticsFor(source)).extracting(Diagnostic::code,
                d -> d.details().get("reason"), d -> d.details().get("targetEmitted"))
                .containsExactlyInAnyOrder(tuple("mybatis.dynamic_sql_unresolved", reason, targetEmitted),
                        tuple("mybatis.sql_fallback", reason, targetEmitted));
    }
}
