package io.effective.retrieval.tests;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.api.model.ImpactResult;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import io.effective.retrieval.core.runtime.trace.TableTraceResult;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import io.effective.retrieval.plugin.mybatis.MyBatisRetrievalPlugin;
import io.effective.retrieval.plugin.sql.SqlSchemaRetrievalPlugin;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 247 — US5 / C10 (FR-013). End-to-end reverse reachability: after indexing a multi-statement
 * MyBatis fixture, {@code trace_boundary_flow {tableName:"account"}} (via
 * {@link RetrievalService#traceFromTable}) returns a resolved path (NOT {@code table.no_match}) whose
 * MyBatis section reaches the indexed statements, and {@code impact} on the minted {@code db.table}
 * node is non-empty.
 *
 * <p>The reverse {@code table.read_by}/{@code table.written_by} hops are derived by the sql-schema
 * reverse-link extractor over the MyBatis {@code reads}/{@code writes} links + the minted node, so the
 * sql-schema plugin is co-indexed. No new MyBatis production code is required for US5.
 */
class MyBatisBoundaryFlowRuntimeTest {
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

    private RetrievalService service() {
        return new RetrievalService(null, new LuceneArtifactSearch(), new GraphTraversalService(),
                new GraphSnapshotStore(), new IndexingManifestStore(), projectRoot);
    }

    @Test
    void traceFromTableResolvesPathThroughMyBatisSinkAndImpactIsNonEmpty() throws Exception {
        RuntimeEntrypointFixture.at(projectRoot).writeFile("src/main/resources/AccountMapper.xml",
                "<!DOCTYPE mapper PUBLIC \"-//mybatis.org//DTD Mapper 3.0//EN\""
                        + " \"http://mybatis.org/dtd/mybatis-3-mapper.dtd\">\n"
                        + "<mapper namespace=\"acme.AccountMapper\">\n"
                        + "  <insert id=\"create\">insert into account (id, name) values (#{id}, #{name})</insert>\n"
                        + "  <select id=\"find\">select id, name from account where id = #{id}</select>\n"
                        + "</mapper>\n");

        index();
        RetrievalService service = service();

        TableTraceResult result = service.traceFromTable("account", RetrievalControls.defaults(), null);

        // A resolved path: not table.no_match, and the MyBatis section reached the statements.
        assertThat(result.envelope().diagnostics()).extracting(Diagnostic::code)
                .doesNotContain("table.no_match", "table.ambiguous");
        assertThat(result.statementReadersWriters()).isNotEmpty();
        assertThat(result.statementReadersWriters()).extracting(row -> row.statement().artifactId())
                .anyMatch(id -> id.startsWith("mybatis.statement:acme.AccountMapper."));

        // impact on the minted node is non-empty (the statements that reference it).
        ImpactResult impact = service.impact(ACCOUNT_TABLE);
        assertThat(impact.impacted()).isNotEmpty();
    }
}
