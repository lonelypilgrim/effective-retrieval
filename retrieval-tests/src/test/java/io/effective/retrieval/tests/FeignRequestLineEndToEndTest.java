package io.effective.retrieval.tests;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import io.effective.retrieval.cli.JavaRetrievalCli;
import io.effective.retrieval.cli.RetrievalCliFacade;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.EvidencePrecision;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.ImpactHop;
import io.effective.retrieval.core.api.model.ImpactResult;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.core.runtime.index.PluginStatus;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.core.runtime.service.RetrievalService.TraverseDirection;
import io.effective.retrieval.core.runtime.service.RetrievalService.TraverseQuery;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.mcp.McpRetrievalFacade;
import io.effective.retrieval.mcp.render.TraverseRenderer;
import io.effective.retrieval.mcp.tools.ImpactTool;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.StreamSupport;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 522 (TQ-001 on real plugin output, TQ-003, plan R3/R6) — native Feign {@code @RequestLine} clients
 * link to the endpoints the REAL jaxrs and spring-beans extractors produce, through the real indexer, and the
 * links are served.
 *
 * <p>The plugin-module test builds endpoint artifacts by hand. This class exists so a wrong field name there
 * (for instance a verb list under the wrong key) cannot green both: here every endpoint is produced by its own
 * plugin from source.
 *
 * <p><b>What the served surfaces can show.</b> No MCP or CLI response renders a link's {@code fields} or its
 * evidence lines (no response shape changes in 522), so the attributes and the evidence are pinned on the
 * persisted snapshot, and the served check is the 344 one: the link is crossed by {@code traverse} on both
 * surfaces with byte-equal payloads, and {@code impact} on the endpoint returns the client method at
 * {@code feign.http.invokes}, distance 1, INFERRED.
 */
class FeignRequestLineEndToEndTest {

    private static final String MAIN = "src/main/java/";
    private static final String TEST = "src/test/java/";
    private static final String API_PATH = MAIN + "com/acme/client/ReportsApi.java";

    private static final String RUN_REPORT = "java.method:com.acme.client.ReportsApi#runReport(String)";
    private static final String WRONG_VERB = "java.method:com.acme.client.ReportsApi#deleteReport(String)";
    private static final String CREATE_CLIENT = "java.method:com.acme.client.ReportsApi#createClient(String)";
    private static final String HEALTH = "java.method:com.acme.client.ReportsApi#health()";
    private static final String DOWNLOAD = "java.method:com.acme.client.ReportsApi#download()";
    private static final String TEST_PING = "java.method:com.acme.it.PingApi#ping()";
    private static final String LOCATOR = "java.method:com.acme.client.ReportsApi#locator(String)";

    private static final String API_SOURCE = """
            package com.acme.client;

            import feign.Param;
            import feign.RequestLine;

            public interface ReportsApi {

              String BASE = "/v1/runreports";

              @RequestLine("GET /v1/runreports/{reportName}?genericResultSet=false")
              String runReport(@Param("reportName") String reportName);

              @RequestLine("DELETE /v1/runreports/{reportName}")
              String deleteReport(@Param("reportName") String reportName);

              @RequestLine("POST /v1/clients")
              String createClient(String body);

              @RequestLine("GET /actuator/health")
              String health();

              @RequestLine("GET /v1/clients/downloadtemplate")
              String download();

              @RequestLine("GET " + BASE + "/{reportName}")
              String concatenated(@Param("reportName") String reportName);

              @RequestLine("PUT /v1/runreports/{reportName}/sections")
              String locator(@Param("reportName") String reportName);
            }
            """;

    @TempDir
    static Path projectRoot;

    private static RetrievalService service;
    private static GraphSnapshot snapshot;

    @BeforeAll
    static void indexFixture() throws Exception {
        write(MAIN + "com/acme/api/RunReportsResource.java", """
                package com.acme.api;

                import jakarta.ws.rs.GET;
                import jakarta.ws.rs.Path;
                import jakarta.ws.rs.PathParam;

                @Path("/v1/runreports")
                public class RunReportsResource {
                  @GET
                  @Path("{reportName}")
                  public String runReport(@PathParam("reportName") String name) {
                    return name;
                  }

                  // a sub-resource locator: @Path and no designator, so not an endpoint (350 FR-015)
                  @Path("{reportName}/sections")
                  public Object sections(@PathParam("reportName") String name) {
                    return name;
                  }
                }
                """);
        write(MAIN + "com/acme/api/ClientsResource.java", """
                package com.acme.api;

                import jakarta.ws.rs.POST;
                import jakarta.ws.rs.Path;

                @Path("/v1/clients")
                public class ClientsResource {
                  @POST
                  public String create(String body) {
                    return body;
                  }
                }
                """);
        write(MAIN + "com/acme/legacy/LegacyClientsResource.java", """
                package com.acme.legacy;

                import jakarta.ws.rs.POST;
                import jakarta.ws.rs.Path;

                @Path("v1/clients/")
                public class LegacyClientsResource {
                  @POST
                  public String create(String body) {
                    return body;
                  }
                }
                """);
        write(MAIN + "com/acme/api/BulkImportResource.java", """
                package com.acme.api;

                import jakarta.ws.rs.GET;
                import jakarta.ws.rs.Path;
                import jakarta.ws.rs.PathParam;

                @Path("/v1/{entityPath}/downloadtemplate")
                public class BulkImportResource {
                  @GET
                  public String template(@PathParam("entityPath") String entityPath) {
                    return entityPath;
                  }
                }
                """);
        write(MAIN + "com/acme/web/PingController.java", """
                package com.acme.web;

                import org.springframework.web.bind.annotation.GetMapping;
                import org.springframework.web.bind.annotation.RestController;

                @RestController
                public class PingController {
                  @GetMapping("/api/ping")
                  public String ping() {
                    return "pong";
                  }
                }
                """);
        write(API_PATH, API_SOURCE);
        write(TEST + "com/acme/it/PingApi.java", """
                package com.acme.it;

                import feign.RequestLine;

                interface PingApi {
                  @RequestLine("GET /api/ping")
                  String ping();
                }
                """);
        service = RetrievalRuntimeFactory.localDefault().create(projectRoot);
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        int code = JavaRetrievalCli.execute(new String[]{"index", projectRoot.toString(), "--format", "json"},
                new RetrievalCliFacade(service), new PrintStream(new ByteArrayOutputStream(), true,
                        StandardCharsets.UTF_8),
                new PrintStream(err, true, StandardCharsets.UTF_8));
        assertThat(code).as(err.toString(StandardCharsets.UTF_8)).isZero();
        snapshot = new GraphSnapshotStore().load(IndexingCoordinator.graphSnapshotPath(projectRoot));
    }

    @Test
    void theFeignLinkSetIsExactOnRealPluginOutput() {
        Artifact reports = endpoint("jaxrs.endpoint", "com.acme.api.RunReportsResource");
        Artifact clients = endpoint("jaxrs.endpoint", "com.acme.api.ClientsResource");
        Artifact legacy = endpoint("jaxrs.endpoint", "com.acme.legacy.LegacyClientsResource");
        Artifact ping = endpoint("spring.endpoint", "com.acme.web.PingController");

        // Every site is accounted for: the verb mismatch, the actuator path, the literal-vs-template download
        // and the non-literal line mint nothing; the ambiguous POST links to both resources; the test-root
        // client (a plain, non-bean interface under src/test/java) links to the Spring endpoint.
        assertThat(feignLinks()).extracting(Link::sourceId, Link::targetId).containsExactlyInAnyOrder(
                tuple(RUN_REPORT, reports.id()),
                tuple(CREATE_CLIENT, clients.id()),
                tuple(CREATE_CLIENT, legacy.id()),
                tuple(TEST_PING, ping.id()));
        assertThat(feignLinks()).extracting(Link::sourceId)
                .doesNotContain(WRONG_VERB, HEALTH, DOWNLOAD, LOCATOR);
    }

    @Test
    void userStory1Scenario1IsPinnedExactly() {
        Artifact reports = endpoint("jaxrs.endpoint", "com.acme.api.RunReportsResource");
        Link link = feignLinks().stream().filter(l -> l.sourceId().equals(RUN_REPORT)).findFirst().orElseThrow();

        assertThat(link.id()).isEqualTo(RUN_REPORT + ":feign.http.invokes:" + reports.id());
        assertThat(link.targetId()).isEqualTo(reports.id());
        assertThat(link.confidence()).isEqualTo(Confidence.INFERRED);
        // The persisted link also carries the core-stamped architecturalRole; the three extractor fields are
        // pinned exactly and nothing else is allowed in.
        Map<String, Object> fields = new java.util.LinkedHashMap<>(link.fields());
        fields.remove("architecturalRole");
        assertThat(fields).isEqualTo(Map.of(
                "verb", "GET",
                "clientPath", "/v1/runreports/{reportName}?genericResultSet=false",
                "matchedPattern", "/v1/runreports/{reportName}"));
        assertThat(link.evidence()).singleElement().satisfies(evidence -> {
            assertThat(evidence.sourcePath()).isEqualTo(API_PATH);
            assertThat(evidence.lineStart()).isEqualTo(lineOf("GET /v1/runreports/{reportName}?"));
            assertThat(evidence.lineEnd()).isEqualTo(lineOf("GET /v1/runreports/{reportName}?"));
            assertThat(evidence.producer()).isEqualTo("spring-beans");
            assertThat(evidence.precision()).isEqualTo(EvidencePrecision.EXACT_RANGE);
        });
    }

    @Test
    void realJaxrsOutputStoresUppercaseVerbs() {
        Artifact reports = endpoint("jaxrs.endpoint", "com.acme.api.RunReportsResource");
        Artifact clients = endpoint("jaxrs.endpoint", "com.acme.api.ClientsResource");

        assertThat(reports.fields().get("httpMethods")).isEqualTo(List.of("GET"));
        assertThat(reports.fields().get("derivedHttpMethods")).isEqualTo(List.of("HEAD"));
        assertThat(clients.fields().get("httpMethods")).isEqualTo(List.of("POST"));
        assertThat(endpoint("spring.endpoint", "com.acme.web.PingController").fields().get("httpMethods"))
                .isEqualTo(List.of("GET"));
    }

    /**
     * The verb rule is kind-blind (367 R-2): an empty {@code httpMethods} accepts every verb. That is safe for
     * JAX-RS only because its producer never mints an endpoint with empty verbs; a locator is not an endpoint.
     * Pinned here on real output, with a PUT request line aimed at the locator's path as the witness.
     */
    @Test
    void realJaxrsOutputNeverMintsEmptyVerbsSoTheLocatorPathLinksNothing() {
        List<Artifact> jaxrs = StreamSupport.stream(snapshot.artifacts().spliterator(), false)
                .filter(a -> "jaxrs.endpoint".equals(a.kind()))
                .toList();

        assertThat(jaxrs).hasSize(4).allSatisfy(endpoint ->
                assertThat((List<?>) endpoint.fields().get("httpMethods")).as(endpoint.id()).isNotEmpty());
        assertThat(jaxrs).extracting(Artifact::id).noneMatch(id -> id.contains("#sections("));
        // Anti-vacuity: the witness site HAS its java.method, so "no link" is the verb/endpoint rule, not RC-003.
        assertThat(StreamSupport.stream(snapshot.artifacts().spliterator(), false).map(Artifact::id))
                .contains(LOCATOR);
        assertThat(feignLinks()).extracting(Link::sourceId).doesNotContain(LOCATOR);
    }

    @Test
    void bothDiagnosticsReachTheIndexManifest() {
        IndexingManifest manifest = new IndexingManifestStore()
                .load(IndexingCoordinator.manifestPath(projectRoot)).orElseThrow();
        List<Diagnostic> spring = manifest.pluginStatuses().stream()
                .filter(status -> "spring-beans".equals(status.pluginId()))
                .map(PluginStatus::diagnostics)
                .flatMap(List::stream)
                .toList();

        assertThat(spring).filteredOn(d -> d.code().equals("feign.http.invokes_ambiguous"))
                .singleElement().satisfies(d -> assertThat(d.details().get("sourceId")).isEqualTo(CREATE_CLIENT));
        assertThat(spring).filteredOn(d -> d.code().equals("feign.request_line_not_literal"))
                .singleElement().satisfies(d -> {
                    assertThat(d.details().get("method")).isEqualTo("com.acme.client.ReportsApi#concatenated");
                    assertThat(d.sourceLocation()).isEqualTo(API_PATH);
                });
    }

    @Test
    void traverseCrossesTheLinkWithEqualPayloadsOnMcpAndCli() {
        Artifact reports = endpoint("jaxrs.endpoint", "com.acme.api.RunReportsResource");
        String cli = cli("traverse", RUN_REPORT, reports.id(), "--link-types", "feign.http.invokes",
                "--format", "json");
        RetrievalService.TraverseResult mcpResult = new McpRetrievalFacade(service).traverse(new TraverseQuery(
                RUN_REPORT, reports.id(), RetrievalService.TRAVERSE_DEFAULT_MAX_DEPTH,
                RetrievalService.TRAVERSE_DEFAULT_MAX_PATHS, Set.of("feign.http.invokes"),
                TraverseDirection.FORWARD, false));
        String mcp = ResponseJson.toJson(TraverseRenderer.toPayload(mcpResult,
                new RetrievalCliFacade(service).edgeTypeRegistry()));

        assertThat(cli).isEqualTo(mcp);
        // Non-vacuous on its own: an empty traversal is also equal on both surfaces.
        assertThat(mcpResult.paths()).singleElement().satisfies(path -> {
            assertThat(path.artifactIds()).containsExactly(RUN_REPORT, reports.id());
            assertThat(path.linkTypes()).containsExactly("feign.http.invokes");
        });
        assertThat(cli).contains("Feign request line GET /v1/runreports/{reportName}?genericResultSet=false");
    }

    @Test
    void impactOnTheEndpointReturnsTheClientMethodOverTheFeignLink() {
        Artifact ping = endpoint("spring.endpoint", "com.acme.web.PingController");
        ImpactResult result = new ImpactTool(new McpRetrievalFacade(service))
                .handle(Map.of("artifactId", ping.id()));

        assertThat(result.impacted()).filteredOn(hop -> hop.artifactId().equals(TEST_PING))
                .singleElement().satisfies(hop -> {
                    assertThat(hop.linkType()).isEqualTo("feign.http.invokes");
                    assertThat(hop.hopDistance()).isEqualTo(1);
                    assertThat(hop.confidence()).isEqualTo(Confidence.INFERRED);
                });
        assertThat(result.impacted()).extracting(ImpactHop::artifactId).doesNotContain(HEALTH);
    }

    // ===== helpers =====

    private static List<Link> feignLinks() {
        return StreamSupport.stream(snapshot.linksUnboundedScan().spliterator(), false)
                .filter(link -> "feign.http.invokes".equals(link.type()))
                .toList();
    }

    private static Artifact endpoint(String kind, String handlerType) {
        List<Artifact> matches = StreamSupport.stream(snapshot.artifacts().spliterator(), false)
                .filter(a -> kind.equals(a.kind()))
                .filter(a -> handlerType.equals(a.fields().get("handlerType")))
                .toList();
        assertThat(matches).as(kind + " " + handlerType).hasSize(1);
        return matches.getFirst();
    }

    private static int lineOf(String needle) {
        String[] lines = API_SOURCE.split("\n", -1);
        for (int i = 0; i < lines.length; i++) {
            if (lines[i].contains(needle)) {
                return i + 1;
            }
        }
        throw new AssertionError("needle not in fixture: " + needle);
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
