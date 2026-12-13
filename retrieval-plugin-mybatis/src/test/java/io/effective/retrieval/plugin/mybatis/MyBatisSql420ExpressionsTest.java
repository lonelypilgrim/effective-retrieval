package io.effective.retrieval.plugin.mybatis;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.EvidencePrecision;
import io.effective.retrieval.core.api.model.Link;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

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

/** Scalar and vendor expression nodes that carry their own query scope. */
class MyBatisSql420ExpressionsTest {
    @TempDir Path project;

    @ParameterizedTest(name = "{0}")
    @MethodSource("expressions")
    void expressionReadsHaveExactQualifiedIdentityAndSqlSourceSpan(
            String scenario, String sql, List<Read> expected) {
        var analyzer = new MyBatisSqlAnalyzer();
        var result = analyzer.analyze(sql, "select", "mybatis.statement:sample.Expressions.inspect", null);

        assertThat(result.references()).as(scenario)
                .extracting(ref -> ref.identity().id(), MyBatisSqlAnalyzer.Reference::direction,
                        ref -> sql.substring(ref.start(), ref.end()))
                .containsExactlyInAnyOrderElementsOf(expected.stream()
                        .map(read -> tuple(read.tableId(), "reads", read.raw())).toList());
        assertThat(result.reasons()).isEmpty();
        assertThat(result.fallbackAttempted()).isFalse();
        assertThat(result.references()).allSatisfy(ref -> {
            String spelling = sql.substring(ref.start(), ref.end());
            assertThat(ref.fallbackReason()).isNull();
            assertThat(ref.start()).isEqualTo(sql.indexOf(spelling));
            assertThat(ref.end()).isEqualTo(ref.start() + spelling.length());
        });
    }

    private static Stream<Arguments> expressions() {
        Read base = new Read(table("STAGE", "BASE"), "stage.base");
        return Stream.of(
                Arguments.of("searched CASE condition, THEN and ELSE are all read sites", """
                        SELECT CASE WHEN EXISTS (SELECT 1 FROM stage.guard)
                                    THEN (SELECT id FROM stage.accepted)
                                    ELSE (SELECT id FROM stage.rejected) END
                        FROM stage.base
                        """, List.of(base, read("GUARD", "stage.guard"), read("ACCEPTED", "stage.accepted"),
                        read("REJECTED", "stage.rejected"))),
                Arguments.of("nested function arguments are visited independently", """
                        SELECT COALESCE((SELECT value FROM stage.first_choice),
                                        (SELECT value FROM stage.second_choice)),
                               NULLIF((SELECT value FROM stage.third_choice), 0)
                        FROM stage.base
                        """, List.of(base, read("FIRST_CHOICE", "stage.first_choice"),
                        read("SECOND_CHOICE", "stage.second_choice"), read("THIRD_CHOICE", "stage.third_choice"))),
                Arguments.of("row IN and quantified ALL visit different right-hand query nodes", """
                        SELECT id FROM stage.base
                        WHERE (key1, key2) IN (SELECT key1, key2 FROM stage.keypairs)
                          AND score < ALL (SELECT score FROM stage.thresholds)
                        """, List.of(base, read("KEYPAIRS", "stage.keypairs"), read("THRESHOLDS", "stage.thresholds"))),
                Arguments.of("aggregate FILTER contributes its scalar source", """
                        SELECT SUM(score) FILTER (WHERE score > (SELECT min(score) FROM stage.allowed))
                        FROM stage.base
                        """, List.of(base, read("ALLOWED", "stage.allowed"))),
                Arguments.of("ordered-set aggregate visits WITHIN GROUP expressions", """
                        SELECT percentile_cont(0.5) WITHIN GROUP (ORDER BY (SELECT score FROM stage.priority))
                        FROM stage.base
                        """, List.of(base, read("PRIORITY", "stage.priority"))),
                Arguments.of("named window definition carries both partition and order reads", """
                        SELECT sum(score) OVER w
                        FROM stage.base
                        WINDOW w AS (PARTITION BY (SELECT tier FROM stage.groups)
                                     ORDER BY (SELECT score FROM stage.priority))
                        """, List.of(base, read("GROUPS", "stage.groups"), read("PRIORITY", "stage.priority"))),
                Arguments.of("HAVING EXISTS reads its query even without a WHERE clause", """
                        SELECT id FROM stage.base GROUP BY id
                        HAVING EXISTS (SELECT 1 FROM stage.quorum)
                        """, List.of(base, read("QUORUM", "stage.quorum"))),
                Arguments.of("PostgreSQL ARRAY subquery is not a table-valued function name", """
                        SELECT ARRAY(SELECT x.id FROM stage.items x) FROM stage.base
                        """, List.of(base, read("ITEMS", "stage.items"))),
                Arguments.of("CAST and concatenation visit both operand sources", """
                        SELECT CAST((SELECT id FROM stage.first) AS VARCHAR)
                               || (SELECT tag FROM stage.second)
                        FROM stage.base
                        """, List.of(base, read("FIRST", "stage.first"), read("SECOND", "stage.second"))),
                Arguments.of("LIMIT and OFFSET can each contain an independent subquery", """
                        SELECT id FROM stage.base
                        LIMIT (SELECT limit_count FROM stage.quotas)
                        OFFSET (SELECT offset_count FROM stage.offsets)
                        """, List.of(base, read("QUOTAS", "stage.quotas"), read("OFFSETS", "stage.offsets"))),
                Arguments.of("nested table wrapper does not hide a query inside UNNEST", """
                        SELECT * FROM TABLE(UNNEST((SELECT x FROM stage.array_source))) f
                        """, List.of(read("ARRAY_SOURCE", "stage.array_source"))),
                Arguments.of("Oracle START WITH carries a read independent of CONNECT BY", """
                        SELECT e.id FROM stage.base e
                        START WITH e.id IN (SELECT boss FROM stage.roots)
                        CONNECT BY PRIOR e.id=e.manager
                        """, List.of(base, read("ROOTS", "stage.roots"))),
                Arguments.of("PostgreSQL DISTINCT ON visits its own scalar expression", """
                        SELECT DISTINCT ON ((SELECT tier FROM stage.tiers)) e.id FROM stage.base e
                        """, List.of(base, read("TIERS", "stage.tiers"))),
                Arguments.of("derived VALUES visits a scalar source without promoting the row alias", """
                        SELECT * FROM (VALUES ((SELECT id FROM stage.values_lookup)), (1)) v(id)
                        """, List.of(read("VALUES_LOOKUP", "stage.values_lookup"))));
    }

    @Test
    void scalarCteAliasCannotHideAnIdenticallySpelledPhysicalTableInASiblingExpression() {
        String sql = """
                SELECT (WITH tag AS (SELECT id FROM stage.inner_source) SELECT id FROM tag) AS cte_value,
                       (SELECT id FROM tag) AS physical_value
                FROM stage.base
                """;
        var result = new MyBatisSqlAnalyzer().analyze(sql, "select", "mybatis.statement:sample.Expressions.scope", null);
        String physical = tableId("@missing", "@missing", "u:TAG");

        assertThat(result.reasons()).isEmpty();
        assertThat(result.fallbackAttempted()).isFalse();
        assertThat(result.references()).extracting(ref -> ref.identity().id(), MyBatisSqlAnalyzer.Reference::direction)
                .containsExactlyInAnyOrder(tuple(table("STAGE", "INNER_SOURCE"), "reads"),
                        tuple(physical, "reads"), tuple(table("STAGE", "BASE"), "reads"));
        var tag = result.references().stream().filter(ref -> physical.equals(ref.identity().id()))
                .findFirst().orElseThrow();
        assertThat(tag.start()).isEqualTo(sql.lastIndexOf("FROM tag") + "FROM ".length());
        assertThat(sql.substring(tag.start(), tag.end())).isEqualTo("tag");
        assertThat(tag.fallback()).isFalse();
    }

    @Test
    void pivotsWithXmlLookupKeepBothIndependentlyProvenReadsWhileMarkingUnsupportedShape() {
        String sql = """
                SELECT * FROM stage.base
                PIVOT XML (SUM(score) FOR state IN (SELECT state FROM stage.values_lookup))
                """;
        var result = new MyBatisSqlAnalyzer().analyze(sql, "select", "mybatis.statement:sample.Expressions.pivot", null);

        assertThat(result.reasons()).containsExactly("unsupported_sql");
        assertThat(result.fallbackAttempted()).isTrue();
        assertThat(result.references()).extracting(ref -> ref.identity().id(), MyBatisSqlAnalyzer.Reference::direction,
                MyBatisSqlAnalyzer.Reference::fallback)
                .containsExactlyInAnyOrder(tuple(table("STAGE", "BASE"), "reads", false),
                        tuple(table("STAGE", "VALUES_LOOKUP"), "reads", false));
    }

    @Test
    void valuesCanBeCompleteWithoutReferencesEvenWhenAStringSpellsAnSqlStatement() throws IOException {
        var fixture = new MyBatisSql420Fixture(project);
        fixture.mapper("ValuesMapper.xml", "sample.Values", """
                <select id="literals">VALUES (1, 'FROM decoy'), (2, 'UPDATE decoy')</select>
                """);

        var indexed = fixture.index();
        String statement = statementId("sample.Values", "literals");
        var artifact = indexed.artifact(statement);
        assertComplete(artifact);
        assertThat(indexed.from(statement)).isEmpty();
        assertThat(indexed.tableIds()).isEmpty();
        assertThat(indexed.diagnosticsFor(statement)).isEmpty();
        assertThat(analysis(artifact)).containsEntry("dependencies", List.of());
        assertThat(artifact.fields()).containsEntry("tables", List.of());
    }

    @Test
    void expressionAndOuterRelationCanSharePhysicalIdentityWithoutLosingDistinctFragmentEvidence() throws IOException {
        var fixture = new MyBatisSql420Fixture(project);
        fixture.mapper("ExpressionFragmentMapper.xml", "sample.ExpressionFragment", """
                <sql id="metric">(SELECT min(score) FROM stage.metrics)</sql>
                """);
        fixture.mapper("RelationFragmentMapper.xml", "sample.RelationFragment", """
                <sql id="relation">stage.metrics</sql>
                """);
        fixture.mapper("MetricsMapper.xml", "sample.Metrics", """
                <select id="measure">SELECT <include refid="sample.ExpressionFragment.metric"/> FROM <include refid="sample.RelationFragment.relation"/></select>
                """);

        var indexed = fixture.index();
        String statement = statementId("sample.Metrics", "measure");
        String metrics = table("STAGE", "METRICS");
        assertThat(indexed.tableIds()).containsExactly(metrics);
        assertThat(indexed.from(statement)).extracting(Link::type, Link::targetId, Link::confidence)
                .containsExactly(tuple("reads", metrics, Confidence.INFERRED));
        Link read = indexed.link(statement, "reads", metrics);
        assertThat(read.evidence()).extracting(Evidence::producer, Evidence::sourcePath, Evidence::lineStart,
                Evidence::lineEnd, Evidence::confidence, Evidence::precision)
                .containsExactlyInAnyOrder(
                        tuple("mybatis", path("ExpressionFragmentMapper.xml"), 2, 2, Confidence.INFERRED,
                                EvidencePrecision.PARTIAL_LINE),
                        tuple("mybatis", path("RelationFragmentMapper.xml"), 2, 2, Confidence.INFERRED,
                                EvidencePrecision.PARTIAL_LINE));
        assertThat(support(read)).hasSize(2).allSatisfy(item -> assertThat(item)
                .containsEntry("provenance", "JSQLPARSER").containsEntry("variant", 0));
        assertThat(dependency(read)).containsEntry("omittedSupportCount", 0)
                .containsEntry("applicability", "COMMON");
        assertThat(indexed.tableEvidence(metrics)).containsExactlyInAnyOrderElementsOf(read.evidence());
        assertThat(indexed.artifact(statement).evidence()).singleElement().satisfies(evidence ->
                assertThat(evidence.sourcePath()).isEqualTo(path("MetricsMapper.xml")));
        assertComplete(indexed.artifact(statement));
        assertThat(indexed.diagnosticsFor(statement)).isEmpty();
    }

    @Test
    void assignmentCaseSubqueriesRetainSeparateRoleAndMetadataThroughThePlugin() throws IOException {
        var fixture = new MyBatisSql420Fixture(project);
        fixture.mapper("CaseUpdateMapper.xml", "sample.CaseUpdate", """
                <update id="apply">UPDATE audit.orders AS dest SET score=CASE WHEN EXISTS (SELECT 1 FROM sales.waivers w WHERE w.id=dest.id) THEN COALESCE((SELECT avg(score) FROM sales.overrides), stage.score) ELSE stage.score END FROM (SELECT id, score FROM sales.staged) AS stage WHERE dest.id=stage.id RETURNING dest.id</update>
                """);

        var indexed = fixture.index();
        String statement = statementId("sample.CaseUpdate", "apply");
        String destination = table("AUDIT", "ORDERS");
        String waivers = table("SALES", "WAIVERS");
        String overrides = table("SALES", "OVERRIDES");
        String staged = table("SALES", "STAGED");
        assertThat(indexed.from(statement)).extracting(Link::type, Link::targetId, Link::confidence)
                .containsExactlyInAnyOrder(tuple("writes", destination, Confidence.INFERRED),
                        tuple("reads", waivers, Confidence.INFERRED), tuple("reads", overrides, Confidence.INFERRED),
                        tuple("reads", staged, Confidence.INFERRED));
        assertThat(indexed.tableIds()).containsExactlyInAnyOrder(destination, waivers, overrides, staged);
        assertThat(indexed.from(statement)).allSatisfy(link ->
                assertSingleSupport(link, path("CaseUpdateMapper.xml"), 2, Confidence.INFERRED));
        assertComplete(indexed.artifact(statement));
        assertThat(indexed.artifact(statement).fields())
                .containsEntry("tables", List.of("orders", "overrides", "staged", "waivers"));
    }

    private static Read read(String name, String raw) {
        return new Read(table("STAGE", name), raw);
    }

    private record Read(String tableId, String raw) {
    }
}
