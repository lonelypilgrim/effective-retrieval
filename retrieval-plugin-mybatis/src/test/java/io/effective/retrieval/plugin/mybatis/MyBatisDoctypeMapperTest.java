package io.effective.retrieval.plugin.mybatis;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

class MyBatisDoctypeMapperTest {
    @Test
    void extractsStandardDoctypeMapperStatementWithExactEvidence(@TempDir Path project) throws Exception {
        Path mapper = MyBatisMapperFixture.at(project).mapperWithStandardDoctype(
                "mappers/SampleMapper.xml",
                "sample.SampleMapper",
                """
                  <select id="findOrder">
                    SELECT ID, STATUS FROM ORDERS WHERE ID = #{id}
                  </select>
                """);

        List<Artifact> statements = new MyBatisStatementExtractor().extract(project).stream()
                .filter(artifact -> "mybatis.statement".equals(artifact.kind())).toList();

        assertThat(statements).singleElement().satisfies(statement -> {
            assertThat(statement.id()).isEqualTo("mybatis.statement:sample.SampleMapper.findOrder");
            assertThat(statement.kind()).isEqualTo("mybatis.statement");
            assertThat(statement.sourceLocation()).isEqualTo("src/main/resources/mappers/SampleMapper.xml");
            assertThat(statement.producer()).isEqualTo("mybatis");
            assertThat(statement.fields())
                    .containsEntry("statementKind", "select")
                    .containsEntry("namespace", "sample.SampleMapper")
                    .containsEntry("statementId", "findOrder")
                    .containsEntry("sql", "SELECT ID, STATUS FROM ORDERS WHERE ID = #{id}");
            assertThat(statement.evidence()).singleElement().satisfies(evidence -> {
                assertThat(evidence.producer()).isEqualTo("mybatis");
                assertThat(evidence.sourcePath()).isEqualTo(project.relativize(mapper).toString());
                assertThat(evidence.lineStart()).isEqualTo(3);
                assertThat(evidence.lineEnd()).isEqualTo(5);
                assertThat(evidence.confidence()).isEqualTo(Confidence.EXACT);
                assertThat(evidence.snippet()).contains("SELECT ID, STATUS FROM ORDERS");
            });
        });
        assertThat(new MyBatisStatementExtractor().diagnostics(project)).isEmpty();
    }

    @Test
    void acceptsStandardDoctypeWithHarmlessWhitespace(@TempDir Path project) throws Exception {
        MyBatisMapperFixture.at(project).rawMapper("mappers/FormattedMapper.xml", """
                <!DOCTYPE mapper
                  PUBLIC "-//mybatis.org//DTD Mapper 3.0//EN"
                  "http://mybatis.org/dtd/mybatis-3-mapper.dtd">
                <mapper namespace="sample.FormattedMapper">
                  <select id="findFormatted">
                    SELECT ID FROM FORMATTED_ORDERS
                  </select>
                </mapper>
                """);

        List<Artifact> statements = new MyBatisStatementExtractor().extract(project).stream()
                .filter(artifact -> "mybatis.statement".equals(artifact.kind())).toList();

        assertThat(statements).singleElement().satisfies(statement -> {
            assertThat(statement.id()).isEqualTo("mybatis.statement:sample.FormattedMapper.findFormatted");
            assertThat(statement.fields())
                    .containsEntry("namespace", "sample.FormattedMapper")
                    .containsEntry("statementId", "findFormatted")
                    .containsEntry("sql", "SELECT ID FROM FORMATTED_ORDERS");
            assertThat(statement.evidence()).singleElement().satisfies(evidence -> {
                assertThat(evidence.sourcePath()).isEqualTo("src/main/resources/mappers/FormattedMapper.xml");
                assertThat(evidence.lineStart()).isEqualTo(5);
                assertThat(evidence.lineEnd()).isEqualTo(7);
            });
        });
        assertThat(new MyBatisStatementExtractor().diagnostics(project)).isEmpty();
    }
}
