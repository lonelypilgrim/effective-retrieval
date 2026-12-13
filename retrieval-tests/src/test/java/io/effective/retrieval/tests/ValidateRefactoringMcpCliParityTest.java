package io.effective.retrieval.tests;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.cli.RetrievalCliFacade;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.core.runtime.validate.ValidationResult;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import io.effective.retrieval.mcp.McpRetrievalFacade;
import io.effective.retrieval.mcp.tools.ValidateRefactoringTool;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.ServiceLoader;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 151 T041 (RC-003, SC-011) — MCP↔CLI parity: the MCP {@code validate_refactoring} tool and the CLI
 * {@code validate-refactoring} command return EQUIVALENT results for the same request over the same on-disk
 * index (both route the one shared {@link RetrievalService#validateRefactoring} service path).
 */
class ValidateRefactoringMcpCliParityTest {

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
                        + "  public void save(Order o) { dao.persist(o); }\n}\n");
        write("src/test/java/com/acme/OrderServiceImplTest.java",
                "package com.acme;\nimport org.junit.jupiter.api.Test;\n"
                        + "class OrderServiceImplTest {\n"
                        + "  @Test void save() { new OrderServiceImpl().save(new Order()); }\n}\n");
        // Feature 266 US2: a java.interface with an incoming caller (OrderConsumer.use → OrderRepository.find).
        write("src/main/java/com/acme/OrderRepository.java",
                "package com.acme;\npublic interface OrderRepository { Order find(long id); }\n");
        write("src/main/java/com/acme/OrderConsumer.java",
                "package com.acme;\npublic class OrderConsumer {\n"
                        + "  private final OrderRepository repo;\n"
                        + "  public OrderConsumer(OrderRepository repo) { this.repo = repo; }\n"
                        + "  public Order use(long id) { return repo.find(id); }\n}\n");
        List<RetrievalPlugin> plugins = ServiceLoader.load(RetrievalPlugin.class).stream()
                .map(ServiceLoader.Provider::get).toList();
        new IndexingCoordinator(new LuceneArtifactSearch(), new GraphSnapshotStore(),
                new IndexingManifestStore(), plugins).index(projectRoot);
    }

    private static Map<String, Object> payload(ValidationResult result) {
        return ValidateRefactoringTool.toPayload(result);
    }

    @Test
    void mcpAndCliReturnEquivalentResultsForAClassDelete() throws Exception {
        writeAndIndex();
        RetrievalCliFacade cli = RetrievalCliFacade.withRuntimeFactory(RetrievalRuntimeFactory.localDefault());
        McpRetrievalFacade mcp = McpRetrievalFacade.withRuntimeFactory(RetrievalRuntimeFactory.localDefault());

        String subject = "java.class:com.acme.OrderServiceImpl";
        ValidationResult cliResult = cli.validateRefactoring(subject, "delete", null, null, null, true,
                projectRoot);
        ValidationResult mcpResult = mcp.validateRefactoring(subject, "delete", null, null, null, true,
                projectRoot);

        assertThat(mcpResult).isEqualTo(cliResult);
        assertThat(payload(mcpResult)).isEqualTo(payload(cliResult));
        assertThat(mcpResult.status()).isEqualTo(ValidationResult.STATUS_OK);
    }

    @Test
    void mcpAndCliAgreeOnUnsupportedKindAndNotIndexedAndUnsupportedChangeType() throws Exception {
        writeAndIndex();
        RetrievalCliFacade cli = RetrievalCliFacade.withRuntimeFactory(RetrievalRuntimeFactory.localDefault());
        McpRetrievalFacade mcp = McpRetrievalFacade.withRuntimeFactory(RetrievalRuntimeFactory.localDefault());

        // java.field → unsupported kind on BOTH (never SAFE).
        String fieldId = "java.field:com.acme.Order#id";
        ValidationResult cliField = cli.validateRefactoring(fieldId, "delete", null, null, null, true,
                projectRoot);
        ValidationResult mcpField = mcp.validateRefactoring(fieldId, "delete", null, null, null, true,
                projectRoot);
        assertThat(mcpField).isEqualTo(cliField);
        assertThat(cliField.status()).isEqualTo(ValidationResult.STATUS_UNSUPPORTED_KIND);
        assertThat(cliField.safe()).isFalse();

        // Unknown SUBJECT on a PRESENT index → subject_not_found on BOTH (feature 235 FR-003b:
        // a present index with an unknown subject is distinct from the true null-snapshot not_indexed).
        String unknown = "java.class:com.acme.Absent";
        ValidationResult cliUnknown = cli.validateRefactoring(unknown, "delete", null, null, null, true,
                projectRoot);
        ValidationResult mcpUnknown = mcp.validateRefactoring(unknown, "delete", null, null, null, true,
                projectRoot);
        assertThat(mcpUnknown).isEqualTo(cliUnknown);
        assertThat(cliUnknown.status()).isEqualTo(ValidationResult.STATUS_SUBJECT_NOT_FOUND);

        // signature-change on a class → unsupported change type on BOTH.
        ValidationResult cliBad = cli.validateRefactoring("java.class:com.acme.OrderServiceImpl",
                "signature-change", null, null, null, true, projectRoot);
        ValidationResult mcpBad = mcp.validateRefactoring("java.class:com.acme.OrderServiceImpl",
                "signature-change", null, null, null, true, projectRoot);
        assertThat(mcpBad).isEqualTo(cliBad);
        assertThat(cliBad.status()).isEqualTo(ValidationResult.STATUS_UNSUPPORTED_CHANGE_TYPE);
    }

    /**
     * Feature 266 US2 (FR-008/T030) — a {@code java.interface} subject is now accepted and validated through
     * the SAME shared service path; MCP and CLI return equivalent, non-error results with type-level findings.
     */
    @Test
    void mcpAndCliReturnEquivalentResultsForAnInterfaceDelete() throws Exception {
        writeAndIndex();
        RetrievalCliFacade cli = RetrievalCliFacade.withRuntimeFactory(RetrievalRuntimeFactory.localDefault());
        McpRetrievalFacade mcp = McpRetrievalFacade.withRuntimeFactory(RetrievalRuntimeFactory.localDefault());

        String subject = "java.interface:com.acme.OrderRepository";
        ValidationResult cliResult = cli.validateRefactoring(subject, "delete", null, null, null, true,
                projectRoot);
        ValidationResult mcpResult = mcp.validateRefactoring(subject, "delete", null, null, null, true,
                projectRoot);

        assertThat(mcpResult).isEqualTo(cliResult);
        assertThat(payload(mcpResult)).isEqualTo(payload(cliResult));
        // The interface is now ACCEPTED (no unsupported-kind rejection) and resolves to a real, well-formed
        // verdict over the SAME shared service path on both surfaces — the key contract delta (FR-008/FR-020).
        assertThat(mcpResult.status()).isEqualTo(ValidationResult.STATUS_OK);
        assertThat(mcpResult.status()).isNotEqualTo(ValidationResult.STATUS_UNSUPPORTED_KIND);
        // Real-index findings CONTENT parity (not just acceptance): the EXACT findings/byDomain/overall are
        // identical on MCP and CLI over the shared service path — a regression where one surface emits empty or
        // wrong domains for an interface would break here. (Exact non-empty domain/severity VALUES for the
        // type-level link families are pinned synthetically in ValidateRefactoringInterfaceSubjectTest.)
        assertThat(mcpResult.byDomain()).isEqualTo(cliResult.byDomain());
        assertThat(mcpResult.bySeverity()).isEqualTo(cliResult.bySeverity());
        assertThat(mcpResult.findings()).isEqualTo(cliResult.findings());
        assertThat(mcpResult.overall()).isEqualTo(cliResult.overall());
    }

    private void write(String relative, String content) throws Exception {
        Path file = projectRoot.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }
}
