package io.effective.retrieval.tests;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.cli.RetrievalCliFacade;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.fixcontext.FixContextPacket;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import io.effective.retrieval.mcp.McpRetrievalFacade;
import io.effective.retrieval.mcp.tools.AssembleFixContextTool;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.ServiceLoader;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 086 (AC-012, FR-017, SC-005) — MCP↔CLI parity: the MCP {@code assemble_fix_context} tool and the
 * CLI {@code fix-context} command return EQUIVALENT payloads for the same subject over the same on-disk index
 * (both route the one shared {@link RetrievalService#assembleFixContext} service path). Asserted by comparing
 * the EXACT mapped tool payloads built from each surface's packet.
 */
class FixContextMcpCliParityTest {

    @TempDir
    Path projectRoot;

    private static final String SUBJECT = "java.method:com.acme.OrderServiceImpl#save(Order)";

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

    @Test
    void mcpAndCliReturnEquivalentPayloadsForTheSameSubject() throws Exception {
        writeAndIndex();

        RetrievalCliFacade cli = RetrievalCliFacade.withRuntimeFactory(RetrievalRuntimeFactory.localDefault());
        McpRetrievalFacade mcp = McpRetrievalFacade.withRuntimeFactory(RetrievalRuntimeFactory.localDefault());

        FixContextPacket cliPacket = cli.assembleFixContext(SUBJECT, projectRoot);
        FixContextPacket mcpPacket = mcp.assembleFixContext(SUBJECT, projectRoot);

        // The packets are equal (same shared service path → byte-identical projection, FR-013/FR-017).
        assertThat(mcpPacket).isEqualTo(cliPacket);

        // And their mapped MCP payloads are equal (the surfaces serialize identically).
        Map<String, Object> cliPayload = AssembleFixContextTool.toPayload(cliPacket);
        Map<String, Object> mcpPayload = AssembleFixContextTool.toPayload(mcpPacket);
        assertThat(mcpPayload).isEqualTo(cliPayload);
        assertThat(mcpPayload.get("status")).isEqualTo("ok");

        // Feature 153 (T029): the risk block is PRESENT on the ok packet and round-trips identically.
        assertThat(mcpPacket.risk()).isNotNull().isEqualTo(cliPacket.risk());
        @SuppressWarnings("unchecked")
        Map<String, Object> riskPayload = (Map<String, Object>) mcpPayload.get("risk");
        assertThat(riskPayload).isNotNull();
        assertThat(riskPayload.get("dominantAxis")).isNotNull();
        assertThat(riskPayload.get("basis")).isNotNull();
        @SuppressWarnings("unchecked")
        List<Object> subScores = (List<Object>) riskPayload.get("subScores");
        assertThat(subScores).hasSize(4);
    }

    @Test
    void mcpAndCliAgreeOnUnsupportedKindAndNotIndexedDiagnostics() throws Exception {
        writeAndIndex();

        RetrievalCliFacade cli = RetrievalCliFacade.withRuntimeFactory(RetrievalRuntimeFactory.localDefault());
        McpRetrievalFacade mcp = McpRetrievalFacade.withRuntimeFactory(RetrievalRuntimeFactory.localDefault());

        // Feature 266: java.class now RESOLVES; a java.field subject is the still-unsupported probe on BOTH
        // surfaces, identical payloads.
        String fieldId = "java.field:com.acme.Order#id";
        FixContextPacket cliUnsupported = cli.assembleFixContext(fieldId, projectRoot);
        FixContextPacket mcpUnsupported = mcp.assembleFixContext(fieldId, projectRoot);
        assertThat(mcpUnsupported).isEqualTo(cliUnsupported);
        assertThat(cliUnsupported.status()).isEqualTo(FixContextPacket.STATUS_UNSUPPORTED_KIND);
        assertThat(AssembleFixContextTool.toPayload(mcpUnsupported))
                .isEqualTo(AssembleFixContextTool.toPayload(cliUnsupported));

        // An unknown SUBJECT on a PRESENT index → subject_not_found on BOTH surfaces, identical payloads
        // (feature 235 FR-003b: distinct from the true null-snapshot not_indexed, no "run index" loop trap).
        String unknown = "java.method:com.acme.Absent#nope()";
        FixContextPacket cliUnknown = cli.assembleFixContext(unknown, projectRoot);
        FixContextPacket mcpUnknown = mcp.assembleFixContext(unknown, projectRoot);
        assertThat(mcpUnknown).isEqualTo(cliUnknown);
        assertThat(cliUnknown.status()).isEqualTo(FixContextPacket.STATUS_SUBJECT_NOT_FOUND);
        assertThat(AssembleFixContextTool.toPayload(mcpUnknown))
                .isEqualTo(AssembleFixContextTool.toPayload(cliUnknown));
    }

    /**
     * Feature 266 US1 (FR-001/T017) — a {@code java.class} subject now resolves to a well-formed roll-up packet
     * on BOTH surfaces (shared service), identical payloads, with the subject block referencing the class.
     */
    @Test
    void mcpAndCliReturnEquivalentRollupPacketsForAClassSubject() throws Exception {
        writeAndIndex();

        RetrievalCliFacade cli = RetrievalCliFacade.withRuntimeFactory(RetrievalRuntimeFactory.localDefault());
        McpRetrievalFacade mcp = McpRetrievalFacade.withRuntimeFactory(RetrievalRuntimeFactory.localDefault());

        String classId = "java.class:com.acme.OrderServiceImpl";
        FixContextPacket cliPacket = cli.assembleFixContext(classId, projectRoot);
        FixContextPacket mcpPacket = mcp.assembleFixContext(classId, projectRoot);

        assertThat(mcpPacket).isEqualTo(cliPacket);
        assertThat(AssembleFixContextTool.toPayload(mcpPacket))
                .isEqualTo(AssembleFixContextTool.toPayload(cliPacket));
        // The class is now ACCEPTED (no unsupported-kind rejection) and rolls up to its declared members.
        assertThat(mcpPacket.status()).isEqualTo("ok");
        assertThat(mcpPacket.subject().id()).isEqualTo(classId);
        assertThat(mcpPacket.subject().kind()).isEqualTo("java.class");
        // OrderServiceImpl.save calls OrderDao.persist → the class roll-up surfaces that callee.
        assertThat(mcpPacket.callees().neighbors()).isNotEmpty();
    }

    @Test
    void mcpAndCliAgreeOnTheEvolvedChangePacketFields() throws Exception {
        // Feature 168 (D9) — cross-surface FIELD-EQUALITY for the new fields (testView/omitted/nextSteps/
        // budgetExceededByMandatory/tierMembership/effectiveTokenBudget/serializedByteSize) under a budget.
        writeAndIndex();

        RetrievalCliFacade cli = RetrievalCliFacade.withRuntimeFactory(RetrievalRuntimeFactory.localDefault());
        McpRetrievalFacade mcp = McpRetrievalFacade.withRuntimeFactory(RetrievalRuntimeFactory.localDefault());

        var intent = io.effective.retrieval.core.runtime.fixcontext.Intent.NEUTRAL;
        FixContextPacket cliPacket = cli.assembleFixContext(SUBJECT, 6000, intent, projectRoot);
        FixContextPacket mcpPacket = mcp.assembleFixContext(SUBJECT, 6000, intent, projectRoot);

        // The composed values are equal across surfaces (the one shared service path).
        assertThat(mcpPacket).isEqualTo(cliPacket);
        assertThat(mcpPacket.testView()).isEqualTo(cliPacket.testView());
        assertThat(mcpPacket.omitted()).isEqualTo(cliPacket.omitted());
        assertThat(mcpPacket.nextSteps()).isEqualTo(cliPacket.nextSteps());
        assertThat(mcpPacket.tierMembership()).isEqualTo(cliPacket.tierMembership());
        assertThat(mcpPacket.budgetExceededByMandatory()).isEqualTo(cliPacket.budgetExceededByMandatory());
        assertThat(mcpPacket.effectiveTokenBudget()).isEqualTo(6000);
        assertThat(mcpPacket.serializedByteSize()).isEqualTo(cliPacket.serializedByteSize());

        // The evolved packet carries a reconciled testView (the test-view swap) and the budget scalars.
        Map<String, Object> mcpPayload = AssembleFixContextTool.toPayload(mcpPacket);
        Map<String, Object> cliPayload = AssembleFixContextTool.toPayload(cliPacket);
        assertThat(mcpPayload).isEqualTo(cliPayload);
        assertThat(mcpPayload).containsKey("testView").doesNotContainKey("coverage")
                .doesNotContainKey("coverageGap");
        assertThat(mcpPayload.get("effectiveTokenBudget")).isEqualTo(6000);
        // Within the byte budget.
        assertThat((Integer) mcpPayload.get("serializedByteSize")).isLessThanOrEqualTo(6000 * 4);

        // Feature 172 (RC-003): the leaned embedded entry KEY-SET is identical across MCP and CLI (the wire
        // field-drop is cross-surface). Both payloads route the SAME ChangePacketWire; assert the 4-key set
        // structurally on whatever direct-evidence entry exists.
        @SuppressWarnings("unchecked")
        Map<String, Object> mcpTv = (Map<String, Object>) mcpPayload.get("testView");
        @SuppressWarnings("unchecked")
        Map<String, Object> cliTv = (Map<String, Object>) cliPayload.get("testView");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> mcpDirect = (List<Map<String, Object>>) mcpTv.get("directEvidenceTests");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> cliDirect = (List<Map<String, Object>>) cliTv.get("directEvidenceTests");
        if (!mcpDirect.isEmpty()) {
            assertThat(mcpDirect.get(0)).containsOnlyKeys("testId", "selector", "tier", "confidence");
            assertThat(mcpDirect.get(0).keySet()).isEqualTo(cliDirect.get(0).keySet());
        }
    }

    private void write(String relative, String content) throws Exception {
        Path file = projectRoot.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }
}
