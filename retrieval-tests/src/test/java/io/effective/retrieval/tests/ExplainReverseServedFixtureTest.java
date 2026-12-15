package io.effective.retrieval.tests;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.cli.JavaRetrievalCli;
import io.effective.retrieval.cli.RetrievalCliFacade;
import io.effective.retrieval.core.runtime.context.EvidenceRecord;
import io.effective.retrieval.core.runtime.explain.ExplainRelatedRequest;
import io.effective.retrieval.core.runtime.explain.ProofHop;
import io.effective.retrieval.core.runtime.explain.ProofTrace;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import io.effective.retrieval.core.runtime.schema.EdgeTypeRegistry;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.mcp.McpRetrievalFacade;
import io.effective.retrieval.mcp.render.ExplainRelatedRenderer;
import io.effective.retrieval.mcp.render.ResponseFormat;
import io.effective.retrieval.mcp.tools.ExplainRelatedTool;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 530 (US1, US2, RC-005, SC-006) on REAL plugin output: 529's endpoint, native Feign client and
 * {@code RestTemplate} client, indexed by the shipped plugins. A reverse {@code explain_related} proof from the endpoint
 * back to each client crosses its HTTP link against the link's direction, and serves exactly what the forward proof
 * over that link serves (band, served fields in declared order, evidence) plus {@code reversed: true}, on MCP and CLI
 * byte for byte.
 */
class ExplainReverseServedFixtureTest {

    private static final String ENDPOINT = "spring.endpoint:com.acme.ping.PingController#ping()";
    private static final String FEIGN_CLIENT = "java.method:com.acme.client.PingApi#ping()";
    private static final String REST_CLIENT = "java.method:com.acme.sync.SyncUtils#ping(String)";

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
    void aReverseProofOverTheFeignLinkServesTheForwardHopsFactsAndTheMarker() {
        assertReverseMatchesForward(FEIGN_CLIENT, "feign.http.invokes",
                "{verb=GET, clientPath=/api/system/ping?verbose=true, matchedPattern=/api/system/ping}");
    }

    @Test
    void aReverseProofOverTheSpringLinkServesTheForwardHopsFactsAndTheMarker() {
        assertReverseMatchesForward(REST_CLIENT, "spring.http.invokes",
                "{clientPath=/api/system/ping, matchedPattern=/api/system/ping}");
    }

    @Test
    void cliAndMcpServeTheReverseProofByteForByteInJsonAndMarkdown() {
        ProofTrace trace = explain(ENDPOINT, FEIGN_CLIENT, "reverse");
        String mcpJson = ResponseJson.toJson(ExplainRelatedTool.toPayload(trace, registry()));
        String mcpMarkdown = new ExplainRelatedRenderer(ResponseFormat.MARKDOWN).render(trace).trim();

        String cliJson = cli("explain", ENDPOINT, FEIGN_CLIENT, "--direction", "reverse", "--max-depth", "1",
                "--format", "json");
        String cliMarkdown = cli("explain", ENDPOINT, FEIGN_CLIENT, "--direction", "reverse", "--max-depth", "1",
                "--format", "markdown");

        assertThat(cliJson).isEqualTo(mcpJson).contains("\"targetId\":\"" + FEIGN_CLIENT + "\",\"reversed\":true,");
        assertThat(cliMarkdown).isEqualTo(mcpMarkdown)
                .contains("- " + ENDPOINT + " ← [feign.http.invokes/" + onlyHop(trace).confidence() + "] "
                        + FEIGN_CLIENT);
    }

    @Test
    void onlyTheExplicitlyAllowedCrossPluginRouteCanBeExplained() {
        ExplainRelatedTool tool = new ExplainRelatedTool(new McpRetrievalFacade(service));
        for (String type : List.of("feign.http.invokes", "spring.http.invokes")) {
            ProofTrace trace = (ProofTrace) tool.handle(Map.of("from", ENDPOINT, "to", FEIGN_CLIENT,
                    "direction", "reverse", "maxDepth", 1, "allowedLinkTypes", List.of(type)));
            if (type.startsWith("feign")) {
                ProofHop hop = onlyHop(trace);
                assertThat(hop.reversed()).isTrue();
                assertThat(hop.linkType()).isEqualTo(type);
                assertThat(hop.linkFields()).containsEntry("verb", "GET");
                assertThat(cited(trace, hop)).isNotEmpty().allMatch(row -> row.startsWith(FEIGN_CLIENT + "|"));
            } else {
                assertThat(trace.paths()).isEmpty();
                assertThat(trace.whyNot().message()).contains("allowedLinkTypes");
            }
            String actual = cli("explain", ENDPOINT, FEIGN_CLIENT, "--direction", "reverse",
                    "--max-depth", "1", "--link-types", type, "--format", "json");
            assertThat(actual).isEqualTo(ResponseJson.toJson(ExplainRelatedTool.toPayload(trace, registry())));
        }
    }

    private static void assertReverseMatchesForward(String client, String linkType, String servedFields) {
        ProofTrace reverse = explain(ENDPOINT, client, "reverse");
        ProofTrace forward = explain(client, ENDPOINT, "forward");
        ProofHop back = onlyHop(reverse);
        ProofHop ahead = onlyHop(forward);

        assertThat(back.sourceId()).isEqualTo(ENDPOINT);
        assertThat(back.targetId()).isEqualTo(client);
        assertThat(back.linkType()).isEqualTo(linkType);
        assertThat(back.reversed()).isTrue();
        assertThat(ahead.reversed()).isFalse();
        assertThat(back.confidence()).isEqualTo(ahead.confidence());
        assertThat(String.valueOf(back.linkFields())).isEqualTo(String.valueOf(ahead.linkFields()))
                .isEqualTo(servedFields);
        assertThat(cited(reverse, back)).isNotEmpty().isEqualTo(cited(forward, ahead));
        assertThat(cited(reverse, back)).allSatisfy(line -> assertThat(line).startsWith(client + "|"));
    }

    /** Each cited record without its response-local id, as one comparable line. */
    private static List<String> cited(ProofTrace trace, ProofHop hop) {
        Map<String, EvidenceRecord> byId = trace.evidencePacket().stream()
                .collect(Collectors.toMap(EvidenceRecord::id, Function.identity()));
        return hop.evidenceRefs().stream().map(byId::get)
                .map(r -> String.join("|", r.artifactId(), r.sourcePath(), String.valueOf(r.lineStart()),
                        String.valueOf(r.lineEnd()), r.reason(), r.confidence(), r.producer()))
                .toList();
    }

    private static ProofTrace explain(String from, String to, String direction) {
        return new McpRetrievalFacade(service).explainRelated(
                new ExplainRelatedRequest(from, to, ExplainRelatedRequest.STYLE_PROOF, 3, 1, direction));
    }

    private static ProofHop onlyHop(ProofTrace trace) {
        assertThat(trace.paths()).hasSize(1);
        assertThat(trace.paths().getFirst().hops()).hasSize(1);
        return trace.paths().getFirst().hops().getFirst();
    }

    private static EdgeTypeRegistry registry() {
        return new RetrievalCliFacade(service).edgeTypeRegistry();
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
