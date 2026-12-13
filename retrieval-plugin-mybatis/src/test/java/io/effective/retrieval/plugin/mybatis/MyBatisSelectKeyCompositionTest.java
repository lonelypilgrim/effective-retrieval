package io.effective.retrieval.plugin.mybatis;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.ArtifactIds;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.plugin.ExtractionContext;
import io.effective.retrieval.core.api.plugin.StructureContext;
import io.effective.retrieval.core.api.model.ProjectProfile;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

class MyBatisSelectKeyCompositionTest {
    private static final String NAMESPACE = "example.KeyOperations";
    private static final String PATH = "src/main/resources/Keys.xml";
    private static final String ID = ArtifactIds.myBatisStatement(NAMESPACE, "apply");

    @TempDir
    Path project;

    @Test
    void readAndWriteOfTheSameTableStayDistinctAndCarryTheirOwnSupport() throws IOException {
        var run = analyze("""
                <insert id="apply">
                  <selectKey resultType="long" keyProperty="id" order="BEFORE">
                    SELECT MAX(id) FROM app.orders
                  </selectKey>
                  INSERT INTO app.orders(id) VALUES (#{id})
                </insert>
                """);
        assertThat(run.directionalLinks()).extracting(Link::sourceId, Link::type, Link::targetId, Link::confidence)
                .containsExactlyInAnyOrder(tuple(ID, "writes", table("ORDERS"), Confidence.INFERRED),
                        tuple(ID, "reads", table("ORDERS"), Confidence.INFERRED));
        var artifact = statement(run);
        assertThat(analysis(artifact)).containsEntry("coverage", "COMPLETE").containsEntry("reasonCodes", List.of());
        assertThat(run.artifacts()).filteredOn(a -> a.kind().equals("mybatis.statement"))
                .extracting(Artifact::id).containsExactly(ID);
        Link read = link(run, "reads", "ORDERS");
        Link write = link(run, "writes", "ORDERS");
        assertThat(read.id()).isNotEqualTo(write.id());
        assertThat(read.evidence()).extracting(Evidence::sourcePath, Evidence::lineStart, Evidence::lineEnd)
                .containsExactly(tuple(PATH, 3, 5));
        assertThat(write.evidence()).extracting(Evidence::sourcePath, Evidence::lineStart, Evidence::lineEnd)
                .containsExactly(tuple(PATH, 5, 7));
        assertThat(support(read)).singleElement().satisfies(s -> assertThat(s).containsEntry("keyOrder", "BEFORE"));
        assertThat(support(write)).singleElement().satisfies(s -> assertThat(s).doesNotContainKey("keyOrder"));

        var provider = new MyBatisStructureProvider();
        var sections = provider.sections(artifact, new StructureContext(artifact, 16));
        var rows = sections.stream().filter(section -> section.name().equals("mybatis.dependencies"))
                .findFirst().orElseThrow().items();
        assertThat(rows).extracting(row -> row.kind(), row -> row.targetId())
                .containsExactlyInAnyOrder(tuple("reads", table("ORDERS")), tuple("writes", table("ORDERS")));
        assertThat(rows).filteredOn(row -> row.kind().equals("reads")).singleElement().satisfies(row ->
                assertThat(row.details().get("support")).isEqualTo(support(read)));
        assertThat(MyBatisTableLinkExtractor.projectAnalyzed(List.of(artifact)))
                .extracting(Link::id, Link::evidence).containsExactlyInAnyOrder(
                        tuple(read.id(), read.evidence()), tuple(write.id(), write.evidence()));
    }

    @Test
    void theSameReadUsesOneEdgeAndKeepsParserAndKeyFallbackSupport() throws IOException {
        var run = analyze("""
                <insert id="apply">
                  <selectKey resultType="long" keyProperty="id" order="AFTER">
                    SELECT id FROM app.settings WHERE detail IS JSON OBJECT
                  </selectKey>
                  INSERT INTO app.outbox(id) SELECT id FROM app.settings
                </insert>
                """);
        assertThat(run.directionalLinks()).extracting(Link::type, Link::targetId)
                .containsExactlyInAnyOrder(tuple("reads", table("SETTINGS")), tuple("writes", table("OUTBOX")));
        var read = link(run, "reads", "SETTINGS");
        assertThat(read.confidence()).isEqualTo(Confidence.INFERRED);
        assertThat(read.evidence()).extracting(Evidence::confidence)
                .containsExactly(Confidence.INFERRED, Confidence.HEURISTIC);
        assertThat(support(read)).extracting(s -> s.get("provenance"), s -> s.get("keyOrder"))
                .containsExactly(tuple("JSQLPARSER", null), tuple("REGEX_FALLBACK", "AFTER"));
        assertThat(analysis(statement(run))).containsEntry("coverage", "INCOMPLETE");
        assertThat(run.diagnostics()).extracting(d -> d.code()).contains("mybatis.sql_fallback");
    }

    @Test
    void namedKeyWithoutDefaultMakesOnlyItsReadConditional() throws IOException {
        var run = analyze("""
                <update id="apply">
                  <selectKey resultType="long" keyProperty="id" databaseId="blue">
                    SELECT id FROM app.blue_keys
                  </selectKey>
                  UPDATE app.orders SET ready = 1
                </update>
                """);
        assertThat(analysis(statement(run))).containsEntry("coverage", "COMPLETE");
        assertThat(run.directionalLinks()).extracting(Link::type, Link::targetId)
                .containsExactlyInAnyOrder(tuple("reads", table("BLUE_KEYS")), tuple("writes", table("ORDERS")));
        var read = dependency(link(run, "reads", "BLUE_KEYS"));
        assertThat(read).containsEntry("applicability", "CONDITIONAL");
        assertThat(dependency(link(run, "writes", "ORDERS"))).containsEntry("applicability", "COMMON");
        assertThat(support(link(run, "reads", "BLUE_KEYS"))).singleElement().satisfies(s -> {
            assertThat(s).containsEntry("keyOrder", "AFTER");
            assertThat(s.get("conditions")).asList().containsExactly(
                    Map.of("kind", "database", "ordinal", 1, "matched", true, "selector", "blue"));
        });
        assertThat(support(link(run, "writes", "ORDERS"))).singleElement().satisfies(s ->
                assertThat(s).containsEntry("conditions", List.of()).doesNotContainKey("keyOrder"));
    }

    @Test
    void complementaryGuardsDoNotCreateAnUnprovedAbsenceBetweenPhases() throws IOException {
        var run = analyze("""
                <insert id="apply">
                  <selectKey resultType="long" keyProperty="id" order="BEFORE">
                    <choose>
                      <when test="flag">SELECT 1</when>
                      <otherwise>SELECT id FROM app.options</otherwise>
                    </choose>
                  </selectKey>
                  INSERT INTO app.outbox(id)
                  <choose>
                    <when test="flag">SELECT id FROM app.options</when>
                    <otherwise>SELECT 1</otherwise>
                  </choose>
                </insert>
                """);
        assertThat(analysis(statement(run))).containsEntry("coverage", "COMPLETE");
        assertThat(dependency(link(run, "reads", "OPTIONS"))).containsEntry("applicability", "UNKNOWN");
        assertThat(dependency(link(run, "writes", "OUTBOX"))).containsEntry("applicability", "COMMON");
        assertThat(support(link(run, "reads", "OPTIONS"))).extracting(s -> s.get("keyOrder"))
                .containsExactly(null, "BEFORE");
    }

    @Test
    void oversizedLaterKeyLeavesEarlierKeyAndAllMainCasesVisible() throws IOException {
        String oversize = "<if test=\"false\">JOIN app.phantom ON 1=1</if>".repeat(540);
        var run = analyze("""
                <update id="apply">
                  <selectKey resultType="long" keyProperty="id" databaseId="blue">
                    SELECT id FROM app.blue_keys
                  </selectKey>
                  <selectKey resultType="long" keyProperty="id" databaseId="zz-key">
                    SELECT id FROM app.exhausted%s
                  </selectKey>
                  UPDATE app.orders SET ready = 1
                </update>
                <update id="apply" databaseId="vendor">
                  UPDATE app.vendor_orders SET ready = 1
                </update>
                """.formatted(oversize));
        assertThat(run.directionalLinks()).extracting(Link::type, Link::targetId, Link::confidence)
                .containsExactlyInAnyOrder(tuple("writes", table("ORDERS"), Confidence.INFERRED),
                        tuple("writes", table("VENDOR_ORDERS"), Confidence.INFERRED),
                        tuple("reads", table("BLUE_KEYS"), Confidence.INFERRED));
        assertThat(analysis(statement(run))).containsEntry("coverage", "INCOMPLETE")
                .containsEntry("reasonCodes", List.of("variant_limit"));
        assertThat(support(link(run, "writes", "ORDERS"))).singleElement().satisfies(s ->
                assertThat(s.get("conditions")).asList().containsExactly(
                        Map.of("kind", "database", "ordinal", 0, "matched", false, "excludedSelectors", List.of("vendor"))));
        assertThat(run.artifacts()).extracting(Artifact::id).doesNotContain(table("EXHAUSTED"), table("PHANTOM"));
    }

    @Test
    void cappedSupportsRetainARepresentativeOfTheKeyPhaseAtTheSameConfidence() throws IOException {
        String arms = IntStream.range(0, 9)
                .mapToObj(i -> "<when test=\"v%s\">WHERE id IN (SELECT id FROM app.options)</when>".formatted(i))
                .collect(java.util.stream.Collectors.joining("\n"));
        var run = analyze("""
                <update id="apply">
                  <selectKey resultType="long" keyProperty="id">
                    SELECT id FROM app.options
                  </selectKey>
                  UPDATE app.outbox SET ready = 1
                  <choose>%s<otherwise>WHERE id IN (SELECT id FROM app.options)</otherwise></choose>
                </update>
                """.formatted(arms));
        Link read = link(run, "reads", "OPTIONS");
        assertThat(dependency(read)).containsEntry("omittedSupportCount", 3).containsEntry("applicability", "COMMON");
        assertThat(support(read)).hasSize(8);
        assertThat(support(read)).filteredOn(s -> s.containsKey("keyOrder")).singleElement().satisfies(s ->
                assertThat(s).containsEntry("keyOrder", "AFTER").containsEntry("confidence", "INFERRED"));
    }

    @Test
    void aKnownDatabaseDoesNotSpendDiscoveryBudgetOnALosingKey() throws IOException {
        String oversized = "<if test=\"false\">JOIN app.phantom ON 1=1</if>".repeat(540);
        var run = analyze("""
                <update id="apply">
                  <selectKey resultType="long" keyProperty="id">
                    SELECT id FROM app.default_keys%s
                  </selectKey>
                  <selectKey resultType="long" keyProperty="id" databaseId="blue">
                    SELECT id FROM app.blue_keys
                  </selectKey>
                  UPDATE app.orders SET ready = 1
                </update>
                """.formatted(oversized), "blue");
        assertThat(analysis(statement(run))).containsEntry("coverage", "COMPLETE")
                .containsEntry("reasonCodes", List.of());
        assertThat(run.directionalLinks()).extracting(Link::type, Link::targetId)
                .containsExactlyInAnyOrder(tuple("writes", table("ORDERS")), tuple("reads", table("BLUE_KEYS")));
        assertThat(dependency(link(run, "reads", "BLUE_KEYS"))).containsEntry("applicability", "COMMON");
        assertThat(support(link(run, "reads", "BLUE_KEYS"))).singleElement().satisfies(item -> {
            assertThat(item).containsEntry("keyOrder", "AFTER");
            assertThat(item.get("conditions")).asList().containsExactly(
                    Map.of("kind", "database", "ordinal", 0, "matched", true, "selector", "blue"));
        });
        assertThat(run.diagnostics()).isEmpty();
    }

    @Test
    void keyOnlyDatabaseCasesHaveTheirOwnOrdinalRosterWithoutRenumberingMainEvidence() throws IOException {
        var run = analyze("""
                <update id="apply">
                  <selectKey resultType="long" keyProperty="id" databaseId="mysql">
                    SELECT id FROM app.mysql_keys
                  </selectKey>
                  UPDATE app.orders SET ready = 1
                </update>
                <update id="apply" databaseId="pg">
                  <selectKey resultType="long" keyProperty="id" order="BEFORE">
                    SELECT id FROM app.pg_keys
                  </selectKey>
                  UPDATE app.pg_orders SET ready = 1
                </update>
                """);
        assertThat(analysis(statement(run))).containsEntry("coverage", "COMPLETE");
        assertThat(run.directionalLinks()).extracting(Link::type, Link::targetId)
                .containsExactlyInAnyOrder(tuple("writes", table("ORDERS")), tuple("writes", table("PG_ORDERS")),
                        tuple("reads", table("MYSQL_KEYS")), tuple("reads", table("PG_KEYS")));
        assertThat(run.directionalLinks()).allSatisfy(l ->
                assertThat(dependency(l)).containsEntry("applicability", "CONDITIONAL"));
        assertThat(support(link(run, "writes", "ORDERS"))).singleElement().satisfies(item -> {
            assertThat(item).doesNotContainKey("keyOrder");
            assertThat(item.get("conditions")).asList().containsExactly(
                    Map.of("kind", "database", "ordinal", 0, "matched", false, "excludedSelectors", List.of("pg")));
        });
        assertThat(support(link(run, "writes", "PG_ORDERS"))).singleElement().satisfies(item -> {
            assertThat(item).doesNotContainKey("keyOrder");
            assertThat(item.get("conditions")).asList().containsExactly(
                    Map.of("kind", "database", "ordinal", 1, "matched", true, "selector", "pg"));
        });
        assertThat(support(link(run, "reads", "PG_KEYS"))).singleElement().satisfies(item -> {
            assertThat(item).containsEntry("keyOrder", "BEFORE");
            assertThat(item.get("conditions")).asList().containsExactly(
                    Map.of("kind", "database", "ordinal", 2, "matched", true, "selector", "pg"));
        });
        assertThat(support(link(run, "reads", "MYSQL_KEYS"))).singleElement().satisfies(item -> {
            assertThat(item).containsEntry("keyOrder", "AFTER");
            assertThat(item.get("conditions")).asList().containsExactly(
                    Map.of("kind", "database", "ordinal", 1, "matched", true, "selector", "mysql"));
        });
    }

    @Test
    void ordinaryMapperReportsAnEarlierParseFailureBeforeAWorkLimit() throws IOException {
        String arms = IntStream.range(1, 31)
                .mapToObj(i -> "<when test=\"v%s\">SELECT id FROM app.options</when>".formatted(i))
                .collect(java.util.stream.Collectors.joining("\n"));
        var run = analyze("""
                <select id="apply" databaseId="vendor">
                  <choose>
                    <when test="v0">SELECT id FROM app.options WHERE detail IS JSON OBJECT</when>
                    %s
                    <otherwise>SELECT id FROM app.options</otherwise>
                  </choose>
                </select>
                """.formatted(arms));
        assertThat(analysis(statement(run))).containsEntry("coverage", "INCOMPLETE")
                .containsEntry("reasonCodes", List.of("parse_error", "variant_limit"));
        assertThat(run.directionalLinks()).extracting(Link::type, Link::targetId, Link::confidence)
                .containsExactly(tuple("reads", table("OPTIONS"), Confidence.INFERRED));
        assertThat(run.diagnostics()).filteredOn(d -> d.code().equals("mybatis.dynamic_sql_unresolved"))
                .singleElement().satisfies(d -> assertThat(d.details()).containsEntry("reason", "parse_error"));
    }

    @Test
    void keySqlWithReturningKeepsItsAstWriteAndReadRoles() throws IOException {
        var run = analyze("""
                <insert id="apply">
                  <selectKey resultType="long" keyProperty="id" order="BEFORE">
                    INSERT INTO app.keys(id) SELECT id FROM app.counters RETURNING id
                  </selectKey>
                  INSERT INTO app.orders(id) VALUES (#{id})
                </insert>
                """);
        assertThat(analysis(statement(run))).containsEntry("coverage", "COMPLETE");
        assertThat(run.directionalLinks()).extracting(Link::type, Link::targetId, Link::confidence)
                .containsExactlyInAnyOrder(tuple("writes", table("ORDERS"), Confidence.INFERRED),
                        tuple("writes", table("KEYS"), Confidence.INFERRED),
                        tuple("reads", table("COUNTERS"), Confidence.INFERRED));
        assertThat(support(link(run, "writes", "KEYS"))).singleElement().satisfies(item ->
                assertThat(item).containsEntry("keyOrder", "BEFORE").containsEntry("provenance", "JSQLPARSER"));
        assertThat(support(link(run, "reads", "COUNTERS"))).singleElement().satisfies(item ->
                assertThat(item).containsEntry("keyOrder", "BEFORE").containsEntry("provenance", "JSQLPARSER"));
        assertThat(support(link(run, "writes", "ORDERS"))).singleElement().satisfies(item ->
                assertThat(item).doesNotContainKey("keyOrder"));
    }

    private MyBatisLineage.Run analyze(String body) throws IOException {
        return analyze(body, null);
    }

    private MyBatisLineage.Run analyze(String body, String databaseId) throws IOException {
        MyBatisMapperFixture.at(project).mapper("Keys.xml", NAMESPACE, body);
        var profile = databaseId == null ? null : new ProjectProfile("test", project, List.of(), List.of(),
                Map.of("mybatis", Map.of("databaseId", databaseId)), List.of(), Map.of(), "test");
        return MyBatisLineage.analyze(project, new ExtractionContext(profile, null));
    }

    private static String table(String name) {
        return MyBatisSqlAnalysisTest.qualified("APP", name);
    }

    private static Artifact statement(MyBatisLineage.Run run) {
        return run.artifacts().stream().filter(a -> a.id().equals(ID)).findFirst().orElseThrow();
    }

    private static Link link(MyBatisLineage.Run run, String direction, String table) {
        return run.directionalLinks().stream().filter(l -> l.type().equals(direction) && l.targetId().equals(table(table)))
                .findFirst().orElseThrow();
    }

    private static Map<String, Object> analysis(Artifact artifact) {
        return map(artifact.fields().get(MyBatisAnalysis.FIELD));
    }

    private static Map<String, Object> dependency(Link link) {
        return map(link.fields().get(MyBatisAnalysis.FIELD));
    }

    private static List<Map<String, Object>> support(Link link) {
        return ((List<?>) dependency(link).get("support")).stream().map(MyBatisSelectKeyCompositionTest::map).toList();
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> map(Object raw) {
        return (Map<String, Object>) raw;
    }
}
