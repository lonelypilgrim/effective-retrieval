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
import io.effective.retrieval.plugin.properties.PropertiesRetrievalPlugin;
import io.effective.retrieval.plugin.sql.SqlSchemaRetrievalPlugin;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 288 (T007, AC-012) — the 247 US4 convergence analog. A {@code config.property} whose value
 * is {@code SELECT ... FROM ACCOUNT} and a {@code CREATE TABLE account} DDL converge to ONE
 * {@code db.table:account} node via the coordinator's exact-id dedup. Merged evidence retains BOTH a
 * {@code sql-schema} entry (schema-backed status preserved) AND a {@code sqlconfig} entry, and the
 * config-SQL {@code reads} link still resolves to the converged node (not orphaned by the merge).
 *
 * <p>The fixture is intentionally SMALL (well under {@code MERGED_EVIDENCE_CAP}=8) so the
 * {@code sql-schema} evidence is never sorted past the cap.
 */
class SqlConfigTableConvergenceTest {
    @TempDir
    Path projectRoot;

    private static final String ACCOUNT_TABLE =
            "db.table:catalog=@missing;schema=@missing;table=u:ACCOUNT";

    private void index() {
        new IndexingCoordinator(new LuceneArtifactSearch(), new GraphSnapshotStore(),
                new IndexingManifestStore(),
                List.of(new PropertiesRetrievalPlugin(), new SqlSchemaRetrievalPlugin()))
                .index(projectRoot);
    }

    private GraphSnapshot snapshot() {
        return new GraphSnapshotStore().load(IndexingCoordinator.graphSnapshotPath(projectRoot));
    }

    @Test
    void configSqlAndDdlConvergeToOneTableWithMergedEvidenceAndResolvingLink() throws Exception {
        RuntimeEntrypointFixture.at(projectRoot).writeFile("src/main/resources/opencms.properties",
                "db.query.account=SELECT id FROM ACCOUNT\n");
        RuntimeEntrypointFixture.at(projectRoot).writeFile("db/schema.sql",
                "CREATE TABLE ACCOUNT (id INT);\n");

        index();
        GraphSnapshot snapshot = snapshot();

        // Exactly ONE db.table for the shared identity, carrying both producers' evidence.
        assertThat(snapshot.artifacts()).filteredOn(a -> "db.table".equals(a.kind())).singleElement()
                .satisfies(table -> {
                    assertThat(table.id()).isEqualTo(ACCOUNT_TABLE);
                    assertThat(table.evidence()).extracting(Evidence::producer)
                            .contains("sql-schema", "sqlconfig");
                });

        // The config-SQL reads link still resolves to the converged node (not orphaned by the merge).
        List<Link> reads = new java.util.ArrayList<>();
        snapshot.linksUnboundedScan().forEach(l -> {
            if (ACCOUNT_TABLE.equals(l.targetId()) && "reads".equals(l.type())
                    && "sqlconfig".equals(l.producer())) {
                reads.add(l);
            }
        });
        assertThat(reads).singleElement().satisfies(l ->
                assertThat(snapshot.artifact(l.targetId())).isPresent());
    }

    @Test
    void configSqlAndMyBatisConvergeToOneTableProvingThe5thProducerJoinsAnyExistingProducer() throws Exception {
        // 288 is the 5th db.table producer (after sql-schema/mybatis/ofbiz/jpa); this converges it with
        // a DIFFERENT existing producer (mybatis) than the sql-schema case above, so the exact-id dedup
        // is proven pairwise, not just against the one producer the primary test happens to exercise.
        RuntimeEntrypointFixture.at(projectRoot).writeFile("src/main/resources/opencms.properties",
                "db.audit.account=INSERT INTO ACCOUNT (id) VALUES (1)\n");
        RuntimeEntrypointFixture.at(projectRoot).writeFile("src/main/resources/AccountMapper.xml",
                "<!DOCTYPE mapper PUBLIC \"-//mybatis.org//DTD Mapper 3.0//EN\""
                        + " \"http://mybatis.org/dtd/mybatis-3-mapper.dtd\">\n"
                        + "<mapper namespace=\"acme.AccountMapper\">\n"
                        + "  <insert id=\"create\">insert into account (id) values (#{id})</insert>\n"
                        + "</mapper>\n");

        new IndexingCoordinator(new LuceneArtifactSearch(), new GraphSnapshotStore(),
                new IndexingManifestStore(),
                List.of(new PropertiesRetrievalPlugin(), new MyBatisRetrievalPlugin()))
                .index(projectRoot);
        GraphSnapshot snapshot = snapshot();

        assertThat(snapshot.artifacts()).filteredOn(a -> "db.table".equals(a.kind())).singleElement()
                .satisfies(table -> {
                    assertThat(table.id()).isEqualTo(ACCOUNT_TABLE);
                    assertThat(table.evidence()).extracting(Evidence::producer)
                            .contains("mybatis", "sqlconfig");
                });
        // BOTH producers' writes links resolve to the SAME converged node (neither orphaned).
        List<Link> writes = new java.util.ArrayList<>();
        snapshot.linksUnboundedScan().forEach(l -> {
            if (ACCOUNT_TABLE.equals(l.targetId()) && "writes".equals(l.type())) {
                writes.add(l);
            }
        });
        assertThat(writes).extracting(Link::producer).containsExactlyInAnyOrder("mybatis", "sqlconfig");
    }
}
