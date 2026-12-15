package io.effective.retrieval.mcp;

import static io.effective.retrieval.mcp.ServedReplyCoverageFixture.SUBJECT;
import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import io.effective.retrieval.core.runtime.index.GenerationPublication;
import io.effective.retrieval.core.runtime.index.ImpactPublicationFixture;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CoverageDeliveryTest {
    private static final String TOOL = "get_test_coverage";
    private static final String READ = "read_cached_result";
    private static final Map<String,Object> DEFER = Map.of("artifactId", SUBJECT, "deliveryPolicy", "defer");
    @TempDir Path tmp;

    private McpToolGateway bound(Path root) throws Exception {
        try (var fixture = new ServedReplyCoverageFixture(root)) {
            assertThat(GenerationPublication.inspect(root).servingEpoch()).isNotBlank();
        }
        var factory = RetrievalRuntimeFactory.withPlugins(List.of(ServedReplyCoverageFixture.plugin()));
        var facade = McpRetrievalFacade.withRuntimeFactory(factory);
        facade.switchProject(root);
        return McpServerMain.gatewayForTier(true, facade, factory);
    }

    private static JsonNode call(McpToolGateway gateway, String tool, Map<String,Object> args) throws Exception {
        return ServedReplyFixture.call(gateway, tool, args).wire();
    }

    private static String handle(McpToolGateway gateway) throws Exception {
        var receipt = call(gateway, TOOL, DEFER);
        assertThat(receipt.path("status").asText()).isEqualTo("deferred");
        assertThat(receipt.path("resultHandle").asText()).isNotBlank();
        assertThat(receipt.findValues("cursor")).isEmpty();
        assertThat(receipt.findValues("entries")).isEmpty();
        assertThat(receipt.findValues("returned")).isNotEmpty();
        return receipt.path("resultHandle").asText();
    }

    @Test void receiptAndPartialReadsCannotSkipAnUnreadPage() throws Exception {
        var gateway = bound(tmp);
        var direct = call(gateway, TOOL, Map.of("artifactId", SUBJECT));
        assertThat(direct.path("entries").size()).isEqualTo(100);
        assertThat(direct.toString().length()).isGreaterThan(4096);
        assertThat(call(gateway, TOOL, Map.of("artifactId", SUBJECT, "deliveryPolicy", "direct"))).isEqualTo(direct);
        var token = handle(gateway);
        var cached = gateway.maddContext().cache().peek(token).orElseThrow();
        var live = GenerationPublication.inspect(tmp);
        assertThat(cached.epochGuard().value()).isEqualTo(live.servingEpoch());
        assertThat(cached.bindingKey()).isEqualTo(tmp.toString());
        assertThat(cached.artifactGenerationId()).isEqualTo(live.generation());
        assertThat(cached.graphGenerationId()).isEqualTo(live.generation());
        for (var option : List.of(Map.of("delivery", "summary"), Map.of("include", List.of("pageInfo")),
                Map.of("include", List.of("entries", "pageInfo")), Map.of("maxResponseSize", 4096))) {
            var args = new java.util.HashMap<String,Object>(option);
            args.put("resultHandle", token);
            var refused = call(gateway, READ, args);
            assertThat(refused.path("status").asText()).isEqualTo("test_coverage.delivery_refused");
            assertThat(refused.findValues("cursor")).isEmpty();
            assertThat(refused.findValues("entries")).isEmpty();
            assertThat(refused.toString()).contains("full").hasSizeLessThan(4096);
        }
        for (String mode : List.of("full", "standard")) {
            var read = call(gateway, READ, Map.of("resultHandle", token, "delivery", mode));
            assertThat(read.toString()).isEqualTo(direct.toString());
            String cursor = read.at("/pageInfo/cursor").asText();
            assertThat(cursor).startsWith("cv1.100.");
            var tail = call(gateway, TOOL, Map.of("artifactId", SUBJECT, "cursor", cursor));
            assertThat(tail.path("entries").size()).isOne();
            assertThat(tail.at("/pageInfo/hasMore").asBoolean()).isFalse();
            assertThat(tail.findValues("cursor")).isEmpty();
        }
    }

    @Test void checkingDoesNotBreakAnIssuedCursorOrHandle() throws Exception {
        var gateway = bound(tmp);
        String token = handle(gateway);
        var first = call(gateway, TOOL, Map.of("artifactId", SUBJECT));
        var args = Map.<String,Object>of("artifactId", SUBJECT, "cursor", first.at("/pageInfo/cursor").asText());
        var last = call(gateway, TOOL, args);
        assertThat(last.path("entries").size()).isOne();
        var finish = ImpactPublicationFixture.startCheck(tmp);
        try {
            assertThat(GenerationPublication.inspect(tmp).checking()).isTrue();
            assertThat(call(gateway, TOOL, args)).isEqualTo(last);
            assertThat(call(gateway, TOOL, Map.of("artifactId", SUBJECT))).isEqualTo(first);
            assertThat(call(gateway, READ, Map.of("resultHandle", token))).isEqualTo(first);
        } finally {
            finish.run();
        }
        assertThat(call(gateway, TOOL, args)).isEqualTo(last);
    }

    @Test void boundEmptyExplanationsMatchTheServedSchema() throws Exception {
        var graph = new io.effective.retrieval.graph.snapshot.GraphSnapshotStore()
                .build("g", "g", List.of(), List.of());
        var model = new io.effective.retrieval.core.runtime.coverage.TestCoverageReadModel();
        for (String code : List.of("index.census_missing", "index.honest_zero", "index.coverage_violation",
                "index.coverage_empty_extractor")) {
            var diag = new io.effective.retrieval.core.api.model.Diagnostic(code,
                    io.effective.retrieval.core.api.model.DiagnosticSeverity.WARN, "census detail",
                    List.of(), null, List.of(), "refresh", "g", "index");
            var state = new io.effective.retrieval.core.runtime.coverage.IndexStateSignal("INVALID", List.of(diag));
            var view = model.coverage(graph, SUBJECT, List.of(), state);
            var payload = io.effective.retrieval.mcp.tools.GetTestCoverageTool.toPayload(view);
            var result = McpEntrypointFixture.JSON.readTree(
                    io.effective.retrieval.core.runtime.output.ResponseJson.toJson(payload));
            assertThat(result.path("status").asText()).isEqualTo("ok");
            assertThat(result.findValuesAsText("code")).containsExactly("test_coverage.generation_empty", code);
            assertThat(RecommendationResponseSchemaTest.matches(TOOL, result)).as(code).isTrue();
        }
    }

    @Test void epochChangeInvalidatesCacheAndRacesCannotMintAHandle() throws Exception {
        var gateway = bound(tmp);
        var token = handle(gateway);
        var state = GenerationPublication.inspect(tmp);
        gateway.installAfterCallHook(() -> {
            gateway.installAfterCallHook(null);
            ImpactPublicationFixture.publish(tmp, state.generation());
        });
        assertThat(call(gateway, TOOL, DEFER).path("status").asText()).isEqualTo("ok");
        assertThat(GenerationPublication.inspect(tmp).servingEpoch()).isNotEqualTo(state.servingEpoch());
        for (String mode : List.of("summary", "standard", "full")) {
            var stale = call(gateway, READ, Map.of("resultHandle", token, "delivery", mode));
            assertThat(stale.path("status").asText()).isEqualTo("stale");
            assertThat(stale.findValues("cursor")).isEmpty();
        }
        // This fixture publishes a degraded attempt. It must not produce a new handle either.
        assertThat(GenerationPublication.inspect(tmp).degradedExtraction()).isTrue();
        var survivors = call(gateway, TOOL, DEFER);
        assertThat(survivors.path("status").asText()).isEqualTo("ok");
        assertThat(survivors.path("entries").size()).isEqualTo(100);
        assertThat(survivors.has("resultHandle")).isFalse();
        assertThat(survivors.has("testReferences")).isFalse();
        var tail = call(gateway, TOOL, Map.of("artifactId", SUBJECT,
                "cursor", survivors.at("/pageInfo/cursor").asText()));
        assertThat(tail.path("entries").size()).isOne();
        assertThat(tail.at("/pageInfo/hasMore").asBoolean()).isFalse();
    }

    @Test void missingPublicationReceiptInvalidatesExistingHandlesAndForcesDirectDelivery() throws Exception {
        var gateway = bound(tmp);
        var token = handle(gateway);
        var original = call(gateway, TOOL, Map.of("artifactId", SUBJECT));
        var directory = io.effective.retrieval.core.runtime.index.IndexingCoordinator.workspacePath(tmp);
        Files.move(directory.resolve("index-publication.json"), tmp.resolve("publication-backup"));
        assertThat(GenerationPublication.hasReceipt(tmp)).isFalse();
        assertThat(GenerationPublication.inspect(tmp).generation()).isNotBlank();
        var stale = call(gateway, READ, Map.of("resultHandle", token));
        assertThat(stale.path("status").asText()).isEqualTo("stale");
        assertThat(stale.findValues("cursor")).isEmpty();
        var fallback = call(gateway, TOOL, DEFER);
        assertThat(fallback.has("resultHandle")).isFalse();
        assertThat(fallback).isEqualTo(original);
        assertThat(fallback.at("/pageInfo/cursor").asText()).startsWith("cv1.100.");
    }

    @Test void oversizedDirectReplyCannotExposeAnUnusableContinuation() {
        var descriptor = MaddSeamTestSupport.descriptor(TOOL, 4096);
        var page = Map.of("entries", List.of("x".repeat(5000)), "pageInfo", Map.of("cursor", "skip"));
        var actual = new McpResponseTruncator().enforce(descriptor, page);
        assertThat(actual).isInstanceOf(Map.class);
        var reply = (Map<?,?>) actual;
        assertThat(reply.get("status")).isEqualTo("test_coverage.delivery_refused");
        assertThat(reply.get("message").toString()).contains("full");
        assertThat(reply.toString()).doesNotContain("entries", "cursor", "skip");
    }

    @Test void copiedGenerationAndFailuresStayDirect() throws Exception {
        var a = tmp.resolve("a");
        var b = tmp.resolve("b");
        var gateway = bound(a);
        try (var files = Files.walk(a)) {
            for (Path path : files.toList()) {
                Path target = b.resolve(a.relativize(path));
                if (Files.isDirectory(path)) Files.createDirectories(target);
                else Files.copy(path, target);
            }
        }
        String token = handle(gateway);
        var other = call(gateway, TOOL, Map.of("artifactId", SUBJECT, "projectRoot", b.toString(),
                "deliveryPolicy", "defer"));
        assertThat(other.path("status").asText()).isEqualTo("ok");
        assertThat(other.has("resultHandle")).isFalse();
        assertThat(gateway.maddContext().currentBinding()).isEqualTo(a.toString());
        var read = call(gateway, READ, Map.of("resultHandle", token));
        assertThat(read.at("/pageInfo/cursor").asText()).isNotEqualTo(other.at("/pageInfo/cursor").asText());
        var wrong = call(gateway, TOOL, Map.of("artifactId", SUBJECT, "deliveryPolicy", "defer",
                "cursor", other.at("/pageInfo/cursor").asText()));
        assertThat(wrong.path("status").asText()).isEqualTo("test_coverage.stale_cursor");
        assertThat(wrong.has("resultHandle")).isFalse();
        var unknown = call(gateway, TOOL, Map.of("artifactId", "java.class:absent", "deliveryPolicy", "defer"));
        assertThat(unknown.path("status").asText()).isEqualTo("test_coverage.not_indexed");
        assertThat(unknown.has("resultHandle")).isFalse();
    }

    @Test void missingProducerIdentityCannotUseAmbientBindingEvenAboveAutoThreshold() throws Exception {
        var support = new MaddSeamTestSupport();
        support.register(TOOL, 262144, ignored -> Map.of("status", "ok", "subjectId", SUBJECT,
                "entries", List.of(Map.of("evidence", "x".repeat(40000)))));
        for (String policy : List.of("auto", "defer", "direct")) {
            var result = support.call(TOOL, Map.of("artifactId", SUBJECT, "deliveryPolicy", policy));
            assertThat(result.path("status").asText()).isEqualTo("ok");
            assertThat(result.has("resultHandle")).isFalse();
        }
        assertThat(support.call(TOOL, Map.of("artifactId", SUBJECT)).path("entries").size()).isOne();
    }
}
