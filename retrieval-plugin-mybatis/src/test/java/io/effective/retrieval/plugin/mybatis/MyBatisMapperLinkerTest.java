package io.effective.retrieval.plugin.mybatis;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.Link;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class MyBatisMapperLinkerTest {
    @Test
    void extractsStatementsAndLinksTableReads() {
        Path project = projectPath("samples/sample-enterprise-app");
        MyBatisStatementExtractor extractor = new MyBatisStatementExtractor();
        List<Artifact> statements = extractor.extract(project);
        MyBatisTableLinkExtractor linker = new MyBatisTableLinkExtractor();
        List<Link> links = linker.extract(statements);

        assertThat(statements).extracting(Artifact::id)
                .contains("mybatis.statement:com.example.orders.OrderMapper.selectOrder");
        assertThat(links).extracting(Link::targetId)
                .contains("db.table:catalog=@missing;schema=@missing;table=u:ORDERS");
        assertThat(links).extracting(Link::type).contains("reads");
        assertThat(linker.diagnostics(statements)).extracting("code").contains("mybatis.dynamic_sql_unresolved");
    }

    @Test
    void extractsSchemaQualifiedReadsAndWrites() {
        Artifact statement = new Artifact("mybatis.statement:OrderMapper.updateOrder", "mybatis.statement", "root",
                "updateOrder", "OrderMapper.updateOrder", "Update order",
                "UPDATE SALES.ORDERS SET STATUS = 'CLOSED'", "src/main/resources/OrderMapper.xml",
                Map.of("sql", "UPDATE SALES.ORDERS SET STATUS = 'CLOSED'"), "mybatis", "artifacts-1",
                List.of(new Evidence("mybatis", "src/main/resources/OrderMapper.xml", 1, 1,
                        "UPDATE SALES.ORDERS", "Mapper statement", Confidence.EXACT)));

        List<Link> links = new MyBatisTableLinkExtractor().extract(List.of(statement));

        assertThat(links).singleElement().satisfies(link -> {
            assertThat(link.type()).isEqualTo("writes");
            assertThat(link.targetId()).isEqualTo("db.table:catalog=@missing;schema=u:SALES;table=u:ORDERS");
            assertThat(link.fields()).containsEntry("legacyId", "db.table:ORDERS")
                    .containsEntry("schemaOriginal", "SALES")
                    .containsEntry("qualifierSource", "mybatis.sql");
        });
    }

    private Path projectPath(String relativePath) {
        Path fromRoot = Path.of(relativePath);
        if (java.nio.file.Files.exists(fromRoot)) {
            return fromRoot;
        }
        return Path.of("..").resolve(relativePath).normalize();
    }
}
