package io.effective.retrieval.distribution;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.LinkExtractionScope;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.ExtractionContext;
import io.effective.retrieval.core.api.plugin.LinkContext;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.ServiceLoader;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

class MyBatisDistributionRuntimeTest {
    @Test
    void distributionRuntimeDiscoversAndRunsMyBatisPlugin(@TempDir Path project) throws IOException {
        writeMapper(project, """
                <mapper namespace="OrderMapper">
                  <select id="selectOrder">
                    SELECT * FROM SALES.ORDERS WHERE ID = #{id}
                  </select>
                </mapper>
                """);
        RetrievalPlugin plugin = myBatisPlugin();
        ExtractionContext extractionContext = extractionContext(project);

        List<Artifact> artifacts = plugin.artifactExtractors().getFirst().extract(project, extractionContext);
        LinkContext linkContext = linkContext(project, artifacts);
        List<Link> links = plugin.linkExtractors().getFirst().extract(linkContext);

        assertThat(plugin.descriptor().id()).isEqualTo("mybatis");
        // Feature 247: the MyBatis plugin is now the persistence sink — the artifact phase also mints
        // the db.table node for the salvaged table (SALES.ORDERS) alongside the statement + mapper.
        assertThat(artifacts).extracting(Artifact::id)
                .containsExactly("mybatis.statement:OrderMapper.selectOrder", "mybatis.mapper:OrderMapper",
                        "db.table:catalog=@missing;schema=u:SALES;table=u:ORDERS");
        assertThat(links).singleElement().satisfies(link -> {
            assertThat(link.type()).isEqualTo("reads");
            assertThat(link.targetId()).isEqualTo("db.table:catalog=@missing;schema=u:SALES;table=u:ORDERS");
            assertThat(link.producer()).isEqualTo("mybatis");
        });
        assertThat(extractionContext.diagnostics()).isEmpty();
        assertThat(linkContext.diagnostics()).isEmpty();
    }

    private RetrievalPlugin myBatisPlugin() {
        return ServiceLoader.load(RetrievalPlugin.class)
                .stream()
                .map(ServiceLoader.Provider::get)
                .filter(plugin -> plugin.descriptor().id().equals("mybatis"))
                .findFirst()
                .orElseThrow(() -> new AssertionError("MyBatis plugin not found on distribution runtime classpath"));
    }

    private ExtractionContext extractionContext(Path project) {
        return new ExtractionContext(profile(project), query -> {
            throw new AssertionError("Artifact lookup was not expected");
        });
    }

    private LinkContext linkContext(Path project, List<Artifact> artifacts) {
        return new LinkContext(profile(project), query -> {
            throw new AssertionError("Artifact lookup was not expected");
        }, artifacts, LinkExtractionScope.PROJECT_WIDE);
    }

    private ProjectProfile profile(Path project) {
        return new ProjectProfile("test", project, List.of(), List.of(), Map.of(), List.of(), Map.of(), "test");
    }

    private void writeMapper(Path project, String xml) throws IOException {
        Path mapper = project.resolve("src/main/resources/mappers/OrderMapper.xml");
        Files.createDirectories(mapper.getParent());
        Files.writeString(mapper, xml);
    }
}
