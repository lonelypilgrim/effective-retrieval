package io.effective.retrieval.plugin.mybatis;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.structure.StructureSection;
import io.effective.retrieval.core.api.model.structure.StructureSectionItem;
import io.effective.retrieval.core.api.plugin.StructureContext;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 065 — one aggregate {@code mybatis.mapper} artifact per mapper file, plus its
 * structure view. Aggregation reuses the per-statement {@code sqlType}/{@code tables} metadata.
 */
class MyBatisMapperAggregationTest {

    private static final String MAPPER_KIND = "mybatis.mapper";
    private final MyBatisStructureProvider provider = new MyBatisStructureProvider();

    // ---- User Story 1: aggregated artifact + structure ----

    @Test
    void emitsOneMapperArtifactPerFileWithAggregatedFields(@TempDir Path project) throws IOException {
        MyBatisMapperFixture.at(project).mapper("FooMapper.xml", "com.acme.FooMapper", """
                  <select id="findA">SELECT * FROM A WHERE ID = #{id}</select>
                  <insert id="insertB">INSERT INTO B (ID) VALUES (#{id})</insert>
                  <update id="updateA">UPDATE A SET X = #{x}</update>
                """);

        Artifact mapper = onlyMapper(project);

        assertThat(mapper.id()).isEqualTo("mybatis.mapper:com.acme.FooMapper");
        assertThat(mapper.kind()).isEqualTo(MAPPER_KIND);
        assertThat(mapper.name()).isEqualTo("FooMapper");
        assertThat(mapper.qualifiedName()).isEqualTo("com.acme.FooMapper");
        assertThat(mapper.fields()).containsEntry("namespace", "com.acme.FooMapper")
                .containsEntry("statementCount", 3)
                .containsEntry("statements", List.of("findA", "insertB", "updateA"))
                .containsEntry("tables", List.of("A", "B"));
        assertThat(mapper.fields().get("sqlTypeCounts").toString())
                .isEqualTo("{INSERT=1, SELECT=1, UPDATE=1}");
        assertThat(mapper.evidence()).singleElement().satisfies(e -> {
            assertThat(e.producer()).isEqualTo("mybatis");
            assertThat(e.sourcePath()).isEqualTo("src/main/resources/FooMapper.xml");
            // The <mapper> element is on line 1; the first statement is on line 2. Asserting
            // exactly 1 proves the evidence points at the mapper element, not the first statement.
            assertThat(e.lineStart()).isEqualTo(1);
        });
    }

    @Test
    void mapperEvidenceLineTracksMapperElementNotFirstStatement(@TempDir Path project) throws IOException {
        // With the standard doctype the <mapper> element is on line 2 (line 1 is the DOCTYPE) and
        // the first statement is on line 3 — so a correct line must be exactly 2.
        MyBatisMapperFixture.at(project).mapperWithStandardDoctype("D.xml", "com.acme.D", """
                  <select id="findA">SELECT * FROM A</select>
                """);

        assertThat(onlyMapper(project).evidence()).singleElement()
                .satisfies(e -> assertThat(e.lineStart()).isEqualTo(2));
    }

    @Test
    void mapperArtifactHasNoRawSql(@TempDir Path project) throws IOException {
        MyBatisMapperFixture.at(project).mapper("SecretMapper.xml", "com.acme.SecretMapper", """
                  <select id="q">SELECT SUPER_SECRET_COLUMN FROM HIDDEN_TABLE</select>
                """);

        Artifact mapper = onlyMapper(project);

        assertThat(mapper.searchableText()).doesNotContain("SELECT").doesNotContain("SUPER_SECRET_COLUMN");
        assertThat(mapper.summary()).doesNotContain("SELECT");
        assertThat(mapper.fields().toString()).doesNotContain("SELECT SUPER_SECRET_COLUMN");
        assertThat(mapper.evidence().get(0).snippet()).doesNotContain("SELECT");
    }

    @Test
    void mapperStructureShowsStatementsAndTables(@TempDir Path project) throws IOException {
        MyBatisMapperFixture.at(project).mapper("FooMapper.xml", "com.acme.FooMapper", """
                  <select id="findA">SELECT * FROM A</select>
                  <insert id="insertB">INSERT INTO B (ID) VALUES (#{id})</insert>
                """);
        Artifact mapper = onlyMapper(project);

        List<StructureSection> sections = provider.sections(mapper, new StructureContext(mapper, 50));

        assertThat(sections).extracting(StructureSection::name)
                .containsExactly("mapper", "statements", "tables");
        assertThat(section(sections, "statements").items()).extracting(StructureSectionItem::label)
                .containsExactly("findA", "insertB");
        assertThat(section(sections, "statements").items()).extracting(StructureSectionItem::kind)
                .containsExactly("statement", "statement");
        assertThat(section(sections, "tables").items()).extracting(StructureSectionItem::label)
                .containsExactly("A", "B");
        assertThat(section(sections, "mapper").items()).extracting(StructureSectionItem::label)
                .contains("namespace", "statementCount", "INSERT", "SELECT");
    }

    // ---- User Story 2: accuracy, bounding, determinism, SQL-safety ----

    @Test
    void overlappingTablesAreDeduplicatedAndSorted(@TempDir Path project) throws IOException {
        MyBatisMapperFixture.at(project).mapper("M.xml", "com.acme.M", """
                  <select id="s1">SELECT * FROM B, A</select>
                  <select id="s2">SELECT * FROM A</select>
                  <select id="s3">SELECT * FROM C, A</select>
                """);

        assertThat(onlyMapper(project).fields()).containsEntry("tables", List.of("A", "B", "C"));
    }

    @Test
    void statementsSectionIsTruncatedToCap(@TempDir Path project) throws IOException {
        StringBuilder body = new StringBuilder();
        for (int i = 0; i < 5; i++) {
            body.append("<select id=\"s").append(i).append("\">SELECT * FROM T").append(i).append("</select>\n");
        }
        MyBatisMapperFixture.at(project).mapper("Big.xml", "com.acme.Big", body.toString());
        Artifact mapper = onlyMapper(project);

        List<StructureSection> sections = provider.sections(mapper, new StructureContext(mapper, 3));

        assertThat(section(sections, "statements").items()).hasSize(3);
    }

    @Test
    void emptyMapperEmitsZeroCountAggregate(@TempDir Path project) throws IOException {
        MyBatisMapperFixture.at(project).mapper("Empty.xml", "com.acme.Empty", "  <!-- no statements -->\n");

        Artifact mapper = onlyMapper(project);

        assertThat(mapper.fields()).containsEntry("statementCount", 0)
                .containsEntry("statements", List.of())
                .containsEntry("tables", List.of());
    }

    @Test
    void aggregationIsDeterministicAcrossRuns(@TempDir Path project) throws IOException {
        MyBatisMapperFixture.at(project).mapper("M.xml", "com.acme.M", """
                  <select id="s1">SELECT * FROM B, A</select>
                  <insert id="s2">INSERT INTO C (ID) VALUES (#{id})</insert>
                """);

        Artifact first = onlyMapper(project);
        Artifact second = onlyMapper(project);

        assertThat(second.id()).isEqualTo(first.id());
        assertThat(second.fields().get("tables")).isEqualTo(first.fields().get("tables"));
        assertThat(second.fields().get("statements")).isEqualTo(first.fields().get("statements"));
        assertThat(second.fields().get("sqlTypeCounts").toString())
                .isEqualTo(first.fields().get("sqlTypeCounts").toString());
    }

    // ---- helpers ----

    private static Artifact onlyMapper(Path project) {
        List<Artifact> mappers = new MyBatisStatementExtractor().extract(project).stream()
                .filter(artifact -> MAPPER_KIND.equals(artifact.kind()))
                .toList();
        assertThat(mappers).hasSize(1);
        return mappers.get(0);
    }

    private static StructureSection section(List<StructureSection> sections, String name) {
        return sections.stream().filter(s -> s.name().equals(name)).findFirst().orElseThrow();
    }
}
