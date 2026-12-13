package io.effective.retrieval.plugin.mybatis;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.Link;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.IntStream;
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

/** Paired public fixtures distinguishing parser-backed reads from provable fallback slots. */
class MyBatisSql420RoutesTest {
    @TempDir Path project;

    @Test
    void quotedNamesConvergeAcrossRoutesWithoutCollapsingTheirDifferentSchemas() throws IOException {
        var fixture = new MyBatisSql420Fixture(project);
        fixture.mapper("QuotedRouteMapper.xml", "sample.QuotedRoute", """
                <select id="firstRecovered">SELECT r.id FROM [Warehouse].[Orders] r JOIN "Archive Zone"."Orders" a ON r.id=a.id WHERE details IS JSON OBJECT</select>
                <select id="laterPrimary">SELECT r.id FROM [Warehouse].[Orders] r JOIN "Archive Zone"."Orders" a ON r.id=a.id</select>
                """);

        var indexed = fixture.index();
        String parsed = statementId("sample.QuotedRoute", "laterPrimary");
        String recovered = statementId("sample.QuotedRoute", "firstRecovered");
        String warehouse = tableId("@missing", "q:Warehouse", "q:Orders");
        String archive = tableId("@missing", "q:Archive Zone", "q:Orders");
        assertThat(indexed.tableIds()).containsExactlyInAnyOrder(warehouse, archive);
        assertRoute(indexed, parsed, "QuotedRouteMapper.xml", 3, Confidence.INFERRED, warehouse, archive);
        assertRoute(indexed, recovered, "QuotedRouteMapper.xml", 2, Confidence.HEURISTIC, warehouse, archive);
        assertThat(indexed.artifact(warehouse).fields()).containsEntry("schemaOriginal", "Warehouse");
        assertThat(indexed.artifact(archive).fields()).containsEntry("schemaOriginal", "Archive Zone");
        assertThat(indexed.artifact(parsed).fields()).containsEntry("tables", List.of("Orders"));
        assertThat(indexed.artifact(recovered).fields()).containsEntry("tables", List.of("Orders"));
        for (String id : List.of(warehouse, archive)) {
            assertThat(indexed.tableEvidence(id)).extracting(Evidence::lineStart, Evidence::confidence)
                    .containsExactly(tuple(3, Confidence.INFERRED));
        }
        assertComplete(indexed.artifact(parsed));
        assertRecovered(indexed, recovered, "parse_error");
    }

    @Test
    void tableHintCannotBeMistakenForWithHeaderAndOnlyUnhintedSiblingIsRecovered() throws IOException {
        var fixture = new MyBatisSql420Fixture(project);
        fixture.mapper("HintMapper.xml", "sample.Hint", """
                <select id="primary">SELECT 1 FROM dbo.orders WITH (NOLOCK) JOIN dbo.audit a ON 1=1</select>
                <select id="failed">SELECT 1 FROM dbo.orders WITH (NOLOCK) JOIN dbo.audit a ON 1=1 WHERE details IS JSON OBJECT</select>
                """);

        var indexed = fixture.index();
        String parsed = statementId("sample.Hint", "primary");
        String failed = statementId("sample.Hint", "failed");
        String orders = table("DBO", "ORDERS");
        String audit = table("DBO", "AUDIT");
        assertThat(indexed.tableIds()).containsExactlyInAnyOrder(orders, audit);
        assertRoute(indexed, parsed, "HintMapper.xml", 2, Confidence.INFERRED, orders, audit);
        assertRoute(indexed, failed, "HintMapper.xml", 3, Confidence.HEURISTIC, audit);
        assertThat(indexed.tableEvidence(orders)).extracting(Evidence::lineStart, Evidence::confidence)
                .containsExactly(tuple(2, Confidence.INFERRED));
        assertThat(indexed.artifact(failed).fields()).containsEntry("tables", List.of("audit"));
        assertRecovered(indexed, failed, "parse_error");
    }

    @Test
    void tableFunctionArgumentReadRequiresAstAndFunctionNameNeverBecomesPhysical() throws IOException {
        var fixture = new MyBatisSql420Fixture(project);
        fixture.mapper("SeriesMapper.xml", "sample.Series", """
                <select id="primary">SELECT s.id FROM stage.series((SELECT id FROM stage.interval)) s JOIN sales.base b ON b.id=s.id</select>
                <select id="failed">SELECT s.id FROM stage.series((SELECT id FROM stage.interval)) s JOIN sales.base b ON b.id=s.id WHERE details IS JSON OBJECT</select>
                <select id="physical">SELECT id FROM stage.series</select>
                """);

        var indexed = fixture.index();
        String parsed = statementId("sample.Series", "primary");
        String failed = statementId("sample.Series", "failed");
        String physical = statementId("sample.Series", "physical");
        String base = table("SALES", "BASE");
        String interval = table("STAGE", "INTERVAL");
        String series = table("STAGE", "SERIES");
        assertThat(indexed.tableIds()).containsExactlyInAnyOrder(base, interval, series);
        assertRoute(indexed, parsed, "SeriesMapper.xml", 2, Confidence.INFERRED, base, interval);
        assertRoute(indexed, failed, "SeriesMapper.xml", 3, Confidence.HEURISTIC, base);
        assertRoute(indexed, physical, "SeriesMapper.xml", 4, Confidence.INFERRED, series);
        assertThat(indexed.tableEvidence(series)).extracting(Evidence::lineStart).containsExactly(4);
        assertThat(indexed.tableEvidence(interval)).extracting(Evidence::lineStart).containsExactly(2);
        assertRecovered(indexed, failed, "parse_error");
    }

    @Test
    void unsupportedSetBranchDoesNotChangeAlreadyProvenFallbackPrefixIntoACompleteResult() throws IOException {
        var fixture = new MyBatisSql420Fixture(project);
        fixture.mapper("UnionMapper.xml", "sample.Union", """
                <select id="primary">SELECT id FROM stage.live UNION ALL SELECT id FROM stage.history</select>
                <select id="failed">SELECT id FROM stage.live UNION ALL SELECT id FROM stage.history WHERE details IS JSON OBJECT</select>
                """);

        var indexed = fixture.index();
        String parsed = statementId("sample.Union", "primary");
        String failed = statementId("sample.Union", "failed");
        String live = table("STAGE", "LIVE");
        String history = table("STAGE", "HISTORY");
        assertRoute(indexed, parsed, "UnionMapper.xml", 2, Confidence.INFERRED, live, history);
        assertRoute(indexed, failed, "UnionMapper.xml", 3, Confidence.HEURISTIC, live);
        assertThat(indexed.tableIds()).containsExactlyInAnyOrder(live, history);
        assertThat(dependency(indexed.link(failed, "reads", live))).containsEntry("applicability", "UNKNOWN");
        assertThat(indexed.tableEvidence(history)).extracting(Evidence::lineStart).containsExactly(2);
        assertComplete(indexed.artifact(parsed));
        assertRecovered(indexed, failed, "parse_error");
    }

    @Test
    void structuralJoinLimitChangesConfidenceOnlyOnTheOverLimitStatement() throws IOException {
        var fixture = new MyBatisSql420Fixture(project);
        String withinSql = joinQuery(0, 32);
        String beyondSql = joinQuery(0, 33);
        fixture.mapper("JoinLimitMapper.xml", "sample.JoinLimit",
                select("within", withinSql) + "\n" + select("beyond", beyondSql));

        var indexed = fixture.index();
        String within = statementId("sample.JoinLimit", "within");
        String beyond = statementId("sample.JoinLimit", "beyond");
        List<String> withinTables = joinIds(0, 33);
        List<String> beyondTables = joinIds(0, 34);
        assertThat(indexed.tableIds()).containsExactlyInAnyOrderElementsOf(beyondTables);
        assertRoute(indexed, within, "JoinLimitMapper.xml", 2, Confidence.INFERRED,
                withinTables.toArray(String[]::new));
        assertRoute(indexed, beyond, "JoinLimitMapper.xml", 3, Confidence.HEURISTIC,
                beyondTables.toArray(String[]::new));
        assertComplete(indexed.artifact(within));
        assertRecovered(indexed, beyond, "primary_limit");
        String shared = table("STAGE", "T0_32");
        String extra = table("STAGE", "T0_33");
        assertThat(indexed.tableEvidence(shared)).extracting(Evidence::lineStart, Evidence::confidence)
                .containsExactly(tuple(2, Confidence.INFERRED));
        assertThat(indexed.tableEvidence(extra)).extracting(Evidence::lineStart, Evidence::confidence)
                .containsExactly(tuple(3, Confidence.HEURISTIC));
    }

    @Test
    void exhaustedFallbackSlotsSuppressOnlyTheLaterUnverifiedVariantAndKeepTheParserSibling() throws IOException {
        var fixture = new MyBatisSql420Fixture(project);
        List<String> expected = new ArrayList<>();
        StringBuilder mapper = new StringBuilder("<select id=\"choose\">\n<choose>\n");
        for (int variant = 0; variant < 4; variant++) {
            mapper.append("<when test=\"pick").append(variant).append("\">")
                    .append(joinQuery(variant, 31)).append(" WHERE details IS JSON OBJECT</when>\n");
            expected.addAll(joinIds(variant, 32));
        }
        mapper.append("""
                <when test="overflow">SELECT 1 FROM stage.omitted WHERE details IS JSON OBJECT</when>
                <otherwise>SELECT 1 FROM stage.verified</otherwise>
                </choose>
                </select>
                """);
        fixture.mapper("SlotsMapper.xml", "sample.Slots", mapper.toString());

        var indexed = fixture.index();
        String choose = statementId("sample.Slots", "choose");
        String verified = table("STAGE", "VERIFIED");
        assertThat(indexed.from(choose)).filteredOn(link -> link.confidence() == Confidence.HEURISTIC)
                .extracting(Link::targetId).containsExactlyInAnyOrderElementsOf(expected);
        assertThat(indexed.from(choose)).filteredOn(link -> link.confidence() == Confidence.INFERRED)
                .extracting(Link::targetId).containsExactly(verified);
        expected.add(verified);
        assertThat(indexed.tableIds()).containsExactlyInAnyOrderElementsOf(expected);
        assertThat(indexed.from(choose)).extracting(Link::type).containsOnly("reads");
        assertThat(analysis(indexed.artifact(choose))).containsEntry("coverage", "INCOMPLETE")
                .containsEntry("reasonCodes", List.of("parse_error", "primary_limit"));
        Link admittedLast = indexed.link(choose, "reads", table("STAGE", "T3_31"));
        Link parserSibling = indexed.link(choose, "reads", verified);
        assertSingleSupport(admittedLast, path("SlotsMapper.xml"), 7, Confidence.HEURISTIC);
        assertSingleSupport(parserSibling, path("SlotsMapper.xml"), 9, Confidence.INFERRED);
        assertThat(support(admittedLast).getFirst()).containsEntry("variant", 3);
        assertThat(support(parserSibling).getFirst()).containsEntry("variant", 5);
        assertThat(dependency(parserSibling)).containsEntry("applicability", "UNKNOWN");
        assertThat(indexed.diagnosticsFor(choose)).extracting(Diagnostic::code)
                .containsExactlyInAnyOrder("mybatis.dynamic_sql_unresolved", "mybatis.sql_fallback");
    }

    private static void assertRoute(MyBatisSql420Fixture.Index indexed, String statement, String file, int line,
            Confidence confidence, String... tables) {
        assertThat(indexed.from(statement)).extracting(Link::targetId).containsExactlyInAnyOrder(tables);
        assertThat(indexed.from(statement)).allSatisfy(link -> {
            assertThat(link.type()).isEqualTo("reads");
            assertSingleSupport(link, path(file), line, confidence);
        });
    }

    private static void assertRecovered(MyBatisSql420Fixture.Index indexed, String statement, String reason) {
        assertThat(analysis(indexed.artifact(statement))).containsEntry("coverage", "INCOMPLETE")
                .containsEntry("reasonCodes", List.of(reason));
        assertThat(indexed.diagnosticsFor(statement)).extracting(Diagnostic::code,
                diagnostic -> diagnostic.details().get("reason"), diagnostic -> diagnostic.details().get("targetEmitted"))
                .containsExactlyInAnyOrder(tuple("mybatis.dynamic_sql_unresolved", reason, true),
                        tuple("mybatis.sql_fallback", reason, true));
    }

    private static String select(String id, String sql) {
        return "<select id=\"" + id + "\">" + sql + "</select>";
    }

    private static String joinQuery(int variant, int joins) {
        var sql = new StringBuilder("SELECT 1 FROM stage.t").append(variant).append("_0");
        for (int i = 1; i <= joins; i++) {
            sql.append(" JOIN stage.t").append(variant).append('_').append(i).append(" ON 1=1");
        }
        return sql.toString();
    }

    private static List<String> joinIds(int variant, int tables) {
        return IntStream.range(0, tables).mapToObj(i -> table("STAGE", "T" + variant + "_" + i)).toList();
    }
}
