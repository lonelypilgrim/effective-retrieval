package io.effective.retrieval.plugin.mybatis;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.ArtifactIds;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.model.structure.StructureSection;
import io.effective.retrieval.core.api.model.structure.StructureSectionItem;
import io.effective.retrieval.core.api.model.structure.StructureTruncation;
import io.effective.retrieval.core.api.plugin.ExtractionContext;
import io.effective.retrieval.core.api.plugin.StructureContext;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

class MyBatisDynamic420CoverageTest {
    private static final String NAMESPACE = "demo.Coverage";
    private static final String PATH = "src/main/resources/Coverage.xml";

    @TempDir
    Path root;

    @Test
    void aCompleteAlternativeProvesAbsenceEvenWhenAnotherAlternativeIsIncomplete() throws IOException {
        var run = analyze("""
                <select id="lookup">
                  <choose>
                    <when test="missing">SELECT id FROM ${unknown} JOIN app.mixed ON 1=1</when>
                    <when test="known">SELECT id FROM app.mixed JOIN app.common ON 1=1</when>
                    <otherwise>SELECT id FROM app.common</otherwise>
                  </choose>
                </select>
                """, Map.of());
        var statement = statement(run, "lookup");
        assertCoverage(statement, "INCOMPLETE", "unknown_substitution");
        assertThat(run.directionalLinks()).extracting(Link::targetId, Link::type)
                .containsExactlyInAnyOrder(tuple(table("MIXED"), "reads"), tuple(table("COMMON"), "reads"));
        Link mixed = link(run, "MIXED");
        Link common = link(run, "COMMON");
        assertThat(dependency(mixed)).containsEntry("applicability", "CONDITIONAL");
        assertThat(dependency(common)).containsEntry("applicability", "UNKNOWN");
        assertThat(supports(common)).extracting(support -> support.get("variant")).containsExactly(1, 2);
        assertThat(common.evidence()).extracting(Evidence::sourcePath).containsOnly(PATH);
        assertThat(run.diagnostics()).singleElement().satisfies(diagnostic -> {
            assertThat(diagnostic.code()).isEqualTo("mybatis.dynamic_sql_unresolved");
            assertThat(diagnostic.affectedArtifactIds()).containsExactly(statement.id());
            assertThat(diagnostic.details()).containsEntry("targetEmitted", true);
        });
    }

    @Test
    void retainingASecondConfidenceBandDoesNotOverflowSupportOrLoseThePrimaryResult() throws IOException {
        StringBuilder body = new StringBuilder("<select id=\"find\"><choose>\n");
        for (int branch = 0; branch < 9; branch++) {
            body.append("""
                    <when test="path%s">SELECT id FROM app.orders WHERE details IS JSON OBJECT</when>
                    """.formatted(branch));
        }
        body.append("""
                <otherwise>SELECT id FROM app.orders</otherwise>
                </choose></select>
                """);
        var run = analyze(body.toString(), Map.of());
        Artifact statement = statement(run, "find");
        assertCoverage(statement, "INCOMPLETE", "parse_error");
        Link link = link(run, "ORDERS");
        assertThat(run.directionalLinks()).containsExactly(link);
        assertThat(link.confidence()).isEqualTo(Confidence.INFERRED);
        assertThat(dependency(link)).containsEntry("applicability", "UNKNOWN").containsEntry("omittedSupportCount", 2);
        assertThat(supports(link)).extracting(support -> support.get("variant"))
                .containsExactly(0, 1, 2, 3, 4, 5, 6, 9);
        assertThat(supports(link).subList(0, 7)).extracting(support -> support.get("provenance"))
                .containsOnly("REGEX_FALLBACK");
        assertThat(supports(link).getLast()).containsEntry("provenance", "JSQLPARSER").doesNotContainKey("fallbackReason");
        assertThat(link.evidence()).extracting(Evidence::confidence).containsExactly(
                Confidence.INFERRED, Confidence.HEURISTIC, Confidence.HEURISTIC, Confidence.HEURISTIC,
                Confidence.HEURISTIC, Confidence.HEURISTIC, Confidence.HEURISTIC, Confidence.HEURISTIC);
        assertThat(MyBatisTableLinkExtractor.projectAnalyzed(List.of(statement))).singleElement().satisfies(restored -> {
            assertThat(restored.id()).isEqualTo(link.id());
            assertThat(restored.confidence()).isEqualTo(Confidence.INFERRED);
            assertThat(restored.evidence()).isEqualTo(link.evidence());
            assertThat(dependency(restored)).isEqualTo(dependency(link));
        });
    }

    @Test
    void structureTruncationPreservesTheCompleteGraphAndLeavesItsCoverageIntact() throws IOException {
        var run = analyze("""
                <update id="rollup">
                  UPDATE app.rollups SET amount = (SELECT SUM(value) FROM app.entries)
                  WHERE id IN (SELECT rollup_id FROM app.recompute_queue)
                </update>
                """, Map.of());
        Artifact statement = statement(run, "rollup");
        assertCoverage(statement, "COMPLETE");
        assertThat(run.directionalLinks()).extracting(Link::targetId, Link::type)
                .containsExactlyInAnyOrder(tuple(table("ROLLUPS"), "writes"),
                        tuple(table("ENTRIES"), "reads"), tuple(table("RECOMPUTE_QUEUE"), "reads"));
        var structure = new MyBatisStructureProvider();
        StructureSection all = section(structure.sections(statement, new StructureContext(statement, 8)),
                "mybatis.dependencies");
        StructureSection shortSection = section(structure.sections(statement, new StructureContext(statement, 1)),
                "mybatis.dependencies");
        assertThat(all.items()).extracting(StructureSectionItem::targetId, StructureSectionItem::kind)
                .containsExactlyInAnyOrder(tuple(table("ROLLUPS"), "writes"),
                        tuple(table("ENTRIES"), "reads"), tuple(table("RECOMPUTE_QUEUE"), "reads"));
        assertThat(all.truncation()).isNull();
        assertThat(shortSection.items()).containsExactly(all.items().getFirst());
        assertThat(shortSection.truncation()).isEqualTo(new StructureTruncation("mybatis.dependencies", 1, 1, 2, null));
        assertThat(shortSection.items()).allSatisfy(item -> {
            assertThat(item.confidence()).isEqualTo(Confidence.INFERRED);
            assertThat(item.details()).containsEntry("applicability", "COMMON");
        });
        assertThat(run.artifacts()).filteredOn(artifact -> artifact.kind().equals("db.table"))
                .extracting(Artifact::id).containsExactlyInAnyOrder(table("ROLLUPS"), table("ENTRIES"), table("RECOMPUTE_QUEUE"));
    }

    @Test
    void invalidMemberRejectsTheWholeIdentifierListWithoutAffectingAnotherKey() throws IOException {
        String rejected = "unsafe; DELETE FROM secret";
        var run = analyze("""
                <select id="lookup">
                  SELECT a.id FROM app.base a
                  JOIN ${safe} s ON s.id = a.id
                  JOIN ${mixed} x ON x.id = a.id
                </select>
                """, Map.of("identifierValues", Map.of(
                "safe", List.of("app.visible"), "mixed", List.of("app.guess", rejected))));
        Artifact statement = statement(run, "lookup");
        assertCoverage(statement, "INCOMPLETE", "unknown_substitution");
        assertThat(run.directionalLinks()).extracting(Link::targetId, Link::confidence).containsExactlyInAnyOrder(
                tuple(table("BASE"), Confidence.INFERRED), tuple(table("VISIBLE"), Confidence.INFERRED));
        Link safe = link(run, "VISIBLE");
        assertThat(dependency(safe)).containsEntry("applicability", "UNKNOWN");
        assertThat(supports(safe)).singleElement().satisfies(support -> {
            var conditions = (List<?>) support.get("conditions");
            assertThat(conditions).hasSize(2);
            assertThat(fields(conditions.getFirst())).containsEntry("kind", "binding")
                    .containsEntry("key", "safe").containsEntry("choice", 0);
            assertThat(fields(conditions.getLast())).containsEntry("kind", "unresolved")
                    .containsEntry("detail", "unresolved_value");
        });
        assertThat(run.artifacts()).extracting(Artifact::id).doesNotContain(table("GUESS"));
        assertThat(run.toString()).doesNotContain(rejected, "app.guess");
        var section = section(new MyBatisStructureProvider().sections(statement, new StructureContext(statement, 8)),
                "mybatis.dependencies");
        assertThat(section.toString()).doesNotContain(rejected, "app.guess", "SELECT a.id");
    }

    @Test
    void repeatedProfileValuesDoNotConsumeVariantsOrChangeChoiceOrdering() throws IOException {
        var run = analyze("""
                <select id="lookup">SELECT id FROM ${physical}</select>
                """, Map.of("identifierValues", Map.of("physical",
                List.of("app.zeta", "app.alpha", "app.zeta", "app.alpha"))));
        assertCoverage(statement(run, "lookup"), "COMPLETE");
        Link alpha = link(run, "ALPHA");
        Link zeta = link(run, "ZETA");
        assertThat(run.directionalLinks()).containsExactly(alpha, zeta);
        assertThat(dependency(alpha)).containsEntry("applicability", "CONDITIONAL");
        assertThat(dependency(zeta)).containsEntry("applicability", "CONDITIONAL");
        assertBinding(alpha, 0);
        assertBinding(zeta, 1);
        assertThat(run.diagnostics()).isEmpty();
    }

    @Test
    void independentSqlFailuresRetainStatementReasonsBeyondTheDiagnosticSampleCap() throws Exception {
        String body = IntStream.range(0, 10).mapToObj(index ->
                "<select id=\"m%02d\">SELECT id FROM app.orders WHERE details IS JSON OBJECT</select>".formatted(index))
                .collect(java.util.stream.Collectors.joining("\n"));
        MyBatisMapperFixture.at(root).mapper("Coverage.xml", NAMESPACE, body);
        var context = new ExtractionContext(null, null);
        var plugin = new MyBatisRetrievalPlugin();
        List<Artifact> artifacts = plugin.artifactExtractors().getFirst().extract(root, context);
        var statements = artifacts.stream().filter(artifact -> artifact.kind().equals("mybatis.statement")).toList();
        List<String> expectedStatements = IntStream.range(0, 10)
                .mapToObj(index -> ArtifactIds.myBatisStatement(NAMESPACE, "m%02d".formatted(index))).toList();
        assertThat(statements).extracting(Artifact::id).containsExactlyElementsOf(expectedStatements);
        assertThat(statements).allSatisfy(statement -> assertCoverage(statement, "INCOMPLETE", "parse_error"));
        assertThat(MyBatisTableLinkExtractor.projectAnalyzed(statements)).extracting(Link::sourceId)
                .containsExactlyElementsOf(expectedStatements);
        for (String code : List.of("mybatis.dynamic_sql_unresolved", "mybatis.sql_fallback")) {
            List<Diagnostic> sampled = context.diagnostics().stream().filter(d -> d.code().equals(code)).toList();
            assertThat(sampled).extracting(d -> d.affectedArtifactIds().getFirst())
                    .containsExactlyElementsOf(expectedStatements.subList(0, 8));
            assertThat(sampled).allSatisfy(diagnostic -> {
                assertThat(diagnostic.sourceLocation()).isEqualTo(PATH);
                assertThat(diagnostic.details()).containsEntry("reason", "parse_error").containsEntry("targetEmitted", true);
                assertThat(diagnostic.message()).doesNotContain("JSON OBJECT", "net.sf.jsqlparser");
            });
        }
        context.flushDiagnosticBudgets();
        assertThat(context.diagnosticSummaries()).extracting(s -> s.code(), s -> s.totalCount(), s -> s.omittedCount())
                .containsExactlyInAnyOrder(tuple("mybatis.dynamic_sql_unresolved", 10, 2),
                        tuple("mybatis.sql_fallback", 10, 2));
    }

    @Test
    void knownUnmatchedDatabaseWithNoDefaultKeepsTheDeclarationWithoutSpeculativeLinks() throws IOException {
        var run = analyze("""
                <select id="find" databaseId="archive">SELECT id FROM app.archive_only</select>
                """, Map.of("databaseId", "private-unmatched"));
        Artifact artifact = statement(run, "find");
        assertCoverage(artifact, "COMPLETE");
        assertThat(fields(artifact.fields().get(MyBatisAnalysis.FIELD))).containsEntry("mapping", "NONE");
        assertThat(artifact.fields().get("tables")).asList().isEmpty();
        assertThat(artifact.evidence()).extracting(Evidence::sourcePath, Evidence::lineStart, Evidence::lineEnd)
                .containsExactly(tuple(PATH, 2, 2));
        assertThat(run.directionalLinks()).isEmpty();
        assertThat(run.artifacts()).noneMatch(candidate -> candidate.kind().equals("db.table"));
        assertThat(run.diagnostics()).singleElement().satisfies(diagnostic -> {
            assertThat(diagnostic.code()).isEqualTo("mybatis.source_unresolved");
            assertThat(diagnostic.details()).containsEntry("reason", "no_active_mapping").containsEntry("targetEmitted", false);
            assertThat(diagnostic.affectedArtifactIds()).containsExactly(artifact.id());
        });
        assertThat(run.toString()).doesNotContain("private-unmatched");
    }

    @Test
    void namedOnlyMappingsHaveAnUnmatchedAlternativeEvenWhenAllNamedCasesShareTheSameDependency() throws IOException {
        String body = """
                <select id="find" databaseId="east">SELECT id FROM app.shared_data</select>
                <select id="find" databaseId="west">SELECT id FROM app.shared_data</select>
                """;
        var unknown = analyze(body, Map.of());
        Artifact statement = statement(unknown, "find");
        assertCoverage(statement, "COMPLETE");
        assertThat(unknown.diagnostics()).isEmpty();
        assertThat(unknown.directionalLinks()).singleElement().satisfies(link -> {
            assertThat(link.targetId()).isEqualTo(table("SHARED_DATA"));
            assertThat(link.type()).isEqualTo("reads");
            assertThat(dependency(link)).containsEntry("applicability", "CONDITIONAL");
            assertThat(supports(link)).extracting(support -> support.get("variant")).containsExactly(1, 2);
            assertThat(supports(link)).extracting(MyBatisDynamic420CoverageTest::databaseSelector)
                    .containsExactly("east", "west");
        });

        var fixed = analyze(body, Map.of("databaseId", "west"));
        Artifact selected = statement(fixed, "find");
        assertCoverage(selected, "COMPLETE");
        assertThat(selected.id()).isEqualTo(statement.id());
        assertThat(selected.evidence()).extracting(Evidence::lineStart).containsExactly(2, 3);
        assertThat(fixed.directionalLinks()).singleElement().satisfies(link -> {
            assertThat(link.targetId()).isEqualTo(table("SHARED_DATA"));
            assertThat(dependency(link)).containsEntry("applicability", "COMMON");
            assertThat(supports(link)).singleElement().satisfies(support -> {
                assertThat(support).containsEntry("variant", 0);
                assertThat(databaseSelector(support)).isEqualTo("west");
            });
            assertThat(link.evidence()).extracting(Evidence::lineStart).containsExactly(3);
        });
    }

    @Test
    void applicabilityIsComputedPerDirectionAcrossDefaultAndNamedMappings() throws IOException {
        var run = analyze("""
                <insert id="copy">INSERT INTO app.revisions SELECT * FROM app.shared_data</insert>
                <insert id="copy" databaseId="east">INSERT INTO app.revisions SELECT * FROM app.revisions</insert>
                <insert id="copy" databaseId="west">
                  INSERT INTO app.revisions SELECT * FROM app.shared_data
                  <if test="pick">UNION ALL SELECT * FROM app.revisions</if>
                </insert>
                """, Map.of());
        Artifact statement = statement(run, "copy");
        assertCoverage(statement, "COMPLETE");
        assertThat(run.directionalLinks()).extracting(Link::targetId, Link::type, Link::confidence)
                .containsExactlyInAnyOrder(tuple(table("REVISIONS"), "writes", Confidence.INFERRED),
                        tuple(table("REVISIONS"), "reads", Confidence.INFERRED),
                        tuple(table("SHARED_DATA"), "reads", Confidence.INFERRED));
        Link writes = direction(run, "REVISIONS", "writes");
        Link reads = direction(run, "REVISIONS", "reads");
        Link shared = direction(run, "SHARED_DATA", "reads");
        assertThat(writes.id()).isNotEqualTo(reads.id());
        assertThat(dependency(writes)).containsEntry("applicability", "COMMON");
        assertThat(dependency(reads)).containsEntry("applicability", "CONDITIONAL");
        assertThat(dependency(shared)).containsEntry("applicability", "CONDITIONAL");
        assertThat(supports(writes)).extracting(MyBatisDynamic420CoverageTest::databaseSelector)
                .containsExactly("default", "east", "west", "west");
        assertThat(supports(reads)).extracting(MyBatisDynamic420CoverageTest::databaseSelector)
                .containsExactly("east", "west");
        assertThat(supports(shared)).extracting(MyBatisDynamic420CoverageTest::databaseSelector)
                .containsExactly("default", "west", "west");
        assertThat(supports(reads).getLast().get("conditions")).asList().anySatisfy(condition ->
                assertThat(fields(condition)).containsEntry("kind", "if").containsEntry("outcome", true));
        assertThat(run.artifacts()).filteredOn(artifact -> artifact.kind().equals("db.table")).extracting(Artifact::id)
                .containsExactlyInAnyOrder(table("REVISIONS"), table("SHARED_DATA"));
    }

    @Test
    void sameDatabaseConflictKeepsOtherDatabaseCasesAndNeverSelectsByFileOrdering() throws IOException {
        var fixture = MyBatisMapperFixture.at(root);
        fixture.mapper("ZZConflict.xml", NAMESPACE, """
                <select id="find" databaseId="east">SELECT id FROM app.first_conflict</select>
                """);
        fixture.mapper("AAConflict.xml", NAMESPACE, """
                <select id="find" databaseId="east">SELECT id FROM app.second_conflict</select>
                """);
        var run = analyze("""
                <select id="find">SELECT id FROM app.fallback_base</select>
                <select id="find" databaseId="west">SELECT id FROM app.west_only</select>
                """, Map.of());
        Artifact statement = statement(run, "find");
        assertCoverage(statement, "INCOMPLETE", "mapping_conflict");
        assertThat(statement.evidence()).extracting(Evidence::sourcePath, Evidence::lineStart)
                .containsExactlyInAnyOrder(tuple("src/main/resources/AAConflict.xml", 2),
                        tuple("src/main/resources/ZZConflict.xml", 2), tuple(PATH, 2), tuple(PATH, 3));
        assertThat(run.directionalLinks()).extracting(Link::targetId, Link::type).containsExactlyInAnyOrder(
                tuple(table("FALLBACK_BASE"), "reads"), tuple(table("WEST_ONLY"), "reads"));
        assertThat(run.directionalLinks()).allSatisfy(link ->
                assertThat(dependency(link)).containsEntry("applicability", "CONDITIONAL"));
        assertThat(run.diagnostics()).extracting(Diagnostic::code)
                .containsExactlyInAnyOrder("mybatis.dynamic_sql_unresolved", "mybatis.source_unresolved");
        assertThat(run.diagnostics()).allSatisfy(diagnostic -> {
            assertThat(diagnostic.affectedArtifactIds()).containsExactly(statement.id());
            assertThat(diagnostic.details()).containsEntry("reason", "mapping_conflict").containsEntry("targetEmitted", true);
        });
        assertThat(run.artifacts()).extracting(Artifact::id)
                .doesNotContain(table("FIRST_CONFLICT"), table("SECOND_CONFLICT"));
    }

    private static String databaseSelector(Map<String, Object> support) {
        var conditions = (List<?>) support.get("conditions");
        return conditions.stream().map(MyBatisDynamic420CoverageTest::fields)
                .filter(condition -> condition.get("kind").equals("database"))
                .map(condition -> (String) condition.getOrDefault("selector", "default"))
                .findFirst().orElseThrow();
    }

    private static Link direction(MyBatisLineage.Run run, String name, String direction) {
        return run.directionalLinks().stream()
                .filter(link -> link.targetId().equals(table(name)) && link.type().equals(direction))
                .findFirst().orElseThrow();
    }

    private MyBatisLineage.Run analyze(String body, Map<String, Object> settings) throws IOException {
        MyBatisMapperFixture.at(root).mapper("Coverage.xml", NAMESPACE, body);
        var profile = new ProjectProfile("test", root, List.of(), List.of(),
                Map.of("mybatis", settings), List.of(), Map.of(), "test");
        return MyBatisLineage.analyze(root, new ExtractionContext(profile, null));
    }

    private static void assertBinding(Link link, int ordinal) {
        assertThat(supports(link)).singleElement().satisfies(support -> {
            assertThat(support).containsEntry("variant", ordinal);
            assertThat((List<?>) support.get("conditions")).singleElement().satisfies(condition ->
                    assertThat(fields(condition)).containsEntry("kind", "binding")
                            .containsEntry("key", "physical").containsEntry("choice", ordinal));
        });
    }

    private static void assertCoverage(Artifact artifact, String coverage, String... reasons) {
        var analysis = fields(artifact.fields().get(MyBatisAnalysis.FIELD));
        assertThat(analysis.get("coverage")).isEqualTo(coverage);
        assertThat(analysis.get("reasonCodes")).asList().containsExactlyInAnyOrder((Object[]) reasons);
    }

    private static Artifact statement(MyBatisLineage.Run run, String name) {
        return run.artifacts().stream().filter(a -> a.id().equals(ArtifactIds.myBatisStatement(NAMESPACE, name)))
                .findFirst().orElseThrow();
    }

    private static String table(String name) {
        return MyBatisSqlAnalysisTest.qualified("APP", name);
    }

    private static Link link(MyBatisLineage.Run run, String name) {
        return run.directionalLinks().stream().filter(candidate -> candidate.targetId().equals(table(name)))
                .findFirst().orElseThrow();
    }

    private static StructureSection section(List<StructureSection> sections, String name) {
        return sections.stream().filter(candidate -> candidate.name().equals(name)).findFirst().orElseThrow();
    }

    private static Map<String, Object> dependency(Link link) {
        return fields(link.fields().get(MyBatisAnalysis.FIELD));
    }

    private static List<Map<String, Object>> supports(Link link) {
        return ((List<?>) dependency(link).get("support")).stream().map(MyBatisDynamic420CoverageTest::fields).toList();
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> fields(Object value) {
        return (Map<String, Object>) value;
    }
}
