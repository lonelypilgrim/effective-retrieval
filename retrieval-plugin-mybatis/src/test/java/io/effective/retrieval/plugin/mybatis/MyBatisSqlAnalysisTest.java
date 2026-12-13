package io.effective.retrieval.plugin.mybatis;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.ArtifactLookupResult;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.LinkExtractionScope;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.model.ResolutionState;
import io.effective.retrieval.core.api.plugin.ArtifactLookup;
import io.effective.retrieval.core.api.plugin.ExtractionContext;
import io.effective.retrieval.core.api.plugin.LinkContext;
import io.effective.retrieval.core.api.plugin.ParseRunState;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.entry;
import static org.assertj.core.api.Assertions.tuple;

class MyBatisSqlAnalysisTest {
    static final String MAPPER_PATH = "src/main/resources/mappers/LineageMapper.xml";
    static final String STATEMENT_ID = "mybatis.statement:sample.LineageMapper.run";

    @TempDir Path project;

    @Test
    void insertReadsCteBodyAndJoinedSourceAndWritesOnlyTheTarget() throws IOException {
        Indexed indexed = index(project, "insert", """
                INSERT INTO audit.export_queue
                WITH recent AS (SELECT id FROM sales.orders)
                SELECT recent.id FROM RECENT JOIN sales.accounts a ON a.id = recent.id
                """);

        assertThat(indexed.links()).extracting(Link::type, Link::targetId, Link::confidence)
                .containsExactlyInAnyOrder(
                        tuple("writes", qualified("AUDIT", "EXPORT_QUEUE"), Confidence.INFERRED),
                        tuple("reads", qualified("SALES", "ORDERS"), Confidence.INFERRED),
                        tuple("reads", qualified("SALES", "ACCOUNTS"), Confidence.INFERRED));
        assertThat(indexed.tableIds()).containsExactlyInAnyOrder(
                qualified("AUDIT", "EXPORT_QUEUE"), qualified("SALES", "ORDERS"), qualified("SALES", "ACCOUNTS"));
        assertThat(indexed.analysis()).containsEntry("coverage", "COMPLETE");
        assertThat(indexed.links()).allSatisfy(link -> {
            assertThat(link.sourceId()).isEqualTo(STATEMENT_ID);
            assertThat(link.evidence()).singleElement().satisfies(evidence -> {
                assertThat(evidence.producer()).isEqualTo("mybatis");
                assertThat(evidence.sourcePath()).isEqualTo(MAPPER_PATH);
                assertThat(evidence.lineStart()).isBetween(2, 5);
                assertThat(evidence.lineEnd()).isBetween(evidence.lineStart(), 6);
            });
        });
    }

    @Test
    void innerCteCannotHidePhysicalNamesInSiblingQuery() throws IOException {
        Indexed indexed = index(project, "select", """
                SELECT id FROM physical_name
                UNION ALL
                SELECT id FROM (
                    WITH physical_name AS (SELECT id FROM sales.actual)
                    SELECT id FROM PHYSICAL_NAME
                ) sibling
                """);

        assertThat(indexed.links()).extracting(Link::type, Link::targetId)
                .containsExactlyInAnyOrder(tuple("reads", unqualified("PHYSICAL_NAME")),
                        tuple("reads", qualified("SALES", "ACTUAL")));
        assertThat(indexed.analysis()).containsEntry("coverage", "COMPLETE");
    }

    @Test
    void updateKeepsAllAssignmentsAndFromAndPredicateReads() throws IOException {
        Indexed indexed = index(project, "update", """
                UPDATE audit.destination AS dst
                SET x = (SELECT a FROM source.first_value),
                    y = (SELECT b FROM source.second_value)
                FROM source.main AS src
                WHERE EXISTS (SELECT 1 FROM source.eligible)
                """);

        assertThat(indexed.links()).extracting(Link::type, Link::targetId, Link::confidence)
                .containsExactlyInAnyOrder(
                        tuple("writes", qualified("AUDIT", "DESTINATION"), Confidence.INFERRED),
                        tuple("reads", qualified("SOURCE", "FIRST_VALUE"), Confidence.INFERRED),
                        tuple("reads", qualified("SOURCE", "SECOND_VALUE"), Confidence.INFERRED),
                        tuple("reads", qualified("SOURCE", "MAIN"), Confidence.INFERRED),
                        tuple("reads", qualified("SOURCE", "ELIGIBLE"), Confidence.INFERRED));
    }

    @Test
    void deleteUsingAndSubqueryAreReadWhileTargetIsWritten() throws IOException {
        Indexed indexed = index(project, "delete", """
                WITH c AS (SELECT id FROM source.selection)
                DELETE FROM audit.destination USING C
                WHERE id IN (SELECT id FROM audit.destination)
                """);

        assertThat(indexed.links()).extracting(Link::type, Link::targetId)
                .containsExactlyInAnyOrder(tuple("writes", qualified("AUDIT", "DESTINATION")),
                        tuple("reads", qualified("SOURCE", "SELECTION")),
                        tuple("reads", qualified("AUDIT", "DESTINATION")));
        assertThat(indexed.tableIds()).containsExactlyInAnyOrder(
                qualified("AUDIT", "DESTINATION"), qualified("SOURCE", "SELECTION"));
    }

    @Test
    void keepsQuotedDotsAndAtSignWithinTheirOriginalIdentifierParts() throws IOException {
        Indexed indexed = index(project, "select", """
                SELECT 'FROM PHANTOM' AS label, d.*
                FROM "Catalog"."Sale.Data"."Orders@Local" d
                JOIN [Audit].`Changes` a ON d.id = a.id
                """);

        assertThat(indexed.links()).extracting(Link::targetId).containsExactlyInAnyOrder(
                "db.table:catalog=q:Catalog;schema=q:Sale.Data;table=q:Orders@Local",
                "db.table:catalog=@missing;schema=q:Audit;table=q:Changes");
        assertThat(indexed.analysis()).contains(entry("coverage", "COMPLETE"));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("completeShapes")
    void primaryReportsExactRolesAndSourceSpans(String scenario, String sql, List<String> expected) {
        var result = new MyBatisSqlAnalyzer().analyze(sql, "ignored", STATEMENT_ID, null);

        assertThat(result.reasons()).as(scenario).isEmpty();
        assertThat(result.fallbackAttempted()).isFalse();
        assertThat(result.references()).extracting(ref -> "%s %s %s".formatted(ref.direction(),
                        ref.identity().id(), sql.substring(ref.start(), ref.end())))
                .containsExactlyInAnyOrderElementsOf(expected);
        assertThat(result.references()).allSatisfy(ref -> assertThat(ref.fallbackReason()).isNull());
    }

    private static Stream<Arguments> completeShapes() {
        return Stream.of(
                Arguments.of("DML-leading WITH retains real sources with case-insensitive alias exclusion", """
                        WITH recent AS (SELECT id FROM sales.orders)
                        INSERT INTO audit.queue SELECT * FROM RECENT
                        """, List.of("reads " + qualified("SALES", "ORDERS") + " sales.orders",
                        "writes " + qualified("AUDIT", "QUEUE") + " audit.queue")),
                Arguments.of("CTE from outer scope is visible in nested query and later CTE body", """
                        WITH c AS (SELECT * FROM sales.orders),
                             d AS (SELECT * FROM c)
                        SELECT * FROM d WHERE EXISTS(SELECT 1 FROM C)
                        """, List.of("reads " + qualified("SALES", "ORDERS") + " sales.orders")),
                Arguments.of("qualified source survives same-spelled CTE alias", """
                        WITH c AS (SELECT 1)
                        SELECT * FROM C JOIN sales.c ON 1=1
                        """, List.of("reads " + qualified("SALES", "C") + " sales.c")),
                Arguments.of("quoted CTE alias preserves case", """
                        WITH "Mixed" AS (SELECT 1 FROM sales.orders)
                        SELECT * FROM "Mixed" JOIN "mixed" ON 1=1
                        """, List.of("reads " + qualified("SALES", "ORDERS") + " sales.orders",
                        "reads db.table:catalog=@missing;schema=@missing;table=q:mixed \"mixed\"")),
                Arguments.of("insert values reads subquery but ignores string and column list", """
                        INSERT INTO audit.queue (id, label)
                        VALUES ((SELECT id FROM sales.orders), 'FROM fake')
                        """, List.of("writes " + qualified("AUDIT", "QUEUE") + " audit.queue",
                        "reads " + qualified("SALES", "ORDERS") + " sales.orders")),
                Arguments.of("scalar subqueries in SELECT, ON, WHERE and ORDER BY are visited", """
                        SELECT (SELECT v FROM source.projected) AS val
                        FROM source.base
                        LEFT JOIN source.joined ON EXISTS (SELECT 1 FROM source.pred)
                        WHERE id = ANY(SELECT id FROM source.filter)
                        ORDER BY (SELECT x FROM source.ordered)
                        """, List.of("reads " + qualified("SOURCE", "PROJECTED") + " source.projected",
                        "reads " + qualified("SOURCE", "BASE") + " source.base",
                        "reads " + qualified("SOURCE", "JOINED") + " source.joined",
                        "reads " + qualified("SOURCE", "PRED") + " source.pred",
                        "reads " + qualified("SOURCE", "FILTER") + " source.filter",
                        "reads " + qualified("SOURCE", "ORDERED") + " source.ordered")),
                Arguments.of("table function name is excluded but its source subquery is visited", """
                        SELECT * FROM PUBLIC.f((SELECT a FROM sales.orders)) x
                        """, List.of("reads " + qualified("SALES", "ORDERS") + " sales.orders")),
                Arguments.of("LATERAL derived query contributes inner table only", """
                        SELECT * FROM sales.orders o
                        LEFT JOIN LATERAL (SELECT 1 FROM audit.events e WHERE e.id=o.id) l ON true
                        """, List.of("reads " + qualified("SALES", "ORDERS") + " sales.orders",
                        "reads " + qualified("AUDIT", "EVENTS") + " audit.events")),
                Arguments.of("comma join and CROSS JOIN without an ON predicate", """
                        SELECT * FROM sales.orders o, sales.accounts a CROSS JOIN audit.events e
                        """, List.of("reads " + qualified("SALES", "ORDERS") + " sales.orders",
                        "reads " + qualified("SALES", "ACCOUNTS") + " sales.accounts",
                        "reads " + qualified("AUDIT", "EVENTS") + " audit.events")),
                Arguments.of("FOR UPDATE mentions a lock target without another read or write", """
                        SELECT o.* FROM sales.orders o FOR UPDATE OF o
                        """, List.of("reads " + qualified("SALES", "ORDERS") + " sales.orders")),
                Arguments.of("pseudo table excludes only a bare unquoted token", """
                        SELECT 1 FROM DUAL UNION ALL SELECT 1 FROM sales.DUAL UNION ALL SELECT 1 FROM "dual"
                        """, List.of("reads " + qualified("SALES", "DUAL") + " sales.DUAL",
                        "reads db.table:catalog=@missing;schema=@missing;table=q:dual \"dual\"")),
                Arguments.of("CRLF and tabs retain exact original offsets",
                        "SELECT\r\n\t* FROM\r\n\tsales.orders;",
                        List.of("reads " + qualified("SALES", "ORDERS") + " sales.orders")),
                Arguments.of("source verb is directional even when mapper tag differs", """
                        DELETE FROM sales.orders USING sales.accounts WHERE 1=1
                        """, List.of("writes " + qualified("SALES", "ORDERS") + " sales.orders",
                        "reads " + qualified("SALES", "ACCOUNTS") + " sales.accounts")));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("incompleteShapes")
    void unsupportedAstCannotReplaceKnownFactsOrMintAmbiguousTargets(
            String scenario, String sql, List<String> expected) {
        var result = new MyBatisSqlAnalyzer().analyze(sql, "select", STATEMENT_ID, null);

        assertThat(result.reasons()).as(scenario).containsExactly("unsupported_sql");
        assertThat(result.references()).extracting(ref -> ref.direction() + " " + ref.identity().id())
                .containsExactlyInAnyOrderElementsOf(expected);
        assertThat(result.references()).allSatisfy(ref -> assertThat(ref.fallbackReason()).isNull());
    }

    private static Stream<Arguments> incompleteShapes() {
        String orders = "reads " + qualified("SALES", "ORDERS");
        String accounts = "reads " + qualified("SALES", "ACCOUNTS");
        return Stream.of(
                Arguments.of("SELECT INTO preserves source read, with unknown destination semantics",
                        "SELECT * INTO backup FROM sales.orders", List.of(orders)),
                Arguments.of("DML OUTPUT INTO cannot be silently ignored",
                        "INSERT INTO audit.queue OUTPUT inserted.id INTO audit.log SELECT id FROM sales.orders",
                        List.of(orders, "writes " + qualified("AUDIT", "QUEUE"))),
                Arguments.of("data-bearing ON CONFLICT assignment does not complete unsupported upsert",
                        "INSERT INTO audit.queue VALUES (1) ON CONFLICT DO UPDATE SET x=(SELECT x FROM sales.orders)",
                        List.of(orders, "writes " + qualified("AUDIT", "QUEUE"))),
                Arguments.of("update target alias does not mint phantom, unrelated source is still read",
                        "UPDATE x SET id = a.id FROM sales.orders AS x JOIN sales.accounts a ON 1=1",
                        List.of(accounts)),
                Arguments.of("quoted FROM alias and bare target may bind in a case-folding dialect",
                        "UPDATE x SET id = a.id FROM sales.orders AS \"x\" JOIN sales.accounts a ON 1=1",
                        List.of(accounts)),
                Arguments.of("whitespace quoted UPDATE-FROM alias is a local unsupported input",
                        "UPDATE destination SET id=1 FROM sales.orders AS \" \" WHERE id=2",
                        List.of("writes " + unqualified("DESTINATION"), orders)),
                Arguments.of("empty quoted CTE alias does not hide independent physical sources",
                        "WITH \"\" AS (SELECT id FROM sales.orders) SELECT id FROM sales.accounts",
                        List.of(orders, accounts)),
                Arguments.of("MySQL multi-target delete roles are unresolved",
                        "DELETE t, q FROM physical t JOIN q ON 1=1", List.of()),
                Arguments.of("MySQL multi-table update cannot label joined table read-only",
                        "UPDATE t JOIN q ON 1=1 SET q.x=t.x", List.of()),
                Arguments.of("recursive CTE preserves independent base fact without alias",
                        "WITH RECURSIVE c AS (SELECT * FROM sales.orders UNION ALL SELECT * FROM c) SELECT * FROM c",
                        List.of(orders)),
                Arguments.of("nonrecursive self name cannot be interpreted across dialects",
                        "WITH c AS (SELECT * FROM c JOIN sales.orders ON 1=1) SELECT * FROM c",
                        List.of(orders)),
                Arguments.of("mixed-case quote status cannot prove an unqualified CTE reference",
                        "WITH \"Mixed\" AS (SELECT * FROM sales.orders) SELECT * FROM MIXED", List.of(orders)),
                Arguments.of("vendor colon qualifier discarded by parser never becomes a dot qualifier",
                        "SELECT * FROM catalog:sales.orders", List.of()),
                Arguments.of("four-part qualified target must not truncate to three parts",
                        "SELECT * FROM host.catalog.sales.orders", List.of()),
                Arguments.of("explicitly missing schema token is incomplete",
                        "SELECT * FROM catalog..orders", List.of()),
                Arguments.of("Oracle unquoted database link cannot masquerade as local table",
                        "SELECT * FROM sales.orders@remote", List.of()),
                Arguments.of("adjacent backticks cannot become a shorter identifier with an alias",
                        "SELECT * FROM `Orders``Archive`", List.of()));
    }

    static Indexed index(Path project, String kind, String sql) throws IOException {
        return indexMapper(project, "<" + kind + " id=\"run\">\n" + sql + "</" + kind + ">");
    }

    @Test
    void malformedQuotedAliasDoesNotDiscardSupportedVariantsOrSiblingStatements() throws IOException {
        Indexed indexed = indexMapper(project, """
                <select id="run">
                  <choose>
                    <when test="useCte">
                      WITH " " AS (SELECT id FROM sales.cte_source) SELECT id FROM sales.outer_source
                    </when>
                    <otherwise>SELECT id FROM sales.sibling_variant</otherwise>
                  </choose>
                </select>
                <select id="sibling">SELECT id FROM sales.sibling_statement</select>
                """);

        String sibling = "mybatis.statement:sample.LineageMapper.sibling";
        assertThat(indexed.links()).extracting(Link::sourceId, Link::targetId, Link::confidence)
                .containsExactlyInAnyOrder(
                        tuple(STATEMENT_ID, qualified("SALES", "CTE_SOURCE"), Confidence.INFERRED),
                        tuple(STATEMENT_ID, qualified("SALES", "OUTER_SOURCE"), Confidence.INFERRED),
                        tuple(STATEMENT_ID, qualified("SALES", "SIBLING_VARIANT"), Confidence.INFERRED),
                        tuple(sibling, qualified("SALES", "SIBLING_STATEMENT"), Confidence.INFERRED));
        assertThat(indexed.analysis()).containsEntry("coverage", "INCOMPLETE")
                .containsEntry("reasonCodes", List.of("unsupported_sql"));
        assertThat(indexed.diagnostics()).filteredOn(d -> d.code().equals("mybatis.dynamic_sql_unresolved"))
                .singleElement().satisfies(d -> {
                    assertThat(d.affectedArtifactIds()).containsExactly(STATEMENT_ID);
                    assertThat(d.details()).containsEntry("reason", "unsupported_sql");
                });
    }

    private static Indexed indexMapper(Path project, String mapperBody) throws IOException {
        MyBatisMapperFixture.at(project).mapper("mappers/LineageMapper.xml", "sample.LineageMapper",
                mapperBody);
        ProjectProfile profile = new ProjectProfile("test", project, List.of(), List.of(), Map.of(),
                List.of(), Map.of(), "test");
        ArtifactLookup lookup = query -> new ArtifactLookupResult(query, List.of(), ResolutionState.UNRESOLVED,
                List.of());
        ParseRunState state = ParseRunState.create();
        ExtractionContext extraction = new ExtractionContext(profile, lookup);
        extraction.setPluginId("mybatis");
        extraction.setParseRunState(state);
        MyBatisRetrievalPlugin plugin = new MyBatisRetrievalPlugin();
        List<Artifact> artifacts = plugin.artifactExtractors().getFirst().extract(project, extraction);
        LinkContext linking = new LinkContext(profile, lookup, artifacts, LinkExtractionScope.PROJECT_WIDE);
        linking.setPluginId("mybatis");
        linking.setParseRunState(state);
        List<Link> links = plugin.linkExtractors().getFirst().extract(linking);
        List<Diagnostic> diagnostics = new ArrayList<>(extraction.diagnostics());
        diagnostics.addAll(linking.diagnostics());
        return new Indexed(artifacts, links, diagnostics);
    }

    static String qualified(String schema, String name) {
        return "db.table:catalog=@missing;schema=u:" + schema + ";table=u:" + name;
    }

    static String unqualified(String name) {
        return "db.table:catalog=@missing;schema=@missing;table=u:" + name;
    }

    record Indexed(List<Artifact> artifacts, List<Link> links, List<Diagnostic> diagnostics) {
        Artifact statement() {
            return artifacts.stream().filter(artifact -> artifact.id().equals(STATEMENT_ID))
                    .findFirst().orElseThrow();
        }

        List<String> tableIds() {
            return artifacts.stream().filter(artifact -> artifact.kind().equals("db.table"))
                    .map(Artifact::id).toList();
        }

        @SuppressWarnings("unchecked")
        Map<String, Object> analysis() {
            return (Map<String, Object>) statement().fields().getOrDefault("mybatis.analysis", Map.of());
        }
    }
}
