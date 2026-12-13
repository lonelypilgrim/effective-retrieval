package io.effective.retrieval.tests;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.cli.JavaRetrievalCli;
import io.effective.retrieval.cli.RetrievalCliFacade;
import io.effective.retrieval.core.api.model.ImpactHop;
import io.effective.retrieval.core.api.model.ImpactOrigin;
import io.effective.retrieval.core.api.model.ImpactResult;
import io.effective.retrieval.core.runtime.impact.diff.TempGitRepo;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.mcp.McpRetrievalFacade;
import io.effective.retrieval.mcp.render.ImpactRenderer;
import io.effective.retrieval.mcp.render.ResponseFormat;
import io.effective.retrieval.mcp.tools.ImpactTool;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 531 (T021, US1, FR-018) on a REAL index: a small Java project in a temporary git repository, indexed by the
 * shipped plugins, then edited in the working tree (two method bodies and an import). {@code impact} with
 * {@code seedsFromDiff} seeds exactly the two edited methods, serves their callers with {@code reachedFrom}, lists the
 * import as an unmapped region, and the MCP and CLI surfaces serve it byte for byte in JSON and markdown.
 */
class ImpactFromDiffServedFixtureTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String SERVICE = "src/main/java/com/acme/order/OrderService.java";
    private static final String SERVICE_V1 = """
            package com.acme.order;

            import java.util.List;

            public class OrderService {

              public String place(String id) {
                return "placed " + id;
              }

              public String cancel(String id) {
                return "cancelled " + id;
              }

              public List<String> list() {
                return List.of();
              }
            }
            """;

    @TempDir
    static Path projectRoot;

    private static RetrievalService service;

    @BeforeAll
    static void indexThenEdit() throws Exception {
        TempGitRepo repo = TempGitRepo.init(projectRoot)
                .write(SERVICE, SERVICE_V1)
                .write("src/main/java/com/acme/web/OrderController.java", """
                        package com.acme.web;

                        import com.acme.order.OrderService;

                        public class OrderController {
                          private final OrderService orders = new OrderService();

                          public String post(String id) {
                            return orders.place(id);
                          }
                        }
                        """)
                .write("src/main/java/com/acme/batch/NightlyCleanup.java", """
                        package com.acme.batch;

                        import com.acme.order.OrderService;

                        public class NightlyCleanup {
                          private final OrderService orders = new OrderService();

                          public void run() {
                            orders.cancel("stale");
                          }
                        }
                        """)
                .write(".gitignore", ".effective-retrieval/\n");
        repo.commit("v1");
        service = RetrievalRuntimeFactory.localDefault().create(projectRoot);
        cli("index", projectRoot.toString(), "--format", "json");
        repo.write(SERVICE, SERVICE_V1
                .replace("import java.util.List;", "import java.util.List;\nimport java.util.Objects;")
                .replace("return \"placed \" + id;", "return \"placed \" + Objects.requireNonNull(id);")
                .replace("return \"cancelled \" + id;", "return \"cancelled \" + id.trim();"));
    }

    @Test
    void theEditedMethodsAreTheOriginsAndTheirCallersAreTheRows() {
        ImpactResult result = mcp();

        assertThat(result.origins().entries()).as(ResponseJson.toJson(ImpactTool.toPayload(result)))
                .extracting(ImpactOrigin::requestedId)
                // Exactly the two edited methods, in ascending id order: not the type, not an untouched method.
                .satisfiesExactly(
                        id -> assertThat(id).startsWith("java.method:").contains("OrderService#cancel("),
                        id -> assertThat(id).startsWith("java.method:").contains("OrderService#place("));
        assertThat(result.origins().entries()).allSatisfy(origin -> {
            assertThat(origin.status()).isEqualTo(ImpactOrigin.RESOLVED);
            assertThat(origin.seededBy()).isNotEmpty().allSatisfy(range -> {
                assertThat(range.path()).isEqualTo(SERVICE);
                assertThat(range.side()).isEqualTo("BASE");
            });
        });
        assertThat(result.impacted()).filteredOn(hop -> hop.artifactId().contains("OrderController#post("))
                .singleElement().satisfies(hop -> assertThat(hop.reachedFrom()).singleElement()
                        .satisfies(origin -> assertThat(origin).contains("#place(")));
        assertThat(result.impacted()).filteredOn(hop -> hop.artifactId().contains("NightlyCleanup#run("))
                .singleElement().satisfies(hop -> assertThat(hop.reachedFrom()).singleElement()
                        .satisfies(origin -> assertThat(origin).contains("#cancel(")));
        assertThat(result.origins().diff().headCommit()).isEqualTo("WORKTREE");
        assertThat(result.origins().diff().changedFiles()).isEqualTo(1);
        assertThat(result.origins().diff().mappedFiles()).isEqualTo(1);
        assertThat(result.origins().diff().untrackedFiles()).isZero();
        assertThat(result.origins().diff().unmapped()).anySatisfy(region -> {
            assertThat(region.path()).isEqualTo(SERVICE);
            assertThat(region.reason()).isEqualTo("NO_ARTIFACT_SPAN");
        });
    }

    @Test
    void cliAndMcpServeTheDiffSeededReplyByteForByteInJsonAndMarkdown() throws Exception {
        ImpactResult result = mcp();
        String mcpJson = ResponseJson.toJson(ImpactTool.toPayload(result, new RetrievalCliFacade(service)
                .edgeTypeRegistry()));
        String mcpMarkdown = new ImpactRenderer(ResponseFormat.MARKDOWN).render(result).trim();

        String cliJson = cli("impact", "--from-diff", "--format", "json");
        String cliMarkdown = cli("impact", "--from-diff", "--format", "markdown");

        assertThat(cliJson).isEqualTo(mcpJson);
        assertThat(cliMarkdown).isEqualTo(mcpMarkdown).contains("## Origins").contains("## Diff");
        JsonNode reply = JSON.readTree(cliJson);
        assertThat(reply.has("originArtifactId")).isFalse();
        assertThat(reply.path("originCap").asInt()).isEqualTo(50);
    }

    private static ImpactResult mcp() {
        return new ImpactTool(new McpRetrievalFacade(service)).handle(Map.of("seedsFromDiff", true));
    }

    private static String cli(String... args) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        int code = JavaRetrievalCli.execute(args, new RetrievalCliFacade(service),
                new PrintStream(out, true, StandardCharsets.UTF_8), new PrintStream(err, true, StandardCharsets.UTF_8));
        assertThat(code).as(err.toString(StandardCharsets.UTF_8)).isZero();
        return out.toString(StandardCharsets.UTF_8).trim();
    }
}
