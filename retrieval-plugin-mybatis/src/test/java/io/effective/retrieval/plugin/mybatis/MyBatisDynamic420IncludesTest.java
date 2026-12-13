package io.effective.retrieval.plugin.mybatis;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.ArtifactIds;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.ExtractionContext;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.apache.ibatis.builder.xml.XMLMapperBuilder;
import org.apache.ibatis.session.Configuration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

class MyBatisDynamic420IncludesTest {
    private static final String NS = "demo.Report";
    private static final String SOURCE_PATH = "src/main/resources/Report.xml";
    private static final String PARTS_PATH = "src/main/resources/Parts.xml";
    private static final String THIRD_PATH = "src/main/resources/Shared.xml";
    private static final String STATEMENT = ArtifactIds.myBatisStatement(NS, "find");

    @TempDir
    Path project;

    @Test
    void aQualifiedIncludePreservesItsFragmentOriginWhileUsingCallSiteProperties() throws Exception {
        Path parts = mapper("Parts.xml", "demo.Parts", """
                <sql id="relation">${catalog}.${table}</sql>
                """);
        Path main = mapper("Report.xml", NS, """
                <select id="find" resultType="map">
                  SELECT id FROM
                  <include refid="demo.Parts.relation">
                    <property name="catalog" value="inventory"/>
                    <property name="table" value="purchased"/>
                  </include>
                </select>
                """);
        var actual = run(Map.of());
        assertThat(reference(null, parts, main, Map.of())).isEqualTo("SELECT id FROM inventory.purchased");
        assertCoverage(actual, "COMPLETE");
        assertThat(actual.directionalLinks()).singleElement().satisfies(link -> {
            assertRead(link, "INVENTORY", "PURCHASED", Confidence.INFERRED);
            assertThat(link.evidence()).extracting(Evidence::sourcePath, Evidence::lineStart, Evidence::lineEnd)
                    .containsExactly(tuple(PARTS_PATH, 3, 3));
            assertThat(firstCondition(link, "include"))
                    .containsEntry("path", SOURCE_PATH)
                    .containsEntry("includeKey", "demo.Parts.relation")
                    .containsEntry("fragmentPath", PARTS_PATH)
                    .containsEntry("fragmentLineStart", 3)
                    .containsEntry("fragmentLineEnd", 3);
        });
        assertThat(statement(actual).evidence()).extracting(Evidence::sourcePath).containsExactly(SOURCE_PATH);
    }

    @Test
    void nestedQualifiedRefidIsResolvedInTheEnclosingPropertyScope() throws Exception {
        Path leaf = mapper("Shared.xml", "demo.Shared", """
                <sql id="archive">${schema}.archive_rows</sql>
                """);
        Path relay = mapper("Parts.xml", "demo.Parts", """
                <sql id="relay">
                  <include refid="${leaf}">
                    <property name="schema" value="${archiveSchema}"/>
                  </include>
                </sql>
                """);
        Path main = mapper("Report.xml", NS, """
                <select id="find" resultType="map">
                  SELECT id FROM
                  <include refid="demo.Parts.relay">
                    <property name="leaf" value="demo.Shared.archive"/>
                    <property name="archiveSchema" value="historical"/>
                  </include>
                </select>
                """);
        assertThat(reference(null, List.of(leaf, relay, main), Map.of()))
                .isEqualTo("SELECT id FROM historical.archive_rows");
        var actual = run(Map.of());
        assertCoverage(actual, "COMPLETE");
        assertThat(actual.directionalLinks()).singleElement().satisfies(link -> {
            assertRead(link, "HISTORICAL", "ARCHIVE_ROWS", Confidence.INFERRED);
            assertThat(link.evidence()).extracting(Evidence::sourcePath).containsExactly(THIRD_PATH);
            assertThat(conditions(link)).extracting(c -> c.get("includeKey"), c -> c.get("fragmentPath"))
                    .containsExactly(tuple("demo.Parts.relay", PARTS_PATH), tuple("demo.Shared.archive", THIRD_PATH));
            assertThat(conditions(link)).extracting(c -> c.get("path"))
                    .containsExactly(SOURCE_PATH, PARTS_PATH);
        });
    }

    @Test
    void childPropertyOverridesDoNotChangeTheEnclosingFragmentAfterTheInclude() throws Exception {
        Path parts = mapper("Parts.xml", "demo.Parts", """
                <sql id="inner">${schema}.audit_event</sql>
                <sql id="outer">
                  <include refid="demo.Parts.inner">
                    <property name="schema" value="archive"/>
                  </include>
                  UNION ALL SELECT id FROM ${schema}.audit_event
                </sql>
                """);
        Path main = mapper("Report.xml", NS, """
                <select id="find" resultType="map">
                  SELECT id FROM
                  <include refid="demo.Parts.outer">
                    <property name="schema" value="current_store"/>
                  </include>
                </select>
                """);
        assertThat(reference(null, parts, main, Map.of()))
                .isEqualTo("SELECT id FROM archive.audit_event UNION ALL SELECT id FROM current_store.audit_event");
        var actual = run(Map.of());
        assertCoverage(actual, "COMPLETE");
        assertThat(actual.directionalLinks()).extracting(Link::targetId).containsExactlyInAnyOrder(
                table("ARCHIVE", "AUDIT_EVENT"), table("CURRENT_STORE", "AUDIT_EVENT"));
        Link inner = target(actual, "ARCHIVE", "AUDIT_EVENT");
        Link outer = target(actual, "CURRENT_STORE", "AUDIT_EVENT");
        assertRead(inner, "ARCHIVE", "AUDIT_EVENT", Confidence.INFERRED);
        assertRead(outer, "CURRENT_STORE", "AUDIT_EVENT", Confidence.INFERRED);
        assertThat(conditions(inner)).extracting(c -> c.get("includeKey"))
                .containsExactly("demo.Parts.outer", "demo.Parts.inner");
        assertThat(conditions(outer)).extracting(c -> c.get("includeKey"))
                .containsExactly("demo.Parts.outer", "demo.Parts.inner");
        assertThat(inner.evidence().getFirst().lineStart()).isLessThan(outer.evidence().getFirst().lineStart());
    }

    @Test
    void staticIncludePropertyCanSelectWhichGuardIsReachable() throws Exception {
        Path parts = mapper("Parts.xml", "demo.Parts", """
                <sql id="filter">
                  <where>
                    <if test="${flag}">AND id IN (SELECT id FROM security.allowed_accounts)</if>
                  </where>
                </sql>
                """);
        Path main = mapper("Report.xml", NS, """
                <select id="find" resultType="map">
                  SELECT id FROM audit.accounts
                  <include refid="demo.Parts.filter">
                    <property name="flag" value="true"/>
                  </include>
                </select>
                """);
        assertThat(reference(null, parts, main, Map.of()))
                .isEqualTo("SELECT id FROM audit.accounts WHERE id IN (SELECT id FROM security.allowed_accounts)");
        var actual = run(Map.of());
        assertCoverage(actual, "COMPLETE");
        assertThat(actual.directionalLinks()).extracting(Link::targetId).containsExactlyInAnyOrder(
                table("AUDIT", "ACCOUNTS"), table("SECURITY", "ALLOWED_ACCOUNTS"));
        Link filtered = target(actual, "SECURITY", "ALLOWED_ACCOUNTS");
        assertRead(filtered, "SECURITY", "ALLOWED_ACCOUNTS", Confidence.INFERRED);
        assertThat(dependency(filtered)).containsEntry("applicability", "COMMON");
        assertThat(firstCondition(filtered, "if")).containsEntry("outcome", true).containsEntry("path", PARTS_PATH);
        assertThat(filtered.evidence()).extracting(Evidence::sourcePath).containsExactly(PARTS_PATH);
    }

    @Test
    void sameFileUnqualifiedAndForeignQualifiedFragmentsRetainDifferentOrigins() throws Exception {
        Path parts = mapper("Parts.xml", "demo.Parts", """
                <sql id="auditSource">archive.audit_log</sql>
                """);
        Path main = mapper("Report.xml", NS, """
                <sql id="base">app.entry_log</sql>
                <select id="find" resultType="map">
                  SELECT a.id FROM <include refid="base"/> a
                  JOIN <include refid="demo.Parts.auditSource"/> b ON a.id = b.id
                </select>
                """);
        assertThat(reference(null, parts, main, Map.of()))
                .isEqualTo("SELECT a.id FROM app.entry_log a JOIN archive.audit_log b ON a.id = b.id");
        var actual = run(Map.of());
        assertCoverage(actual, "COMPLETE");
        assertThat(actual.directionalLinks()).extracting(Link::targetId)
                .containsExactlyInAnyOrder(table("APP", "ENTRY_LOG"), table("ARCHIVE", "AUDIT_LOG"));
        Link local = target(actual, "APP", "ENTRY_LOG");
        Link foreign = target(actual, "ARCHIVE", "AUDIT_LOG");
        assertRead(local, "APP", "ENTRY_LOG", Confidence.INFERRED);
        assertRead(foreign, "ARCHIVE", "AUDIT_LOG", Confidence.INFERRED);
        assertThat(local.evidence()).extracting(Evidence::sourcePath).containsExactly(SOURCE_PATH);
        assertThat(foreign.evidence()).extracting(Evidence::sourcePath).containsExactly(PARTS_PATH);
        assertThat(conditions(local)).extracting(c -> c.get("fragmentPath"))
                .containsExactly(SOURCE_PATH, PARTS_PATH);
    }

    @Test
    void knownDatabaseSelectsItsNamedFragmentAndAnUnknownDatabaseUsesTheDefault() throws Exception {
        Path parts = mapper("Parts.xml", "demo.Parts", """
                <sql id="rows">baseline.orders</sql>
                <sql id="rows" databaseId="warehouse">warehouse.orders</sql>
                """);
        Path main = mapper("Report.xml", NS, """
                <select id="find" resultType="map">
                  SELECT id FROM <include refid="demo.Parts.rows"/>
                </select>
                """);
        assertThat(reference("warehouse", parts, main, Map.of())).isEqualTo("SELECT id FROM warehouse.orders");
        assertThat(reference("unused-vendor", parts, main, Map.of())).isEqualTo("SELECT id FROM baseline.orders");
        var named = run(Map.of("databaseId", "warehouse"));
        var defaulted = run(Map.of("databaseId", "unused-vendor"));
        assertCoverage(named, "COMPLETE");
        assertCoverage(defaulted, "COMPLETE");
        assertThat(named.directionalLinks()).singleElement().satisfies(link -> {
            assertRead(link, "WAREHOUSE", "ORDERS", Confidence.INFERRED);
            assertThat(firstCondition(link, "database")).containsEntry("selector", "warehouse")
                    .containsEntry("matched", true);
            assertThat(dependency(link)).containsEntry("applicability", "COMMON");
        });
        assertThat(defaulted.directionalLinks()).singleElement().satisfies(link -> {
            assertRead(link, "BASELINE", "ORDERS", Confidence.INFERRED);
            assertThat(firstCondition(link, "database")).containsEntry("matched", false)
                    .containsEntry("excludedSelectors", List.of("warehouse")).doesNotContainKey("selector");
        });
        assertThat(defaulted.directionalLinks().toString()).doesNotContain("unused-vendor");
    }

    @Test
    void profileIdentifierCannotSupplyAStaticIncludeRefid() throws Exception {
        mapper("Parts.xml", "demo.Parts", """
                <sql id="target">untrusted.replacement</sql>
                """);
        mapper("Report.xml", NS, """
                <select id="find" resultType="map">
                  SELECT id FROM reports.verified r
                  JOIN <include refid="${fragment}"/> replacement ON replacement.id = r.id
                </select>
                """);
        var actual = run(Map.of("identifierValues", Map.of("fragment", List.of("demo.Parts.target"))));
        assertCoverage(actual, "INCOMPLETE", "include_unresolved", "unknown_substitution");
        assertThat(actual.directionalLinks()).singleElement()
                .satisfies(link -> assertRead(link, "REPORTS", "VERIFIED", Confidence.INFERRED));
        assertThat(analysis(statement(actual)).get("issues")).asList().singleElement().satisfies(issue ->
                assertThat(fields(issue)).containsEntry("detail", "missing_or_dynamic_ref")
                        .containsEntry("path", SOURCE_PATH).doesNotContainKey("includeKey"));
        assertThat(actual.directionalLinks().toString()).doesNotContain("demo.Parts.target", "REPLACEMENT");
    }

    @Test
    void aCycleOnOneGuardArmPreservesTheOtherArmAndItsPreciseEvidence() throws Exception {
        mapper("Parts.xml", "demo.Parts", """
                <sql id="loop"><include refid="demo.Parts.loop"/></sql>
                <sql id="safe">safe.good_orders</sql>
                """);
        mapper("Report.xml", NS, """
                <select id="find" resultType="map">
                  SELECT id FROM
                  <choose>
                    <when test="bad"><include refid="demo.Parts.loop"/></when>
                    <otherwise><include refid="demo.Parts.safe"/></otherwise>
                  </choose>
                </select>
                """);
        var actual = run(Map.of());
        assertCoverage(actual, "INCOMPLETE", "include_unresolved", "unknown_substitution");
        assertThat(actual.directionalLinks()).singleElement().satisfies(link -> {
            assertRead(link, "SAFE", "GOOD_ORDERS", Confidence.INFERRED);
            assertThat(dependency(link)).containsEntry("applicability", "UNKNOWN");
            assertThat(link.evidence()).extracting(Evidence::sourcePath).containsExactly(PARTS_PATH);
            assertThat(conditions(link)).extracting(c -> c.get("kind"))
                    .containsExactly("when", "otherwise", "include");
        });
        assertThat(analysis(statement(actual)).get("issues")).asList().singleElement().satisfies(issue ->
                assertThat(fields(issue)).containsEntry("detail", "cycle").containsEntry("path", PARTS_PATH));
    }

    @Test
    void escapedFragmentTokenCannotUseTheCallSitesStaticPropertyAsProof() throws Exception {
        Path parts = mapper("Parts.xml", "demo.Parts", """
                <sql id="predicate">WHERE marker = '\\${relation}'</sql>
                """);
        Path main = mapper("Report.xml", NS, """
                <select id="find" resultType="map">
                  SELECT id FROM reports.verified
                  <include refid="demo.Parts.predicate">
                    <property name="relation" value="audit.static_decoy"/>
                  </include>
                </select>
                """);
        String runtime = "x' || (SELECT MAX(code) FROM audit.extra) || 'y";
        assertThat(reference(null, parts, main, Map.of("relation", runtime)))
                .isEqualTo("SELECT id FROM reports.verified WHERE marker = 'x' || (SELECT MAX(code) FROM audit.extra) || 'y'");
        var actual = run(Map.of());
        assertCoverage(actual, "INCOMPLETE", "unknown_substitution");
        assertThat(actual.directionalLinks()).singleElement()
                .satisfies(link -> assertRead(link, "REPORTS", "VERIFIED", Confidence.INFERRED));
        assertThat(actual.artifacts()).filteredOn(a -> a.kind().equals("db.table")).extracting(Artifact::id)
                .containsExactly(table("REPORTS", "VERIFIED"));
    }

    private Path mapper(String file, String namespace, String body) throws Exception {
        return MyBatisMapperFixture.at(project).mapperWithStandardDoctype(file, namespace, body);
    }

    private static String reference(String databaseId, Path parts, Path main, Map<String, Object> values)
            throws Exception {
        return reference(databaseId, List.of(parts, main), values);
    }

    private static String reference(String databaseId, List<Path> files, Map<String, Object> values)
            throws Exception {
        var configuration = new Configuration();
        configuration.setDatabaseId(databaseId);
        for (Path file : files) {
            try (var stream = Files.newInputStream(file)) {
                new XMLMapperBuilder(stream, configuration, file.getFileName().toString(),
                        configuration.getSqlFragments()).parse();
            }
        }
        var statement = configuration.getMappedStatement(NS + ".find");
        assertThat(statement.getDatabaseId()).isNull();
        return statement.getBoundSql(values).getSql().strip().replaceAll("\\s+", " ");
    }

    private MyBatisLineage.Run run(Map<String, Object> settings) {
        var profile = new ProjectProfile("test", project, List.of(), List.of(),
                Map.of("mybatis", settings), List.of(), Map.of(), "test");
        return MyBatisLineage.analyze(project, new ExtractionContext(profile, null));
    }

    private static Artifact statement(MyBatisLineage.Run run) {
        return run.artifacts().stream().filter(artifact -> artifact.id().equals(STATEMENT)).findFirst().orElseThrow();
    }

    private static void assertCoverage(MyBatisLineage.Run run, String coverage, String... reasons) {
        var fields = analysis(statement(run));
        assertThat(fields.get("coverage")).as("analysis reasons %s", fields.get("reasonCodes")).isEqualTo(coverage);
        assertThat(fields.get("reasonCodes")).asList().containsExactlyInAnyOrder((Object[]) reasons);
    }

    private static void assertRead(Link link, String schema, String name, Confidence confidence) {
        assertThat(link.sourceId()).isEqualTo(STATEMENT);
        assertThat(link.targetId()).isEqualTo(table(schema, name));
        assertThat(link.type()).isEqualTo("reads");
        assertThat(link.confidence()).isEqualTo(confidence);
    }

    private static String table(String schema, String name) {
        return MyBatisSqlAnalysisTest.qualified(schema, name);
    }

    private static Link target(MyBatisLineage.Run run, String schema, String name) {
        return run.directionalLinks().stream().filter(link -> link.targetId().equals(table(schema, name)))
                .findFirst().orElseThrow();
    }

    private static Map<?, ?> analysis(Artifact artifact) {
        return (Map<?, ?>) artifact.fields().get(MyBatisAnalysis.FIELD);
    }

    private static Map<String, Object> dependency(Link link) {
        return fields(link.fields().get(MyBatisAnalysis.FIELD));
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> fields(Object value) {
        return (Map<String, Object>) value;
    }

    private static List<Map<String, Object>> conditions(Link link) {
        var support = (Map<?, ?>) ((List<?>) dependency(link).get("support")).getFirst();
        @SuppressWarnings("unchecked")
        var result = (List<Map<String, Object>>) support.get("conditions");
        return result;
    }

    private static Map<String, Object> firstCondition(Link link, String kind) {
        return conditions(link).stream().filter(condition -> kind.equals(condition.get("kind")))
                .findFirst().orElseThrow();
    }
}
