package io.effective.retrieval.tests;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.cli.JavaRetrievalCli;
import io.effective.retrieval.cli.RetrievalCliFacade;
import io.effective.retrieval.core.api.model.ImpactHop;
import io.effective.retrieval.core.api.model.ImpactResult;
import io.effective.retrieval.core.runtime.explain.ExplainRelatedRequest;
import io.effective.retrieval.core.runtime.explain.ProofHop;
import io.effective.retrieval.core.runtime.explain.ProofTrace;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.core.runtime.service.RetrievalService.TraverseDirection;
import io.effective.retrieval.core.runtime.service.RetrievalService.TraverseQuery;
import io.effective.retrieval.mcp.McpRetrievalFacade;
import io.effective.retrieval.mcp.render.ImpactRenderer;
import io.effective.retrieval.mcp.render.ResponseFormat;
import io.effective.retrieval.mcp.render.TraverseRenderer;
import io.effective.retrieval.mcp.tools.ExplainRelatedTool;
import io.effective.retrieval.mcp.tools.ImpactTool;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 529 (US1, US2, RC-003, SC-002, SC-006) on REAL plugin output: one Spring endpoint, one native Feign
 * {@code @RequestLine} client and one {@code RestTemplate} client, indexed by the shipped, ServiceLoader-discovered
 * plugins. {@code impact}, {@code traverse} and {@code explain_related} serve the declared fields of the two HTTP links
 * (Feign: verb, clientPath, matchedPattern; Spring: clientPath, matchedPattern) and nothing else, on MCP and CLI JSON
 * byte for byte. The expected objects are literals so a wrong key or value in the declaration, the projection or the
 * extractor fails here.
 */
class LinkFieldsServedFixtureTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static final String ENDPOINT = "spring.endpoint:com.acme.ping.PingController#ping()";
    private static final String FEIGN_CLIENT = "java.method:com.acme.client.PingApi#ping()";
    private static final String REST_CLIENT = "java.method:com.acme.sync.SyncUtils#ping(String)";
    private static final String REST_CLASS = "java.class:com.acme.sync.SyncUtils";

    private static final Map<String, Object> FEIGN_FIELDS = ordered("verb", "GET",
            "clientPath", "/api/system/ping?verbose=true", "matchedPattern", "/api/system/ping");
    private static final Map<String, Object> REST_FIELDS = ordered("clientPath", "/api/system/ping",
            "matchedPattern", "/api/system/ping");

    @TempDir
    static Path projectRoot;

    private static RetrievalService service;

    @BeforeAll
    static void indexFixture() throws Exception {
        write("src/main/java/com/acme/ping/PingController.java", """
                package com.acme.ping;

                import org.springframework.web.bind.annotation.GetMapping;
                import org.springframework.web.bind.annotation.RestController;

                @RestController
                public class PingController {
                  @GetMapping("/api/system/ping")
                  public String ping() {
                    return "pong";
                  }
                }
                """);
        write("src/main/java/com/acme/client/PingApi.java", """
                package com.acme.client;

                import feign.RequestLine;

                public interface PingApi {
                  @RequestLine("GET /api/system/ping?verbose=true")
                  String ping();
                }
                """);
        write("src/main/java/com/acme/sync/SyncUtils.java", """
                package com.acme.sync;

                import org.springframework.web.client.RestTemplate;

                public class SyncUtils {

                  private static final String PING_PATH = "/api/system/ping";

                  private final RestTemplate restTemplate = new RestTemplate();

                  public String ping(String base) {
                    return restTemplate.getForObject(base + PING_PATH, String.class);
                  }
                }
                """);
        service = RetrievalRuntimeFactory.localDefault().create(projectRoot);
        cli("index", projectRoot.toString(), "--format", "json");
    }

    @Test
    void theRealRegistryAcceptsTheSpringBeansDeclaration() {
        RetrievalRuntimeFactory factory = RetrievalRuntimeFactory.localDefault();

        assertThat(factory.servedLinkFields()).containsExactly(
                Map.entry("feign.http.invokes", List.of("verb", "clientPath", "matchedPattern")),
                Map.entry("spring.http.invokes", List.of("clientPath", "matchedPattern")));
        assertThat(factory.servedLinkFieldDiagnostics()).isEmpty();
    }

    @Test
    void impactServesBothClientRowsTheirExactFieldsAndNoOtherRowAny() {
        ImpactResult result = new ImpactTool(new McpRetrievalFacade(service))
                .handle(Map.of("artifactId", ENDPOINT, "maxDepth", 2));

        assertThat(row(result, FEIGN_CLIENT).linkType()).isEqualTo("feign.http.invokes");
        assertThat(row(result, FEIGN_CLIENT).linkFields()).isEqualTo(FEIGN_FIELDS);
        assertThat(new ArrayList<>(row(result, FEIGN_CLIENT).linkFields().keySet()))
                .containsExactly("verb", "clientPath", "matchedPattern");
        assertThat(row(result, REST_CLIENT).linkType()).isEqualTo("spring.http.invokes");
        assertThat(row(result, REST_CLIENT).linkFields()).isEqualTo(REST_FIELDS);
        // The enclosing class arrives over `declares` at distance 2: no fields.
        assertThat(row(result, REST_CLASS).hopDistance()).isEqualTo(2);
        assertThat(result.impacted()).filteredOn(hop -> hop.linkFields() != null)
                .extracting(ImpactHop::artifactId).containsExactlyInAnyOrder(FEIGN_CLIENT, REST_CLIENT);
    }

    @Test
    void theMarkdownImpactPrintsOneFieldsLinePerClientRow() {
        ImpactResult result = new ImpactTool(new McpRetrievalFacade(service))
                .handle(Map.of("artifactId", ENDPOINT, "maxDepth", 2));

        String markdown = new ImpactRenderer(ResponseFormat.MARKDOWN).render(result);

        assertThat(markdown)
                .contains("- fields: verb=GET; clientPath=/api/system/ping?verbose=true; "
                        + "matchedPattern=/api/system/ping\n")
                .contains("- fields: clientPath=/api/system/ping; matchedPattern=/api/system/ping\n");
        assertThat(markdown.split("- fields: ", -1)).hasSize(3);
        assertThat(cli("impact", ENDPOINT, "--max-depth", "2", "--format", "markdown")).isEqualTo(markdown.trim());
    }

    @Test
    void impactCliJsonEqualsTheMcpPayload() throws Exception {
        ImpactResult result = new ImpactTool(new McpRetrievalFacade(service))
                .handle(Map.of("artifactId", ENDPOINT, "maxDepth", 2));
        String mcp = ResponseJson.toJson(ImpactTool.toPayload(result, registry()));

        String cli = cli("impact", ENDPOINT, "--max-depth", "2", "--format", "json");

        assertThat(cli).isEqualTo(mcp);
        JsonNode feign = rowNode(MAPPER.readTree(cli).path("impacted"), FEIGN_CLIENT).path("linkFields");
        assertThat(feign).isEqualTo(MAPPER.valueToTree(FEIGN_FIELDS));
        assertThat(keys(feign)).containsExactly("verb", "clientPath", "matchedPattern");
    }

    @Test
    void traversePathModeServesTheFeignHopsObjectOnBothSurfaces() throws Exception {
        RetrievalService.TraverseResult result = new McpRetrievalFacade(service).traverse(new TraverseQuery(
                FEIGN_CLIENT, ENDPOINT, RetrievalService.TRAVERSE_DEFAULT_MAX_DEPTH,
                RetrievalService.TRAVERSE_DEFAULT_MAX_PATHS, Set.of("feign.http.invokes"),
                TraverseDirection.FORWARD, false));
        String mcp = ResponseJson.toJson(TraverseRenderer.toPayload(result, registry()));

        String cli = cli("traverse", FEIGN_CLIENT, ENDPOINT, "--link-types", "feign.http.invokes",
                "--format", "json");

        assertThat(cli).isEqualTo(mcp);
        JsonNode path = MAPPER.readTree(cli).path("data").path(0);
        assertThat(path.path("linkFields")).isEqualTo(MAPPER.valueToTree(List.of(FEIGN_FIELDS)));
        assertThat(path.path("hops").path(1).path("linkFields")).isEqualTo(MAPPER.valueToTree(FEIGN_FIELDS));
        assertThat(keys(path.path("linkFields").path(0))).containsExactly("verb", "clientPath", "matchedPattern");
        assertThat(keys(path.path("hops").path(1).path("linkFields")))
                .containsExactly("verb", "clientPath", "matchedPattern");
        assertThat(path.path("hops").path(0).has("linkFields")).isFalse();
    }

    @Test
    void traverseDiscoveryServesTheSpringPathsListAndOmitsItOnAnUndeclaredPath() throws Exception {
        RetrievalService.TraverseResult result = new McpRetrievalFacade(service).traverse(new TraverseQuery(
                REST_CLIENT, null, 1, 50, Set.of(), TraverseDirection.FORWARD, false));
        String mcp = ResponseJson.toJson(TraverseRenderer.toPayload(result, registry()));

        String cli = cli("traverse", REST_CLIENT, "--max-depth", "1", "--max-paths", "50", "--direction", "forward",
                "--format", "json");

        assertThat(cli).isEqualTo(mcp);
        JsonNode spring = pathTo(MAPPER.readTree(cli).path("data"), ENDPOINT);
        assertThat(spring.path("linkFields")).isEqualTo(MAPPER.valueToTree(List.of(REST_FIELDS)));
        assertThat(keys(spring.path("linkFields").path(0))).containsExactly("clientPath", "matchedPattern");
        // Every other path from the client crosses an undeclared link and carries no key.
        MAPPER.readTree(cli).path("data").forEach(p -> {
            if (!p.path("artifactIds").path(1).asText().equals(ENDPOINT)) {
                assertThat(p.has("linkFields")).as(p.toString()).isFalse();
            }
        });
    }

    @Test
    void explainRelatedServesTheProofHopsObjectOnBothSurfaces() throws Exception {
        ProofTrace trace = new McpRetrievalFacade(service).explainRelated(
                ExplainRelatedRequest.of(FEIGN_CLIENT, ENDPOINT));
        String mcp = ResponseJson.toJson(ExplainRelatedTool.toPayload(trace, registry()));

        String cli = cli("explain", FEIGN_CLIENT, ENDPOINT, "--format", "json");

        assertThat(cli).isEqualTo(mcp);
        assertThat(trace.paths()).singleElement().satisfies(path -> assertThat(path.hops()).singleElement()
                .satisfies(hop -> {
                    assertThat(hop.linkType()).isEqualTo("feign.http.invokes");
                    assertThat(hop.linkFields()).isEqualTo(FEIGN_FIELDS);
                }));
        JsonNode hop = MAPPER.readTree(cli).path("paths").path(0).path("hops").path(0).path("linkFields");
        assertThat(hop).isEqualTo(MAPPER.valueToTree(FEIGN_FIELDS));
        assertThat(keys(hop)).containsExactly("verb", "clientPath", "matchedPattern");
        assertThat(trace.paths().getFirst().hops()).extracting(ProofHop::linkSites).containsOnlyNulls();
    }

    // ===== helpers =====

    private static io.effective.retrieval.core.runtime.schema.EdgeTypeRegistry registry() {
        return new RetrievalCliFacade(service).edgeTypeRegistry();
    }

    private static ImpactHop row(ImpactResult result, String artifactId) {
        return result.impacted().stream().filter(hop -> hop.artifactId().equals(artifactId)).findFirst()
                .orElseThrow(() -> new AssertionError("no row " + artifactId + " in " + result.impacted()));
    }

    private static JsonNode rowNode(JsonNode rows, String artifactId) {
        for (JsonNode row : rows) {
            if (row.path("id").asText().equals(artifactId)) {
                return row;
            }
        }
        throw new AssertionError("no row " + artifactId + " in " + rows);
    }

    /** The object's keys in serialized order (JsonNode equality ignores key order, so order is checked here). */
    private static List<String> keys(JsonNode object) {
        List<String> keys = new ArrayList<>();
        object.fieldNames().forEachRemaining(keys::add);
        return keys;
    }

    private static JsonNode pathTo(JsonNode paths, String last) {
        for (JsonNode path : paths) {
            JsonNode ids = path.path("artifactIds");
            if (ids.path(ids.size() - 1).asText().equals(last)) {
                return path;
            }
        }
        throw new AssertionError("no path to " + last + " in " + paths);
    }

    private static Map<String, Object> ordered(Object... keyValues) {
        Map<String, Object> map = new LinkedHashMap<>();
        for (int i = 0; i < keyValues.length; i += 2) {
            map.put((String) keyValues[i], keyValues[i + 1]);
        }
        return map;
    }

    private static void write(String relative, String body) throws Exception {
        Path file = projectRoot.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, body, StandardCharsets.UTF_8);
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
