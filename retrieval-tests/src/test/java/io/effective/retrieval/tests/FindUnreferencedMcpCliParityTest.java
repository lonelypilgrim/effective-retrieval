package io.effective.retrieval.tests;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.cli.RetrievalCliFacade;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.core.runtime.unreferenced.FindUnreferencedRequest;
import io.effective.retrieval.core.runtime.unreferenced.FindUnreferencedResult;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import io.effective.retrieval.mcp.McpRetrievalFacade;
import io.effective.retrieval.mcp.tools.FindUnreferencedTool;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.ServiceLoader;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 191 (FR-001/FR-023, RC-003) — MCP↔CLI parity: the MCP {@code find_unreferenced} tool and
 * the CLI {@code find-unreferenced} command return EQUAL results AND equal serialized payloads for
 * identical arguments over the same on-disk index (both route the one shared
 * {@code RetrievalService.findUnreferenced} path and the one {@code FindUnreferencedTool.toPayload}
 * mapping). Includes a REAL-corpus round-trip (149 lesson: gate read-path features on a real served
 * artifact, not in-memory stand-ins).
 */
class FindUnreferencedMcpCliParityTest {

    @TempDir
    Path projectRoot;

    private void writeAndIndex() throws Exception {
        write("src/main/java/com/acme/Order.java",
                "package com.acme;\npublic class Order { public long id; }\n");
        write("src/main/java/com/acme/OrderDao.java",
                "package com.acme;\npublic class OrderDao { public void persist(Order o) { } }\n");
        write("src/main/java/com/acme/OrderServiceImpl.java",
                "package com.acme;\npublic class OrderServiceImpl {\n"
                        + "  private final OrderDao dao = new OrderDao();\n"
                        + "  public void save(Order o) { dao.persist(o); }\n"
                        + "  public void neverCalled() { }\n}\n");
        write("src/test/java/com/acme/OrderServiceImplTest.java",
                "package com.acme;\nimport org.junit.jupiter.api.Test;\n"
                        + "class OrderServiceImplTest {\n"
                        + "  @Test void save() { new OrderServiceImpl().save(new Order()); }\n}\n");
        List<RetrievalPlugin> plugins = ServiceLoader.load(RetrievalPlugin.class).stream()
                .map(ServiceLoader.Provider::get).toList();
        new IndexingCoordinator(new LuceneArtifactSearch(), new GraphSnapshotStore(),
                new IndexingManifestStore(), plugins).index(projectRoot);
    }

    @Test
    void mcpAndCliReturnIdenticalLogicalResultsForIdenticalArguments() throws Exception {
        writeAndIndex();
        RetrievalCliFacade cli = RetrievalCliFacade.withRuntimeFactory(RetrievalRuntimeFactory.localDefault());
        McpRetrievalFacade mcp = McpRetrievalFacade.withRuntimeFactory(RetrievalRuntimeFactory.localDefault());
        cli.switchProject(projectRoot);
        mcp.switchProject(projectRoot);

        for (FindUnreferencedRequest request : List.of(
                new FindUnreferencedRequest("no_incoming", null, null, null, null, null, null, null),
                new FindUnreferencedRequest("no_incoming", "calls", "java.method", null, null, "10", null, null),
                new FindUnreferencedRequest("orphan", null, null, null, null, null, null, null),
                new FindUnreferencedRequest("no_test", null, null, null, null, null, null, null),
                new FindUnreferencedRequest("bogus_mode", null, null, null, null, null, null, null))) {
            FindUnreferencedResult cliResult = cli.findUnreferenced(request);
            FindUnreferencedResult mcpResult = mcp.findUnreferenced(request);

            assertThat(mcpResult).as(request.mode()).isEqualTo(cliResult);
            assertThat(FindUnreferencedTool.toPayload(mcpResult))
                    .as("payload parity for %s", request.mode())
                    .isEqualTo(FindUnreferencedTool.toPayload(cliResult));
        }
    }

    @Test
    void realCorpusRoundTripFindsTheUncalledMethodAndExcludesTheCoveredOne() throws Exception {
        // The 149 lesson: assert against a REAL indexed corpus, not an in-memory stand-in.
        writeAndIndex();
        McpRetrievalFacade mcp = McpRetrievalFacade.withRuntimeFactory(RetrievalRuntimeFactory.localDefault());
        mcp.switchProject(projectRoot);

        // Ground truth in THIS persisted graph (verified by an unbounded-scan dump): persist(Order)
        // has an inbound production `calls` edge from save(Order); save(Order)'s only inbound link is
        // the naming-based `tests` edge; neverCalled() has no inbound links at all.
        FindUnreferencedResult noIncomingCalls = mcp.findUnreferenced(
                new FindUnreferencedRequest("no_incoming", "calls", "java.method", null, null, "200", null, null));
        List<String> ids = noIncomingCalls.entries().stream()
                .map(FindUnreferencedResult.Entry::artifactId).toList();
        assertThat(noIncomingCalls.status()).isEqualTo(FindUnreferencedResult.STATUS_OK);
        // No inbound `calls`: neverCalled() AND save(Order) (its inbound is `tests`, the US3 point:
        // "no inbound calls" may coexist with other inbound link types); persist(Order) excluded.
        assertThat(ids).anyMatch(id -> id.contains("OrderServiceImpl#neverCalled"));
        assertThat(ids).anyMatch(id -> id.contains("OrderServiceImpl#save"));
        assertThat(ids).noneMatch(id -> id.contains("OrderDao#persist"));

        // UNFILTERED no_incoming considers ALL extracted link types: every java.method carries an
        // inbound `declares` edge from its declaring class, so the unfiltered method scan is honestly
        // EMPTY (totalMatched=0 success, not a diagnostic) — the precise reason the linkType filter
        // exists for the "never called" question.
        FindUnreferencedResult unfiltered = mcp.findUnreferenced(
                new FindUnreferencedRequest("no_incoming", null, "java.method", null, null, "200", null, null));
        assertThat(unfiltered.status()).isEqualTo(FindUnreferencedResult.STATUS_OK);
        assertThat(unfiltered.totalMatched()).isZero();
        assertThat(unfiltered.entries()).isEmpty();

        FindUnreferencedResult noTest = mcp.findUnreferenced(
                new FindUnreferencedRequest("no_test", null, null, null, null, "200", null, null));
        List<String> untested = noTest.entries().stream()
                .map(FindUnreferencedResult.Entry::artifactId).toList();
        // save(Order) is directly test-covered → NOT in no_test; neverCalled() IS.
        assertThat(untested).noneMatch(id -> id.contains("OrderServiceImpl#save("));
        assertThat(untested).anyMatch(id -> id.contains("OrderServiceImpl#neverCalled"));
        // The junit producer ran for this index → the clean-negative signal must NOT fire (FR-016).
        assertThat(noTest.cleanNegative()).isFalse();
        assertThat(noTest.provenance().activePlugins()).contains("tests-junit", "java-source");
        assertThat(noTest.caveat()).isNotBlank();
    }

    @Test
    void cliJsonRenderingUsesTheSharedPayloadMapping() throws Exception {
        writeAndIndex();
        RetrievalCliFacade cli = RetrievalCliFacade.withRuntimeFactory(RetrievalRuntimeFactory.localDefault());
        cli.switchProject(projectRoot);

        java.io.ByteArrayOutputStream stdout = new java.io.ByteArrayOutputStream();
        java.io.ByteArrayOutputStream stderr = new java.io.ByteArrayOutputStream();
        int exit = io.effective.retrieval.cli.JavaRetrievalCli.execute(
                new String[] {"find-unreferenced", "--mode", "orphan", "--limit", "5"}, cli,
                new java.io.PrintStream(stdout, true, java.nio.charset.StandardCharsets.UTF_8),
                new java.io.PrintStream(stderr, true, java.nio.charset.StandardCharsets.UTF_8));

        assertThat(exit).isZero();
        Map<String, Object> rendered = new com.fasterxml.jackson.databind.ObjectMapper().readValue(
                stdout.toString(java.nio.charset.StandardCharsets.UTF_8),
                new com.fasterxml.jackson.core.type.TypeReference<Map<String, Object>>() {
                });
        Map<String, Object> expected = FindUnreferencedTool.toPayload(cli.findUnreferenced(
                new FindUnreferencedRequest("orphan", null, null, null, null, "5", null, null)));
        assertThat(rendered.get("status")).isEqualTo(expected.get("status"));
        assertThat(rendered.get("mode")).isEqualTo("orphan");
        assertThat(rendered.get("totalMatched")).isEqualTo(expected.get("totalMatched"));
        assertThat(rendered.get("caveat")).isEqualTo(expected.get("caveat"));
        assertThat(rendered.get("provenance")).isEqualTo(expected.get("provenance"));
    }

    @Test
    void missingModeIsAUsageErrorBeforeAnyServiceCall() {
        java.io.ByteArrayOutputStream stdout = new java.io.ByteArrayOutputStream();
        java.io.ByteArrayOutputStream stderr = new java.io.ByteArrayOutputStream();

        int exit = io.effective.retrieval.cli.JavaRetrievalCli.execute(
                new String[] {"find-unreferenced", "--limit", "5"},
                new RetrievalCliFacade(new io.effective.retrieval.core.runtime.service.RetrievalService()),
                new java.io.PrintStream(stdout, true, java.nio.charset.StandardCharsets.UTF_8),
                new java.io.PrintStream(stderr, true, java.nio.charset.StandardCharsets.UTF_8));

        assertThat(exit).isEqualTo(2);
        assertThat(stderr.toString(java.nio.charset.StandardCharsets.UTF_8))
                .contains("Missing required option: --mode");
    }

    private void write(String relative, String content) throws Exception {
        Path file = projectRoot.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }
}
