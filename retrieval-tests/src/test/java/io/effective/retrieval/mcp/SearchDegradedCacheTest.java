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
}
