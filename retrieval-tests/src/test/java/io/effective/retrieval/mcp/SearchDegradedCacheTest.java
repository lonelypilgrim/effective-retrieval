package io.effective.retrieval.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.tests.fixtures.DegradedIndexFixtures;
import io.effective.retrieval.tests.fixtures.DegradedIndexFixtures.Kind;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 533 (T011, FR-010): a MADD-deferred degraded search, read back through {@code read_cached_result},
 * carries the state its original response carried, never live freshness.
 */
class SearchDegradedCacheTest {

    private static final Map<String, Object> QUERY = Map.of("query", "Alpha");

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({"CLEAN,data", "CLEAN,files",
            "EXTRACTION_INCOMPLETE,data", "EXTRACTION_INCOMPLETE,files"})
    void deferredRowSectionsTravelWithTheirOriginalWarnings(Kind kind, String section, @TempDir Path dir)
            throws Exception {
        var reader = DegradedIndexFixtures.prepare(kind, dir).bind();
        try {
            var gateway = McpServerMain.gatewayForTier(true, new McpRetrievalFacade(reader), null);
            var arguments = new java.util.LinkedHashMap<>(QUERY);
            if ("files".equals(section)) {
                arguments.put("groupBy", "file");
            }
            JsonNode direct = ServedReplyFixture.call(gateway, "search_artifacts", arguments).wire();
            assertThat(direct.path(section).size()).isOne();
            arguments.put("deliveryPolicy", "defer");
            var envelope = ServedReplyFixture.call(gateway, "search_artifacts", arguments).wire();
            assertThat(envelope.path("status").asText()).isEqualTo("deferred");
            var slice = ServedReplyFixture.call(gateway, "read_cached_result",
                    Map.of("resultHandle", envelope.path("resultHandle").asText(),
                            "include", java.util.List.of(section))).wire();
            assertThat(slice.get(section)).isEqualTo(direct.get(section));
            assertThat(slice.has("summary")).isFalse();
            if (kind.degraded()) {
                assertThat(slice.path("freshness").asText()).isEqualTo("PARTIAL");
                assertThat(slice.path("degradedCauses").toString())
                        .isEqualTo("[\"index.artifact_extraction_incomplete\"]");
                assertThat(slice.get("degradedCauses")).isEqualTo(direct.get("degradedCauses"));
            } else {
                assertThat(slice.has("freshness")).isFalse();
                assertThat(slice.has("degradedCauses")).isFalse();
            }
        } finally {
            reader.release();
        }
    }

    @Test
    void aDeferredDegradedSearchReadsBackAsTheOriginalAndGoesStaleRatherThanChangeAfterAReindex(@TempDir Path dir)
            throws Exception {
        var prepared = DegradedIndexFixtures.prepare(Kind.COVERAGE_VIOLATION, dir);
        RetrievalService service = prepared.bind();
        try {
            McpToolGateway gateway = McpServerMain.gatewayForTier(true, new McpRetrievalFacade(service), null);
            ServedReplyFixture.Reply direct = ServedReplyFixture.call(gateway, "search_artifacts", QUERY);
            assertThat(direct.wire().path("degradedCauses").get(0).asText()).as("premise")
                    .isEqualTo("index.coverage_violation");

            Map<String, Object> deferred = new java.util.LinkedHashMap<>(QUERY);
            deferred.put("deliveryPolicy", "defer");
            JsonNode envelope = ServedReplyFixture.call(gateway, "search_artifacts", deferred).wire();
            assertThat(envelope.path("status").asText()).as("premise: deferred").isEqualTo("deferred");
            String handle = envelope.path("resultHandle").asText();

            String full = ServedReplyFixture.callText(gateway, "read_cached_result",
                    Map.of("resultHandle", handle, "delivery", "full"));
            assertThat(full).as("read back equals the original, degradedCauses included").isEqualTo(direct.raw());

            service.indexProjectForced(prepared.root());
            JsonNode after = ServedReplyFixture.call(gateway, "read_cached_result",
                    Map.of("resultHandle", handle, "delivery", "full")).wire();
            assertThat(after.path("status").asText()).as("a new generation makes the handle stale").isEqualTo("stale");
            assertThat(after.has("freshness")).isFalse();
            assertThat(after.has("degradedCauses")).isFalse();
        } finally {
            service.release();
        }
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"json", "plain", "markdown"})
    void aPublishBeforeCacheInsertionCannotRelabelTheOriginalPage(String format, @TempDir Path dir)
            throws Exception {
        var prepared = DegradedIndexFixtures.prepare(Kind.CLEAN, dir);
        var reader = prepared.bind();
        try {
            String original = reader.status().artifactGenerationId();
            var gateway = McpServerMain.gatewayForTier(true, new McpRetrievalFacade(reader), null);
            gateway.installAfterCallHook(() -> {
                gateway.installAfterCallHook(null);
                assertThat(reader.indexProjectForced(prepared.root()).artifactGenerationId())
                        .isNotEqualTo(original);
            });
            var envelope = ServedReplyFixture.call(gateway, "search_artifacts",
                    Map.of("query", "Alpha", "deliveryPolicy", "defer", "responseFormat", format)).wire();
            assertThat(envelope.path("snapshotId").asText()).isEqualTo("index:" + original + ":" + original);
            var stale = ServedReplyFixture.call(gateway, "read_cached_result",
                    Map.of("resultHandle", envelope.path("resultHandle").asText(), "delivery", "full")).wire();
            assertThat(stale.path("status").asText()).isEqualTo("stale");
            assertThat(stale.has("data")).isFalse();
        } finally {
            reader.release();
        }
    }

    @Test
    void switchingBindingsWithIdenticalIdsCannotTransferAHandle(@TempDir Path dir) throws Exception {
        var prepared = DegradedIndexFixtures.prepare(Kind.EXTRACTION_INCOMPLETE, dir);
        var reader = prepared.bind();
        var binding = new java.util.concurrent.atomic.AtomicReference<>("original");
        try {
            var facade = new McpRetrievalFacade(reader) {
                @Override public String bindingKey() {
                    return binding.get();
                }
            };
            var gateway = McpServerMain.gatewayForTier(true, facade, null);
            var direct = ServedReplyFixture.call(gateway, "search_artifacts", QUERY);
            gateway.installAfterCallHook(() -> {
                gateway.installAfterCallHook(null);
                binding.set("other");
            });
            var envelope = ServedReplyFixture.call(gateway, "search_artifacts",
                    Map.of("query", "Alpha", "deliveryPolicy", "defer")).wire();
            Map<String, Object> read = Map.of("resultHandle", envelope.path("resultHandle").asText(),
                    "delivery", "full");
            var refused = ServedReplyFixture.call(gateway, "read_cached_result", read).wire();
            assertThat(refused.path("status").asText()).isEqualTo("stale");

            binding.set("original");
            assertThat(ServedReplyFixture.callText(gateway, "read_cached_result", read)).isEqualTo(direct.raw());
        } finally {
            reader.release();
        }
    }
}
