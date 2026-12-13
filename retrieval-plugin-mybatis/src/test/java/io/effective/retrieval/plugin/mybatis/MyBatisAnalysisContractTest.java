package io.effective.retrieval.plugin.mybatis;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.ExtractionContext;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

class MyBatisAnalysisContractTest {
    @TempDir
    Path root;

    @Test
    void standaloneProjectionKeepsBothEvidenceBandsAndThePrimaryConfidence() throws Exception {
        var indexed = MyBatisSqlAnalysisTest.index(root, "select", """
                <choose>
                  <when test="postgres">SELECT id FROM sales.orders</when>
                  <otherwise>SELECT id FROM sales.orders WHERE details IS JSON OBJECT</otherwise>
                </choose>
                """);

        var restored = MyBatisTableLinkExtractor.projectAnalyzed(List.of(indexed.statement()));

        assertThat(restored).singleElement().satisfies(link -> {
            var original = indexed.links().getFirst();
            assertThat(link.id()).isEqualTo(original.id());
            assertThat(link.targetId()).isEqualTo(MyBatisSqlAnalysisTest.qualified("SALES", "ORDERS"));
            assertThat(link.type()).isEqualTo("reads");
            assertThat(link.confidence()).isEqualTo(Confidence.INFERRED);
            assertThat(link.evidence()).isEqualTo(original.evidence());
            assertThat(link.evidence()).extracting(evidence -> evidence.sourcePath(), evidence -> evidence.confidence())
                    .containsExactly(tuple(MyBatisSqlAnalysisTest.MAPPER_PATH, Confidence.INFERRED),
                            tuple(MyBatisSqlAnalysisTest.MAPPER_PATH, Confidence.HEURISTIC));
            assertThat(link.fields().get(MyBatisAnalysis.FIELD)).isEqualTo(original.fields().get(MyBatisAnalysis.FIELD));
        });
    }

    @Test
    void unknownDatabaseSelectionNamesBothExplicitCasesAndTheDefaultExclusions() throws Exception {
        List<Link> links = databaseCases(Map.of());

        assertThat(links).extracting(Link::targetId).containsExactlyInAnyOrder(
                MyBatisSqlAnalysisTest.unqualified("DEFAULT_TABLE"),
                MyBatisSqlAnalysisTest.unqualified("BLUE_TABLE"),
                MyBatisSqlAnalysisTest.unqualified("GREEN_TABLE"));
        assertThat(links).allSatisfy(link ->
                assertThat(((Map<?, ?>) link.fields().get(MyBatisAnalysis.FIELD)).get("applicability"))
                        .isEqualTo("CONDITIONAL"));
        assertThat(databaseCondition(links, "DEFAULT_TABLE")).isEqualTo(Map.of("kind", "database",
                "ordinal", 0, "matched", false, "excludedSelectors", List.of("dbA", "dbB")));
        assertThat(databaseCondition(links, "BLUE_TABLE")).isEqualTo(Map.of("kind", "database",
                "ordinal", 1, "matched", true, "selector", "dbA"));
        assertThat(databaseCondition(links, "GREEN_TABLE")).isEqualTo(Map.of("kind", "database",
                "ordinal", 2, "matched", true, "selector", "dbB"));
    }

    @Test
    void profileOnlyDatabaseSelectorDoesNotLeakThroughDefaultConditions() throws Exception {
        String profileOnly = "operator_private_database";
        List<Link> links = databaseCases(Map.of("mybatis", Map.of("databaseId", profileOnly)));

        assertThat(links).extracting(Link::targetId)
                .containsExactly(MyBatisSqlAnalysisTest.unqualified("DEFAULT_TABLE"));
        assertThat(databaseCondition(links, "DEFAULT_TABLE")).isEqualTo(Map.of("kind", "database",
                "ordinal", 0, "matched", false, "excludedSelectors", List.of("dbA", "dbB")));
        assertThat(links.toString()).doesNotContain(profileOnly);
    }

    private List<Link> databaseCases(Map<String, Object> settings) throws Exception {
        MyBatisMapperFixture.at(root).mapper("mappers/Database.xml", "demo.DatabaseMapper", """
                <select id="find">SELECT * FROM default_table</select>
                <select id="find" databaseId="dbA">SELECT * FROM blue_table</select>
                <select id="find" databaseId="dbB">SELECT * FROM green_table</select>
                """);
        var profile = new ProjectProfile("test", root, List.of(), List.of(), settings, List.of(), Map.of(), "test");
        var context = new ExtractionContext(profile, query -> { throw new AssertionError("No lookup expected"); });
        new MyBatisRetrievalPlugin().artifactExtractors().getFirst().extract(root, context);
        MyBatisLineage.Run result = context.parseRunState().get(MyBatisAnalysis.RUN_SLOT);
        return result.directionalLinks();
    }

    private static Object databaseCondition(List<Link> links, String table) {
        Link link = links.stream().filter(candidate ->
                candidate.targetId().equals(MyBatisSqlAnalysisTest.unqualified(table))).findFirst().orElseThrow();
        var dependency = (Map<?, ?>) link.fields().get(MyBatisAnalysis.FIELD);
        var support = (Map<?, ?>) ((List<?>) dependency.get("support")).getFirst();
        return ((List<?>) support.get("conditions")).getFirst();
    }

    @ParameterizedTest
    @MethodSource("badDependencyFields")
    void malformedAnalyzedFieldsDoNotInventAnEdge(String field, Object value) throws Exception {
        var indexed = MyBatisSqlAnalysisTest.index(root, "select", "SELECT * FROM sales.orders");
        var analysis = new LinkedHashMap<>(indexed.analysis());
        var dependencies = (List<?>) analysis.get("dependencies");
        Map<Object, Object> mutated = new LinkedHashMap<>((Map<?, ?>) dependencies.getFirst());
        mutated.put(field, value);
        analysis.put("dependencies", List.of(mutated));
        var fields = new LinkedHashMap<>(indexed.statement().fields());
        fields.put(MyBatisAnalysis.FIELD, analysis);

        List<Link> links = MyBatisTableLinkExtractor.projectAnalyzed(List.of(withFields(indexed.statement(), fields)));

        assertThat(links).isEmpty();
        assertThat(MyBatisTableLinkExtractor.projectAnalyzed(List.of(indexed.statement())))
                .extracting(Link::targetId).containsExactly(MyBatisSqlAnalysisTest.qualified("SALES", "ORDERS"));
    }

    private static Stream<Arguments> badDependencyFields() {
        return Stream.of(
                Arguments.of("targetId", "db.table:orders"),
                Arguments.of("targetId", 4),
                Arguments.of("direction", "uses"),
                Arguments.of("direction", true),
                Arguments.of("confidence", "UNDECLARED"),
                Arguments.of("confidence", 0.85),
                Arguments.of("support", "missing"),
                Arguments.of("support", List.of()),
                Arguments.of("support", List.of(Map.of("evidence", Map.of("path", "Mapper.xml")))),
                Arguments.of("support", List.of(Map.of("evidence",
                        Map.of("path", "Mapper.xml", "lineStart", 2, "lineEnd", 3, "precision", "UNKNOWN"),
                        "confidence", "HEURISTIC"))));
    }

    @Test
    void absentAndUnrelatedFieldsCannotTriggerLegacySqlRecoveryInStandaloneProjection() throws Exception {
        var indexed = MyBatisSqlAnalysisTest.index(root, "select", "SELECT * FROM sales.orders");
        var artifacts = new ArrayList<Artifact>();
        artifacts.add(withFields(indexed.statement(), Map.of("sql", "SELECT * FROM fake_table")));
        artifacts.add(withFields(indexed.statement(), Map.of(MyBatisAnalysis.FIELD, Map.of("dependencies", true))));
        artifacts.add(withFields(indexed.statement(), Map.of(MyBatisAnalysis.FIELD,
                Map.of("dependencies", List.of("invalid")))));

        assertThat(MyBatisTableLinkExtractor.projectAnalyzed(artifacts)).isEmpty();
    }

    private static Artifact withFields(Artifact source, Map<String, Object> fields) {
        return new Artifact(source.id(), source.kind(), source.module(), source.name(), source.qualifiedName(),
                source.summary(), source.searchableText(), source.sourceLocation(), fields, source.producer(),
                source.generationId(), source.evidence());
    }
}
