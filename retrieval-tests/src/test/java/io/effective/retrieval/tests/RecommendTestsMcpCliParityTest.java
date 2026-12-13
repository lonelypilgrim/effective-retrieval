package io.effective.retrieval.tests;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.cli.RetrievalCliFacade;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.core.runtime.recommendtests.RecommendTestsResult;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import io.effective.retrieval.mcp.McpRetrievalFacade;
import io.effective.retrieval.mcp.tools.RecommendTestsTool;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.ServiceLoader;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 152 T041 (RC-003, SC-010) — MCP↔CLI parity: the MCP {@code recommend_tests} tool and the CLI
 * {@code recommend-tests} command return EQUIVALENT results for the same change-set over the same on-disk
 * index (both route the one shared {@link RetrievalService#recommendTests} service path).
 */
class RecommendTestsMcpCliParityTest {

    @TempDir
    Path projectRoot;

    @TempDir
    Path unindexedRoot;

    private void writeAndIndex() throws Exception {
        write("src/main/java/com/acme/Order.java",
                "package com.acme;\npublic class Order { public long id; }\n");
        write("src/main/java/com/acme/OrderDao.java",
                "package com.acme;\npublic class OrderDao { public void persist(Order o) { } }\n");
        write("src/main/java/com/acme/OrderServiceImpl.java",
                "package com.acme;\npublic class OrderServiceImpl {\n"
                        + "  private final OrderDao dao = new OrderDao();\n"
                        + "  public void save(Order o) { dao.persist(o); }\n}\n");
        write("src/test/java/com/acme/OrderServiceImplTest.java",
                "package com.acme;\nimport org.junit.jupiter.api.Test;\n"
                        + "class OrderServiceImplTest {\n"
                        + "  @Test void save() { new OrderServiceImpl().save(new Order()); }\n}\n");
        List<RetrievalPlugin> plugins = ServiceLoader.load(RetrievalPlugin.class).stream()
                .map(ServiceLoader.Provider::get).toList();
        new IndexingCoordinator(new LuceneArtifactSearch(), new GraphSnapshotStore(),
                new IndexingManifestStore(), plugins).index(projectRoot);
    }

    private static Map<String, Object> payload(RecommendTestsResult result) {
        return RecommendTestsTool.toPayload(result);
    }

    @Test
    void mcpAndCliReturnEquivalentResultsForACoveredMethod() throws Exception {
        writeAndIndex();
        RetrievalCliFacade cli = RetrievalCliFacade.withRuntimeFactory(RetrievalRuntimeFactory.localDefault());
        McpRetrievalFacade mcp = McpRetrievalFacade.withRuntimeFactory(RetrievalRuntimeFactory.localDefault());

        List<String> changeSet = List.of("java.method:com.acme.OrderServiceImpl#save(Order)");
        RecommendTestsResult cliResult = cli.recommendTests(changeSet, true, 50, projectRoot);
        RecommendTestsResult mcpResult = mcp.recommendTests(changeSet, true, 50, projectRoot);

        assertThat(mcpResult).isEqualTo(cliResult);
        assertThat(payload(mcpResult)).isEqualTo(payload(cliResult));
        assertThat(mcpResult.status()).isEqualTo(RecommendTestsResult.STATUS_OK);
        assertThat(mcpResult.caveat()).isNotBlank();
    }

    @Test
    void mcpAndCliAgreeOnGapsEmptyAndTooManyAndNotIndexed() throws Exception {
        writeAndIndex();
        RetrievalCliFacade cli = RetrievalCliFacade.withRuntimeFactory(RetrievalRuntimeFactory.localDefault());
        McpRetrievalFacade mcp = McpRetrievalFacade.withRuntimeFactory(RetrievalRuntimeFactory.localDefault());

        // unknown id → ok with a per-artifact gap on BOTH.
        List<String> unknown = List.of("java.method:com.acme.Absent#ghost()");
        RecommendTestsResult cliGap = cli.recommendTests(unknown, true, 50, projectRoot);
        RecommendTestsResult mcpGap = mcp.recommendTests(unknown, true, 50, projectRoot);
        assertThat(mcpGap).isEqualTo(cliGap);
        assertThat(cliGap.ok()).isTrue();
        assertThat(cliGap.coverageGaps()).extracting(g -> g.reason()).containsExactly("not-indexed");

        // empty change-set → validation error on BOTH.
        RecommendTestsResult cliEmpty = cli.recommendTests(List.of(), true, 50, projectRoot);
        RecommendTestsResult mcpEmpty = mcp.recommendTests(List.of(), true, 50, projectRoot);
        assertThat(mcpEmpty).isEqualTo(cliEmpty);
        assertThat(cliEmpty.status()).isEqualTo(RecommendTestsResult.STATUS_EMPTY_ARTIFACT_IDS);

        // >50 ids → too-many on BOTH.
        List<String> tooMany = new java.util.ArrayList<>();
        for (int i = 0; i < 51; i++) {
            tooMany.add("java.method:com.acme.C#m" + i + "()");
        }
        RecommendTestsResult cliMany = cli.recommendTests(tooMany, true, 50, projectRoot);
        RecommendTestsResult mcpMany = mcp.recommendTests(tooMany, true, 50, projectRoot);
        assertThat(mcpMany).isEqualTo(cliMany);
        assertThat(cliMany.status()).isEqualTo(RecommendTestsResult.STATUS_TOO_MANY_ARTIFACTS);

        // unresolvable project (an existing dir with NO index) → recommend_tests.not_indexed on BOTH (the C-2
        // ONLY-wholesale-reject path: distinct from the per-artifact not-indexed gap above on a resolvable index).
        List<String> covered = List.of("java.method:com.acme.OrderServiceImpl#save(Order)");
        RecommendTestsResult cliNotIndexed = cli.recommendTests(covered, true, 50, unindexedRoot);
        RecommendTestsResult mcpNotIndexed = mcp.recommendTests(covered, true, 50, unindexedRoot);
        assertThat(mcpNotIndexed).isEqualTo(cliNotIndexed);
        assertThat(cliNotIndexed.status()).isEqualTo(RecommendTestsResult.STATUS_NOT_INDEXED);
        assertThat(cliNotIndexed.ok()).isFalse();
        assertThat(cliNotIndexed.coverageGaps()).isEmpty();
        assertThat(cliNotIndexed.recoveryHint()).isEqualTo(RecommendTestsResult.NOT_INDEXED_HINT);
    }

    private void write(String relative, String content) throws Exception {
        Path file = projectRoot.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }
}
