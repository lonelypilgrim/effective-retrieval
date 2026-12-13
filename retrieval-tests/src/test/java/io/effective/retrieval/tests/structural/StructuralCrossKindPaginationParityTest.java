package io.effective.retrieval.tests.structural;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.cli.RetrievalCliFacade;
import io.effective.retrieval.core.api.model.DetailLevel;
import io.effective.retrieval.core.api.model.structural.StructuralPredicate.And;
import io.effective.retrieval.core.api.model.structural.StructuralPredicate.Leaf;
import io.effective.retrieval.core.api.model.structural.StructuralPredicate.Or;
import io.effective.retrieval.core.api.model.structural.StructuralSearchOutcome;
import io.effective.retrieval.core.api.model.structural.StructuralSearchRequest;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import io.effective.retrieval.mcp.McpRetrievalFacade;
import io.effective.retrieval.mcp.tools.StructuralSearchTool;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 272 (T044a, US3, RC-005) — binds ordering + cursors + parity in one test: a CROSS-KIND query
 * mixing {@code config.property} (whose qualifiedName is its key, distinct from a Java FQN) with
 * {@code java.class} rows, paginated past page 1, must (a) reconstruct the EXACT
 * {@code qualifiedName}-then-{@code name}-then-{@code id} order across pages with no gap/overlap, and
 * (b) render byte-identical JSON between the MCP tool and the CLI facade on every page
 * ({@code --format json}).
 */
class StructuralCrossKindPaginationParityTest {

    @TempDir
    Path projectRoot;

    /**
     * Deterministic qualifiedName order: the five {@code app.kNN} property keys (qualifiedName == key)
     * sort lexicographically BEFORE the {@code org.acme.*Service} class FQNs.
     */
    private static final List<String> EXPECTED_IDS = List.of(
            "config.property:app.k0",
            "config.property:app.k1",
            "config.property:app.k2",
            "config.property:app.k3",
            "config.property:app.k4",
            "java.class:org.acme.AlphaService",
            "java.class:org.acme.BetaService");

    @BeforeEach
    void writeCorpus() throws Exception {
        StringBuilder props = new StringBuilder();
        for (int i = 0; i < 5; i++) {
            props.append("app.k").append(i).append("=v").append(i).append('\n');
        }
        write("src/main/resources/app.properties", props.toString());
        write("src/main/java/org/acme/AlphaService.java", "package org.acme;\npublic class AlphaService {}\n");
        write("src/main/java/org/acme/BetaService.java", "package org.acme;\npublic class BetaService {}\n");
    }

    private static StructuralSearchRequest crossKind(int maxResults, String cursor) {
        return new StructuralSearchRequest(new Or(List.of(
                new And(List.of(new Leaf("kind", "config.property"), new Leaf("key", "app.*"))),
                new And(List.of(new Leaf("kind", "java.class"), new Leaf("name", "*Service"))))),
                maxResults, cursor);
    }

    @Test
    void cursorWalkAcrossPagesPreservesTheExactQualifiedNameNameIdOrder() {
        RetrievalCliFacade cli = new RetrievalCliFacade(StructuralSearchFixture.indexAndServe(projectRoot));

        List<String> collected = new ArrayList<>();
        String cursor = null;
        for (int guard = 0; guard < 10; guard++) {
            StructuralSearchOutcome page = cli.structuralSearch(crossKind(3, cursor));
            page.response().data().forEach(r -> collected.add(r.artifactId()));
            if (!page.response().pageInfo().hasMore()) {
                break;
            }
            cursor = page.response().pageInfo().cursor();
        }
        // 7 rows over pages of 3 (3 + 3 + 1) -> page >= 2 exercised; exact cross-kind order, once each.
        assertThat(collected).containsExactlyElementsOf(EXPECTED_IDS);
    }

    @Test
    void everyPageRendersByteIdenticalJsonBetweenMcpAndCli() {
        McpRetrievalFacade mcp = new McpRetrievalFacade(StructuralSearchFixture.indexAndServe(projectRoot));
        RetrievalCliFacade cli = new RetrievalCliFacade(StructuralSearchFixture.indexAndServe(projectRoot));

        String cursor = null;
        int pages = 0;
        for (int guard = 0; guard < 10; guard++) {
            StructuralSearchOutcome mcpPage = mcp.structuralSearch(crossKind(3, cursor));
            StructuralSearchOutcome cliPage = cli.structuralSearch(crossKind(3, cursor));
            String mcpJson = ResponseJson.toJson(StructuralSearchTool.toPayload(mcpPage, DetailLevel.STANDARD));
            String cliJson = ResponseJson.toJson(StructuralSearchTool.toPayload(cliPage, DetailLevel.STANDARD));
            assertThat(cliJson).as("page %d byte parity", pages).isEqualTo(mcpJson);
            pages++;
            if (!mcpPage.response().pageInfo().hasMore()) {
                break;
            }
            cursor = mcpPage.response().pageInfo().cursor();
        }
        // The cursors agreed across surfaces, so the page count is the same; >= 2 proves page-2+ parity.
        assertThat(pages).isGreaterThanOrEqualTo(3);
    }

    @Test
    void page2CarriesTheSecondWindowInOrderAcrossTheKindBoundary() {
        McpRetrievalFacade mcp = new McpRetrievalFacade(StructuralSearchFixture.indexAndServe(projectRoot));
        StructuralSearchOutcome page1 = mcp.structuralSearch(crossKind(3, null));
        StructuralSearchOutcome page2 = mcp.structuralSearch(
                crossKind(3, page1.response().pageInfo().cursor()));
        // Page 2 is the 4th..6th ordered rows — spanning the config.property -> java.class boundary.
        assertThat(page2.response().data().stream().map(r -> r.artifactId()).toList())
                .containsExactly("config.property:app.k3", "config.property:app.k4",
                        "java.class:org.acme.AlphaService");
    }

    private void write(String relativePath, String content) throws Exception {
        Path file = projectRoot.resolve(relativePath);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content, StandardCharsets.UTF_8);
    }
}
