package io.effective.retrieval.plugin.mybatis;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.ArtifactIds;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.EvidencePrecision;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.plugin.ExtractionContext;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.apache.ibatis.scripting.xmltags.XMLLanguageDriver;
import org.apache.ibatis.session.Configuration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

class MyBatisDynamic420ProjectionParityTest {
    private static final String XML_PATH = "src/main/resources/Rendered.xml";
    private static final String JAVA_PATH = "src/main/java/demo/AnnotatedMapper.java";
    private static final String XML_ID = ArtifactIds.myBatisStatement("demo.XmlMapper", "apply");
    private static final String JAVA_ID = ArtifactIds.myBatisStatement("demo.AnnotatedMapper", "apply");

    @TempDir
    Path root;

    @ParameterizedTest(name = "{0}")
    @MethodSource("statements")
    void bothIntakesProjectTheSameRolesForConcreteRenderAlternatives(Case scenario) throws Exception {
        writeMapperPair(scenario.verb(), scenario.body());
        var driver = new XMLLanguageDriver();
        var sql = driver.createSqlSource(new Configuration(), "<script>" + scenario.body() + "</script>", Map.class);
        assertThat(sql.getBoundSql(Map.of("pick", true)).getSql()).contains(scenario.matched()).doesNotContain(scenario.rejected());
        assertThat(sql.getBoundSql(Map.of("pick", false)).getSql()).contains(scenario.rejected()).doesNotContain(scenario.matched());

        var run = MyBatisLineage.analyze(root, new ExtractionContext(null, null));
        assertThat(run.diagnostics()).isEmpty();
        var xml = statement(run, XML_ID);
        var annotated = statement(run, JAVA_ID);
        assertThat(run.artifacts()).filteredOn(a -> a.kind().equals("mybatis.statement")).extracting(Artifact::id)
                .containsExactlyInAnyOrder(XML_ID, JAVA_ID);
        assertThat(run.artifacts()).filteredOn(a -> a.kind().equals("db.table")).extracting(Artifact::id)
                .containsExactlyInAnyOrderElementsOf(scenario.roles().stream().map(Role::target).distinct().toList());
        assertThat(analysis(xml)).containsEntry("coverage", "COMPLETE").containsEntry("reasonCodes", List.of());
        assertThat(analysis(annotated)).containsEntry("coverage", "COMPLETE").containsEntry("reasonCodes", List.of());
        assertThat(xml.fields()).containsEntry("sqlType", scenario.verb().toUpperCase(java.util.Locale.ROOT));
        assertThat(annotated.fields()).containsEntry("sqlType", xml.fields().get("sqlType"));
        assertThat(xml.evidence()).extracting(Evidence::sourcePath).containsExactly(XML_PATH);
        assertThat(annotated.evidence()).extracting(Evidence::sourcePath).containsExactly(JAVA_PATH);
        assertProjection(run, xml, XML_PATH, EvidencePrecision.PARTIAL_LINE, scenario.roles());
        assertProjection(run, annotated, JAVA_PATH, EvidencePrecision.EXACT_RANGE, scenario.roles());
    }

    @Test
    void unknownRawSuffixRemainsIncompleteInBothIntakesButDoesNotEraseALiteralRead() throws Exception {
        String body = """
                SELECT a.id FROM app.accounts a
                <if test="pick">JOIN ${untrusted} ref ON ref.id = a.id</if>
                """;
        writeMapperPair("select", body);
        var driver = new XMLLanguageDriver();
        var actual = driver.createSqlSource(new Configuration(), "<script>" + body + "</script>", Map.class);
        assertThat(actual.getBoundSql(Map.of("pick", true, "untrusted", "customer.private_table")).getSql())
                .contains("JOIN customer.private_table");
        assertThat(actual.getBoundSql(Map.of("pick", false)).getSql()).doesNotContain("JOIN");

        var run = MyBatisLineage.analyze(root, new ExtractionContext(null, null));
        assertThat(run.directionalLinks()).extracting(Link::sourceId, Link::targetId, Link::type, Link::confidence)
                .containsExactlyInAnyOrder(tuple(XML_ID, table("ACCOUNTS"), "reads", Confidence.INFERRED),
                        tuple(JAVA_ID, table("ACCOUNTS"), "reads", Confidence.INFERRED));
        for (String id : List.of(XML_ID, JAVA_ID)) {
            Artifact statement = statement(run, id);
            assertThat(analysis(statement)).containsEntry("coverage", "INCOMPLETE")
                    .containsEntry("reasonCodes", List.of("unknown_substitution"));
            var diagnostic = run.diagnostics().stream().filter(d -> d.affectedArtifactIds().equals(List.of(id)))
                    .findFirst().orElseThrow();
            assertThat(diagnostic.code()).isEqualTo("mybatis.dynamic_sql_unresolved");
            assertThat(diagnostic.sourceLocation()).isEqualTo(statement.sourceLocation());
            assertThat(diagnostic.details()).containsEntry("targetEmitted", true);
        }
        assertThat(run.directionalLinks()).allSatisfy(link -> {
            assertThat(dependency(link)).containsEntry("applicability", "UNKNOWN");
            assertThat(link.evidence()).extracting(Evidence::sourcePath).containsOnly(
                    link.sourceId().equals(XML_ID) ? XML_PATH : JAVA_PATH);
        });
        assertThat(run.artifacts()).filteredOn(a -> a.kind().equals("db.table"))
                .extracting(Artifact::id).containsExactly(table("ACCOUNTS"));
        assertThat(run.diagnostics().toString()).doesNotContain("customer.private_table");
    }

    @Test
    void escapedSubstitutionKeepsLiteralReadsWithoutCertifyingRuntimeLineage() throws Exception {
        String body = "SELECT id FROM app.readings WHERE marker = '\\${literal}'";
        writeMapperPair("select", body);
        Path plain = root.resolve("src/main/java/demo/PlainMapper.java");
        Files.writeString(plain, "package demo; interface PlainMapper {"
                + " @org.apache.ibatis.annotations.Select(\"" + escapeJavaBackslashes(body) + "\") int apply(); }");
        var driver = new XMLLanguageDriver();
        String value = "x' || (SELECT MAX(code) FROM audit.extra) || 'y";
        for (String sql : List.of(body, "<script>" + body + "</script>")) {
            var concrete = driver.createSqlSource(new Configuration(), sql, Map.class);
            assertThat(concrete.getBoundSql(Map.of("literal", value)).getSql()).contains("FROM audit.extra");
        }

        var run = MyBatisLineage.analyze(root, new ExtractionContext(null, null));
        String plainId = ArtifactIds.myBatisStatement("demo.PlainMapper", "apply");
        assertThat(run.directionalLinks()).extracting(Link::sourceId, Link::targetId, Link::confidence)
                .containsExactlyInAnyOrder(tuple(XML_ID, table("READINGS"), Confidence.INFERRED),
                        tuple(JAVA_ID, table("READINGS"), Confidence.INFERRED),
                        tuple(plainId, table("READINGS"), Confidence.INFERRED));
        assertThat(run.artifacts()).filteredOn(a -> a.kind().equals("db.table")).extracting(Artifact::id)
                .containsExactly(table("READINGS"));
        for (String id : List.of(XML_ID, JAVA_ID, plainId)) {
            Artifact statement = statement(run, id);
            assertThat(analysis(statement)).containsEntry("coverage", "INCOMPLETE")
                    .containsEntry("reasonCodes", List.of("unknown_substitution"));
        }
        assertThat(run.directionalLinks()).allSatisfy(link ->
                assertThat(dependency(link)).containsEntry("applicability", "UNKNOWN"));
        assertThat(run.diagnostics()).hasSize(3).allSatisfy(diagnostic -> {
            assertThat(diagnostic.code()).isEqualTo("mybatis.dynamic_sql_unresolved");
            assertThat(diagnostic.details()).containsEntry("reason", "unknown_substitution");
            assertThat(diagnostic.toString()).doesNotContain("audit.extra");
        });
    }

    private static Stream<Case> statements() {
        return Stream.of(
                new Case("insert", """
                        INSERT INTO app.rollups(id)
                        SELECT id FROM app.current_rows
                        <choose>
                          <when test="pick">UNION ALL SELECT id FROM app.archive_rows</when>
                          <otherwise>UNION ALL SELECT id FROM app.manual_rows</otherwise>
                        </choose>
                        """, "app.archive_rows", "app.manual_rows", List.of(
                        both("ROLLUPS", "writes"), both("CURRENT_ROWS", "reads"),
                        first("ARCHIVE_ROWS"), second("MANUAL_ROWS"))),
                new Case("update", """
                        UPDATE app.orders
                        <set>
                          <choose>
                            <when test="pick">owner_id = (SELECT id FROM app.owner_candidates),</when>
                            <otherwise>owner_id = (SELECT id FROM app.fallback_owners),</otherwise>
                          </choose>
                          revision = revision + 1,
                        </set>
                        WHERE id = #{id}
                        """, "app.owner_candidates", "app.fallback_owners", List.of(
                        both("ORDERS", "writes"), first("OWNER_CANDIDATES"), second("FALLBACK_OWNERS"))),
                new Case("delete", """
                        DELETE FROM app.expiring
                        <where>
                          <choose>
                            <when test="pick">id IN (SELECT id FROM app.lease_end)</when>
                            <otherwise>id IN (SELECT id FROM app.manual_expiration)</otherwise>
                          </choose>
                        </where>
                        """, "app.lease_end", "app.manual_expiration", List.of(
                        both("EXPIRING", "writes"), first("LEASE_END"), second("MANUAL_EXPIRATION"))),
                new Case("select", """
                        SELECT a.id,
                        <choose>
                          <when test="pick">(SELECT MAX(value) FROM app.observations)</when>
                          <otherwise>(SELECT MAX(value) FROM app.defaults)</otherwise>
                        </choose>
                        FROM app.assets a
                        """, "app.observations", "app.defaults", List.of(
                        both("ASSETS", "reads"), first("OBSERVATIONS"), second("DEFAULTS"))));
    }

    private void writeMapperPair(String verb, String body) throws IOException {
        MyBatisMapperFixture.at(root).mapper("Rendered.xml", "demo.XmlMapper",
                "<%s id=\"apply\">%s</%s>".formatted(verb, body, verb));
        Path path = root.resolve(JAVA_PATH);
        Files.createDirectories(path.getParent());
        String annotation = Character.toUpperCase(verb.charAt(0)) + verb.substring(1);
        Files.writeString(path, "package demo;\ninterface AnnotatedMapper {\n"
                + "@org.apache.ibatis.annotations." + annotation + "(\"\"\"\n<script>\n" + escapeJavaBackslashes(body)
                + "</script>\n\"\"\")\nint apply();\n}\n");
    }

    private static String escapeJavaBackslashes(String sql) {
        return sql.replace("\\", "\\\\");
    }

    private static void assertProjection(MyBatisLineage.Run run, Artifact statement, String source,
            EvidencePrecision precision, List<Role> roles) {
        var links = run.directionalLinks().stream().filter(link -> link.sourceId().equals(statement.id())).toList();
        assertThat(links).extracting(Link::targetId, Link::type)
                .containsExactlyInAnyOrderElementsOf(roles.stream().map(role -> tuple(role.target(), role.direction())).toList());
        assertThat(links).allSatisfy(link -> {
            var role = roles.stream().filter(expected -> expected.target().equals(link.targetId())
                    && expected.direction().equals(link.type())).findFirst().orElseThrow();
            assertThat(link.confidence()).isEqualTo(Confidence.INFERRED);
            assertThat(link.evidence()).allSatisfy(evidence -> {
                assertThat(evidence.sourcePath()).isEqualTo(source);
                assertThat(evidence.precision()).isEqualTo(precision);
                assertThat(evidence.confidence()).isEqualTo(Confidence.INFERRED);
            });
            var fields = dependency(link);
            assertThat(fields).containsEntry("targetId", role.target()).containsEntry("direction", role.direction())
                    .containsEntry("applicability", role.variants().size() == 2 ? "COMMON" : "CONDITIONAL");
            var supports = ((List<?>) fields.get("support")).stream().map(MyBatisDynamic420ProjectionParityTest::fields).toList();
            assertThat(supports).extracting(support -> support.get("variant"))
                    .containsExactlyElementsOf(role.variants().stream().map(Object.class::cast).toList());
            for (Map<String, Object> support : supports) {
                var conditions = ((List<?>) support.get("conditions")).stream()
                        .map(MyBatisDynamic420ProjectionParityTest::fields).toList();
                assertThat(conditions).allSatisfy(condition -> assertThat(condition).containsEntry("path", source));
                if (Integer.valueOf(0).equals(support.get("variant"))) {
                    assertThat(conditions).extracting(c -> c.get("kind"), c -> c.get("outcome"))
                            .containsExactly(tuple("when", true));
                } else {
                    assertThat(conditions).extracting(c -> c.get("kind"), c -> c.get("outcome"))
                            .containsExactly(tuple("when", false), tuple("otherwise", true));
                }
            }
        });
        assertThat(MyBatisTableLinkExtractor.projectAnalyzed(List.of(statement)))
                .extracting(Link::id, Link::evidence).containsExactlyInAnyOrderElementsOf(
                        links.stream().map(link -> tuple(link.id(), link.evidence())).toList());
    }

    private static Artifact statement(MyBatisLineage.Run run, String id) {
        return run.artifacts().stream().filter(artifact -> artifact.id().equals(id)).findFirst().orElseThrow();
    }

    private static String table(String name) {
        return MyBatisSqlAnalysisTest.qualified("APP", name);
    }

    private static Map<String, Object> analysis(Artifact artifact) {
        return fields(artifact.fields().get(MyBatisAnalysis.FIELD));
    }

    private static Map<String, Object> dependency(Link link) {
        return fields(link.fields().get(MyBatisAnalysis.FIELD));
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> fields(Object value) {
        return (Map<String, Object>) value;
    }

    private static Role both(String name, String direction) {
        return new Role(table(name), direction, List.of(0, 1));
    }

    private static Role first(String name) {
        return new Role(table(name), "reads", List.of(0));
    }

    private static Role second(String name) {
        return new Role(table(name), "reads", List.of(1));
    }

    private record Role(String target, String direction, List<Integer> variants) {
    }

    private record Case(String verb, String body, String matched, String rejected, List<Role> roles) {
        @Override
        public String toString() {
            return verb;
        }
    }
}
