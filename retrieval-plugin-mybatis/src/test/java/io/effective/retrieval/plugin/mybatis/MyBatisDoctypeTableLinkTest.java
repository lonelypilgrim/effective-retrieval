package io.effective.retrieval.plugin.mybatis;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Link;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

class MyBatisDoctypeTableLinkTest {
    @Test
    void standardDoctypeMapperProducesReadAndWriteTableLinks(@TempDir Path project) throws Exception {
        MyBatisMapperFixture.at(project).mapperWithStandardDoctype(
                "mappers/SampleMapper.xml",
                "sample.SampleMapper",
                """
                  <select id="findOrder">
                    SELECT ID FROM SALES.ORDERS WHERE ID = #{id}
                  </select>
                  <update id="markOrder">
                    UPDATE SALES.ORDERS SET STATUS = #{status} WHERE ID = #{id}
                  </update>
                """);
        List<Artifact> statements = new MyBatisStatementExtractor().extract(project);

        List<Link> links = new MyBatisTableLinkExtractor().extract(statements);

        assertThat(statements).extracting(Artifact::id).containsExactly(
                "mybatis.statement:sample.SampleMapper.findOrder",
                "mybatis.statement:sample.SampleMapper.markOrder",
                "mybatis.mapper:sample.SampleMapper");
        assertThat(links).extracting(Link::id).containsExactly(
                "mybatis.statement:sample.SampleMapper.findOrder:reads:"
                        + "db.table:catalog=@missing;schema=u:SALES;table=u:ORDERS",
                "mybatis.statement:sample.SampleMapper.markOrder:writes:"
                        + "db.table:catalog=@missing;schema=u:SALES;table=u:ORDERS");
        assertThat(links).extracting(link -> link.sourceId() + ":" + link.type() + ":" + link.targetId())
                .containsExactlyElementsOf(links.stream().map(Link::id).toList());
        assertThat(links.get(0).producer()).isEqualTo("mybatis");
        assertThat(links.get(0).confidence()).isEqualTo(Confidence.INFERRED);
        assertThat(links.get(0).evidence()).singleElement().satisfies(evidence -> {
            assertThat(evidence.sourcePath()).isEqualTo("src/main/resources/mappers/SampleMapper.xml");
            assertThat(evidence.lineStart()).isEqualTo(3);
            assertThat(evidence.lineEnd()).isEqualTo(5);
            assertThat(evidence.snippet()).isEqualTo("FROM SALES.ORDERS");
            assertThat(evidence.confidence()).isEqualTo(Confidence.INFERRED);
        });
        assertThat(links.get(1).producer()).isEqualTo("mybatis");
        assertThat(links.get(1).confidence()).isEqualTo(Confidence.INFERRED);
        assertThat(links.get(1).evidence()).singleElement().satisfies(evidence -> {
            assertThat(evidence.sourcePath()).isEqualTo("src/main/resources/mappers/SampleMapper.xml");
            assertThat(evidence.lineStart()).isEqualTo(6);
            assertThat(evidence.lineEnd()).isEqualTo(8);
            assertThat(evidence.snippet()).isEqualTo("UPDATE SALES.ORDERS");
            assertThat(evidence.confidence()).isEqualTo(Confidence.INFERRED);
        });
        assertThat(new MyBatisTableLinkExtractor().diagnostics(statements)).isEmpty();
    }
}
