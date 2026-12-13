package io.effective.retrieval.tests;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import io.effective.retrieval.plugin.mybatis.MyBatisRetrievalPlugin;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** A verified INSERT shape keeps its write when an optional shape needs guarded recovery. */
class MyBatisDynamicXmlStampRuntimeTest {
    @TempDir
    Path projectRoot;

    private static final String ACCOUNT_TABLE =
            "db.table:catalog=@missing;schema=@missing;table=u:ACCOUNT";

    private IndexingManifest index() {
        return new IndexingCoordinator(new LuceneArtifactSearch(), new GraphSnapshotStore(),
                new IndexingManifestStore(), List.of(new MyBatisRetrievalPlugin()))
                .index(projectRoot);
    }

    private GraphSnapshot snapshot() {
        return new GraphSnapshotStore().load(IndexingCoordinator.graphSnapshotPath(projectRoot));
    }

    @Test
    void invalidOptionalInsertShapeKeepsItsVerifiedSiblingWrite() throws Exception {
        RuntimeEntrypointFixture.at(projectRoot).writeFile("src/main/resources/AccountMapper.xml",
                "<!DOCTYPE mapper PUBLIC \"-//mybatis.org//DTD Mapper 3.0//EN\""
                        + " \"http://mybatis.org/dtd/mybatis-3-mapper.dtd\">\n"
                        + "<mapper namespace=\"acme.AccountMapper\">\n"
                        + "  <insert id=\"create\">\n"
                        + "    insert into account (id, name) values (#{id}, #{name})\n"
                        + "    <if test=\"audited != null\"> , audit_id = #{audited}</if>\n"
                        + "  </insert>\n"
                        + "</mapper>\n");

        IndexingManifest manifest = index();
        GraphSnapshot snapshot = snapshot();

        assertThat(snapshot.artifacts()).filteredOn(a -> "db.table".equals(a.kind())).singleElement()
                .satisfies(table -> assertThat(table.id()).isEqualTo(ACCOUNT_TABLE));

        // The writes link materialized and resolves to the present node (no dangling drop).
        List<Link> links = new ArrayList<>();
        snapshot.linksUnboundedScan().forEach(l -> {
            if (ACCOUNT_TABLE.equals(l.targetId())) {
                links.add(l);
            }
        });
        assertThat(links).singleElement().satisfies(l -> {
            assertThat(l.type()).isEqualTo("writes");
            assertThat(l.confidence()).isEqualTo(io.effective.retrieval.core.api.model.Confidence.INFERRED);
            assertThat(snapshot.artifact(l.targetId())).isPresent();
        });

        assertThat(manifest.diagnostics()).extracting(Diagnostic::code)
                .contains("mybatis.dynamic_sql_unresolved", "mybatis.sql_fallback");
    }
}
