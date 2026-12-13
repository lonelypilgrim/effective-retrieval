package io.effective.retrieval.tests;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import io.effective.retrieval.plugin.mybatis.MyBatisRetrievalPlugin;
import io.effective.retrieval.plugin.sql.SqlSchemaRetrievalPlugin;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 247 — US4 / C7 (FR-010, D3/H-3). A MyBatis mapper writing {@code account} and a
 * {@code CREATE TABLE account} DDL converge to ONE {@code db.table:account} node via the
 * coordinator's exact-id dedup. The merged evidence carries BOTH a {@code sql-schema} producer
 * entry AND a {@code mybatis} entry, and the MyBatis {@code writes} link still resolves to the
 * converged node.
 *
 * <p>Authority is asserted on merged evidence producers, NOT the scalar {@code tableProvenance}
 * survivor (D3). The fixture is intentionally SMALL (well under MERGED_EVIDENCE_CAP=8) so the
 * {@code sql-schema} evidence is never sorted past the cap (H-3).
 */
class MyBatisDdlConvergenceRuntimeTest {
    @TempDir
    Path projectRoot;

    private static final String ACCOUNT_TABLE =
            "db.table:catalog=@missing;schema=@missing;table=u:ACCOUNT";

    private void index() {
        new IndexingCoordinator(new LuceneArtifactSearch(), new GraphSnapshotStore(),
                new IndexingManifestStore(),
                List.of(new MyBatisRetrievalPlugin(), new SqlSchemaRetrievalPlugin()))
                .index(projectRoot);
    }

    private GraphSnapshot snapshot() {
        return new GraphSnapshotStore().load(IndexingCoordinator.graphSnapshotPath(projectRoot));
    }

    @Test
    void mybatisAndDdlConvergeToOneTableWithMergedEvidenceAndResolvingLink() throws Exception {
        RuntimeEntrypointFixture.at(projectRoot).writeFile("src/main/resources/AccountMapper.xml",
                "<!DOCTYPE mapper PUBLIC \"-//mybatis.org//DTD Mapper 3.0//EN\""
                        + " \"http://mybatis.org/dtd/mybatis-3-mapper.dtd\">\n"
                        + "<mapper namespace=\"acme.AccountMapper\">\n"
                        + "  <insert id=\"create\">insert into account (id) values (#{id})</insert>\n"
                        + "</mapper>\n");
        RuntimeEntrypointFixture.at(projectRoot).writeFile("db/schema.sql",
                "CREATE TABLE account (id INT);\n");

        index();
        GraphSnapshot snapshot = snapshot();

        // Exactly ONE db.table for the shared identity, carrying both producers' evidence.
        assertThat(snapshot.artifacts()).filteredOn(a -> "db.table".equals(a.kind())).singleElement()
                .satisfies(table -> {
                    assertThat(table.id()).isEqualTo(ACCOUNT_TABLE);
                    assertThat(table.evidence()).extracting(Evidence::producer)
                            .contains("sql-schema", "mybatis");
                });

        // The MyBatis writes link still resolves to the converged node.
        List<Link> writes = new java.util.ArrayList<>();
        snapshot.linksUnboundedScan().forEach(l -> {
            if (ACCOUNT_TABLE.equals(l.targetId()) && "writes".equals(l.type())) {
                writes.add(l);
            }
        });
        assertThat(writes).singleElement().satisfies(l ->
                assertThat(snapshot.artifact(l.targetId())).isPresent());
    }
}
