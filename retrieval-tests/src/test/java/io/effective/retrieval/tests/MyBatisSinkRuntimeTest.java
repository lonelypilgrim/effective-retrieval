package io.effective.retrieval.tests;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import io.effective.retrieval.plugin.mybatis.MyBatisRetrievalPlugin;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 247 US1 — cross-plugin runtime proof that a MyBatis-only project gains {@code db.table}
 * nodes plus {@code reads}/{@code writes} links that resolve (no dangling drop), driven end-to-end
 * through the {@link IndexingCoordinator}.
 */
class MyBatisSinkRuntimeTest {
    @TempDir
    Path projectRoot;

    private static final String ACCOUNT_TABLE =
            "db.table:catalog=@missing;schema=@missing;table=u:ACCOUNT";

    private void index() {
        new IndexingCoordinator(new LuceneArtifactSearch(), new GraphSnapshotStore(),
                new IndexingManifestStore(), List.of(new MyBatisRetrievalPlugin()))
                .index(projectRoot);
    }

    private GraphSnapshot snapshot() {
        return new GraphSnapshotStore().load(IndexingCoordinator.graphSnapshotPath(projectRoot));
    }

    @Test
    void literalMapperMintsTableNodeAndResolvingReadWriteLinks() throws Exception {
        RuntimeEntrypointFixture.at(projectRoot).writeFile("src/main/resources/AccountMapper.xml",
                "<!DOCTYPE mapper PUBLIC \"-//mybatis.org//DTD Mapper 3.0//EN\""
                        + " \"http://mybatis.org/dtd/mybatis-3-mapper.dtd\">\n"
                        + "<mapper namespace=\"acme.AccountMapper\">\n"
                        + "  <insert id=\"create\">insert into account (id, name)"
                        + " values (#{id}, #{name})</insert>\n"
                        + "  <select id=\"find\">select id, name from account where id = #{id}</select>\n"
                        + "</mapper>\n");

        index();
        GraphSnapshot snapshot = snapshot();

        // The db.table node exists.
        assertThat(snapshot.artifacts()).filteredOn(a -> "db.table".equals(a.kind())).singleElement()
                .satisfies(table -> {
                    assertThat(table.id()).isEqualTo(ACCOUNT_TABLE);
                    assertThat(table.fields()).containsEntry("tableProvenance", "mybatis.sql");
                });

        // The reads + writes links are present AND resolve to the present node (no dangling drop).
        List<Link> links = new java.util.ArrayList<>();
        snapshot.linksUnboundedScan().forEach(l -> {
            if (ACCOUNT_TABLE.equals(l.targetId())) {
                links.add(l);
            }
        });
        assertThat(links).extracting(Link::type).containsExactlyInAnyOrder("reads", "writes");
        assertThat(links).allSatisfy(l ->
                assertThat(snapshot.artifact(l.targetId())).isPresent());
    }
}
