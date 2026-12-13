package io.effective.retrieval.plugin.mybatis;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.ArtifactIds;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.EvidencePrecision;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.plugin.ExtractionContext;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

class MyBatisDynamic420BoundsTest {
    private static final String NS = "test.Bounds";
    private static final String MAPPER = "src/main/resources/Bounds.xml";
    private static final MyBatisAnalysis.Origin SCRIPT =
            new MyBatisAnalysis.Origin("src/main/java/test/Bounds.java", 11, 12, EvidencePrecision.PARTIAL_LINE);

    @TempDir
    Path root;

    @Test
    void terminalBudgetKeepsTheFirst32DistinctTargetsAndDoesNotApplyToSiblingStatements() throws Exception {
        String body = IntStream.range(0, 33)
                .mapToObj(i -> "<when test=\"v%s\">SELECT id FROM app.branch_%02d</when>".formatted(i, i))
                .collect(java.util.stream.Collectors.joining("\n"));
        var run = analyze("<select id=\"bounded\"><choose>" + body + "</choose></select>\n"
                + "<select id=\"sibling\">SELECT id FROM app.independent</select>");
        Artifact bounded = statement(run, "bounded");
        Artifact sibling = statement(run, "sibling");
        assertCoverage(bounded, "INCOMPLETE", "variant_limit");
        assertCoverage(sibling, "COMPLETE");
        List<Link> links = links(run, bounded);
        List<String> expected = IntStream.range(0, 32)
                .mapToObj(i -> table("BRANCH_%02d".formatted(i))).toList();
        assertThat(links).extracting(Link::targetId).containsExactlyElementsOf(expected);
        assertThat(links).allSatisfy(link -> {
            assertThat(link.type()).isEqualTo("reads");
            assertThat(link.confidence()).isEqualTo(Confidence.INFERRED);
            assertThat(analysis(link.fields())).containsEntry("applicability", "CONDITIONAL");
        });
        assertThat(links.getFirst().evidence()).extracting(Evidence::sourcePath).containsExactly(MAPPER);
        assertThat(run.artifacts()).extracting(Artifact::id).doesNotContain(table("BRANCH_32"));
        assertThat(links(run, sibling)).extracting(Link::targetId, Link::type)
                .containsExactly(tuple(table("INDEPENDENT"), "reads"));
        assertThat(run.diagnostics()).singleElement().satisfies(d -> assertLimitDiagnostic(d, bounded));
    }

    @Test
    void expansionStepBudgetCanStopBeforeEvenTwoCompleteShapesExist() throws IOException {
        String falseGuards = "<if test=\"false\">UNION ALL SELECT id FROM app.decoy</if>".repeat(520);
        var run = analyze("""
                <select id="bounded">
                  <choose>
                    <when test="fast">SELECT id FROM app.fast_path</when>
                    <otherwise>SELECT id FROM app.slow_path%s</otherwise>
                  </choose>
                </select>
                """.formatted(falseGuards));
        Artifact statement = statement(run, "bounded");
        assertCoverage(statement, "INCOMPLETE", "variant_limit");
        assertThat(links(run, statement)).singleElement().satisfies(link -> {
            assertThat(link.targetId()).isEqualTo(table("FAST_PATH"));
            assertThat(link.confidence()).isEqualTo(Confidence.INFERRED);
            assertThat(analysis(link.fields())).containsEntry("applicability", "UNKNOWN");
            assertThat(link.evidence()).extracting(Evidence::sourcePath).containsExactly(MAPPER);
        });
        assertThat(run.artifacts()).extracting(Artifact::id).doesNotContain(table("SLOW_PATH"), table("DECOY"));
        assertThat(run.diagnostics()).singleElement().satisfies(d -> assertLimitDiagnostic(d, statement));
    }

    @Test
    void cumulativeUtf8BudgetRejectsAnOtherwiseIndividuallySmallShape() {
        String sql = "SELECT id FROM app.events WHERE note = '" + "é".repeat(30_000) + "'";
        String body = IntStream.range(0, 9)
                .mapToObj(i -> "<when test=\"mode%s\">%s</when>".formatted(i, sql))
                .collect(java.util.stream.Collectors.joining("\n"));
        String script = "<script><choose>" + body + "</choose></script>";
        int bytes = sql.getBytes(StandardCharsets.UTF_8).length;
        assertThat(bytes).isLessThan(64 * 1024);
        assertThat(bytes * 8).isLessThan(512 * 1024);
        assertThat(bytes * 9).isGreaterThan(512 * 1024);
        var declaration = new MyBatisAnalysis.Declaration(NS, "bounded", "select", "", NS, SCRIPT,
                MyBatisXmlInputs.script(script, SCRIPT), script, null, Map.of());
        var result = MyBatisShapeExpander.expand(declaration, "", List.of(), Map.of());
        assertThat(result.reasons()).containsExactly("variant_limit");
        assertThat(result.variants()).hasSize(8).allSatisfy(variant -> {
            assertThat(variant.sql()).isEqualTo(sql);
            assertThat(variant.unresolved()).isFalse();
            assertThat(variant.segments()).singleElement().satisfies(segment -> {
                assertThat(segment.start()).isZero();
                assertThat(segment.end()).isEqualTo(sql.length());
                assertThat(segment.origin()).isEqualTo(SCRIPT);
            });
        });
        assertThat(result.variants().getLast().conditions()).extracting(c -> c.get("outcome"))
                .containsExactly(false, false, false, false, false, false, false, true);
    }

    @Test
    void twelfthIncludeMayResolveButTheThirteenthStopsWithDepthEvidence() throws IOException {
        writeChain(12);
        var atLimit = MyBatisLineage.analyze(root, new ExtractionContext(null, null));
        Artifact complete = statement(atLimit, "find");
        assertCoverage(complete, "COMPLETE");
        assertThat(links(atLimit, complete)).singleElement().satisfies(link -> {
            assertThat(link.targetId()).isEqualTo(table("DEPTH_LEAF"));
            assertThat(link.evidence()).extracting(Evidence::sourcePath).containsExactly(MAPPER);
            var support = fields(((List<?>) analysis(link.fields()).get("support")).getFirst());
            assertThat(support.get("conditions")).asList().hasSize(12);
        });

        writeChain(13);
        var beyondLimit = MyBatisLineage.analyze(root, new ExtractionContext(null, null));
        Artifact incomplete = statement(beyondLimit, "find");
        assertCoverage(incomplete, "INCOMPLETE", "include_unresolved", "unknown_substitution");
        assertThat(links(beyondLimit, incomplete)).isEmpty();
        assertThat(beyondLimit.artifacts()).extracting(Artifact::id).doesNotContain(table("DEPTH_LEAF"));
        assertThat(analysis(incomplete.fields()).get("issues")).asList().singleElement().satisfies(issue ->
                assertThat(fields(issue)).containsEntry("detail", "depth_limit")
                        .containsEntry("path", MAPPER).doesNotContainKey("candidatePaths"));
    }

    @Test
    void ambiguousCrossFileFragmentReportsOnlyTheFirstEightCandidatePaths() throws IOException {
        var fixture = MyBatisMapperFixture.at(root);
        for (int i = 9; i >= 0; i--) {
            fixture.mapper("Fragment%02d.xml".formatted(i), "test.Duplicate",
                    "<sql id=\"part\">app.candidate_%02d</sql>".formatted(i));
        }
        var run = analyze("""
                <select id="find">
                  SELECT id FROM app.anchor a
                  JOIN <include refid="test.Duplicate.part"/> b ON a.id=b.id
                </select>
                """);
        Artifact statement = statement(run, "find");
        assertCoverage(statement, "INCOMPLETE", "include_unresolved", "unknown_substitution");
        assertThat(links(run, statement)).extracting(Link::targetId, Link::confidence)
                .containsExactly(tuple(table("ANCHOR"), Confidence.INFERRED));
        assertThat(analysis(statement.fields()).get("issues")).asList().singleElement().satisfies(issue -> {
            var actual = fields(issue);
            assertThat(actual).containsEntry("detail", "ambiguous").containsEntry("includeKey", "test.Duplicate.part")
                    .containsEntry("candidatePathsTruncated", true).containsEntry("path", MAPPER);
            var expectedPaths = IntStream.range(0, 8)
                    .mapToObj(i -> "src/main/resources/Fragment%02d.xml".formatted(i)).toList();
            assertThat(actual.get("candidatePaths")).asList().containsExactlyElementsOf(expectedPaths);
        });
        assertThat(run.artifacts()).filteredOn(artifact -> artifact.kind().equals("db.table"))
                .extracting(Artifact::id).containsExactly(table("ANCHOR"));
    }

    private void writeChain(int length) throws IOException {
        StringBuilder body = new StringBuilder("<select id=\"find\">SELECT id FROM <include refid=\"f0\"/></select>\n");
        for (int i = 0; i < length - 1; i++) {
            body.append("<sql id=\"f%s\"><include refid=\"f%s\"/></sql>\n".formatted(i, i + 1));
        }
        body.append("<sql id=\"f%s\">app.depth_leaf</sql>".formatted(length - 1));
        MyBatisMapperFixture.at(root).mapper("Bounds.xml", NS, body.toString());
    }

    private MyBatisLineage.Run analyze(String body) throws IOException {
        MyBatisMapperFixture.at(root).mapper("Bounds.xml", NS, body);
        return MyBatisLineage.analyze(root, new ExtractionContext(null, null));
    }

    private static void assertLimitDiagnostic(Diagnostic diagnostic, Artifact bounded) {
        assertThat(diagnostic.code()).isEqualTo("mybatis.dynamic_sql_unresolved");
        assertThat(diagnostic.sourceLocation()).isEqualTo(MAPPER);
        assertThat(diagnostic.affectedArtifactIds()).containsExactly(bounded.id());
        assertThat(diagnostic.details()).containsEntry("reason", "variant_limit").containsEntry("targetEmitted", true);
    }

    private static String table(String name) {
        return MyBatisSqlAnalysisTest.qualified("APP", name);
    }

    private static List<Link> links(MyBatisLineage.Run run, Artifact statement) {
        return run.directionalLinks().stream().filter(link -> link.sourceId().equals(statement.id())).toList();
    }

    private static Artifact statement(MyBatisLineage.Run run, String name) {
        String id = ArtifactIds.myBatisStatement(NS, name);
        return run.artifacts().stream().filter(artifact -> artifact.id().equals(id)).findFirst().orElseThrow();
    }

    private static void assertCoverage(Artifact statement, String coverage, String... reasons) {
        var fields = analysis(statement.fields());
        assertThat(fields).containsEntry("coverage", coverage);
        assertThat(fields.get("reasonCodes")).asList().containsExactlyInAnyOrder((Object[]) reasons);
    }

    private static Map<String, Object> analysis(Map<String, Object> fields) {
        return fields(fields.get(MyBatisAnalysis.FIELD));
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> fields(Object value) {
        return (Map<String, Object>) value;
    }
}
