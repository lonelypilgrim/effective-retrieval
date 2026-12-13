package contract;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.core.api.model.AgentNavigationResponse;
import io.effective.retrieval.core.api.model.GroupBy;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.core.runtime.shaping.EnvelopeEchoBounds;
import io.effective.retrieval.mcp.McpResponseTruncator;
import io.effective.retrieval.mcp.tools.RenderControls;
import io.effective.retrieval.mcp.tools.SearchArtifactsTool;
import io.effective.retrieval.core.api.model.DetailLevel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 407 (FR-013, T023) — the {@code querySearched} echo bound, pinned on the SERVED bytes.
 *
 * <p>Feature 386 bounded the echo and asserted it on the in-memory payload. ROADMAP #324 asked whether
 * it still holds where an agent reads it: after the gateway and the serializer, which hoists, strips
 * empties and — since 407 — can re-shape the rows. This serves the 386 fixture's 4,000-character query
 * through {@link McpResponseTruncator#enforce} and {@link ResponseJson#toJson}, on both projections,
 * and measures the two carriers the bound names.
 */
class EnvelopeEchoServedBoundTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    @TempDir
    Path projectRoot;

    @Test
    void theServedEchoIsBoundedOnTheFlatPage() throws Exception {
        assertBounded(served(GroupBy.NONE));
    }

    @Test
    void theServedEchoIsBoundedOnTheGroupedPage() throws Exception {
        JsonNode page = served(GroupBy.FILE);
        assertThat(page.has("files")).as("the grouped projection was actually served").isTrue();
        assertBounded(page);
    }

    private static void assertBounded(JsonNode page) throws Exception {
        JsonNode hint = null;
        for (JsonNode entry : page.path("refinementHints")) {
            if ("search.query_expanded".equals(entry.path("reason").asText())) {
                hint = entry;
            }
        }
        assertThat(hint).as("the expansion hint fires on a 4,000-character query").isNotNull();
        JsonNode patch = hint.path("suggestedPatch");
        int querySearchedBytes = JSON.writeValueAsBytes(patch.path("querySearched")).length;
        int hintBytes = JSON.writeValueAsBytes(hint).length;
        assertThat(querySearchedBytes).as("querySearched wire bytes").isLessThanOrEqualTo(EnvelopeEchoBounds.ECHO_BUDGET);
        assertThat(hintBytes).as("the whole search.query_expanded hint, wire bytes")
                .isLessThanOrEqualTo(EnvelopeEchoBounds.ECHO_BUDGET);
        assertThat(patch.path("omittedCount").asInt())
                .as("the bound actually clipped something, or it was asserted over nothing").isPositive();
    }

    private JsonNode served(GroupBy groupBy) throws Exception {
        RetrievalService service = EnvelopeEchoBaselineFixture.fixtureService(projectRoot);
        AgentNavigationResponse<RankedResult> response = service.searchArtifactsForAgent(
                EnvelopeEchoBaselineFixture.queryOf(4000), null, null,
                EnvelopeEchoBaselineFixture.controls("verbatim").withGroupBy(groupBy));
        Object payload = SearchArtifactsTool.toPayload(response,
                new RenderControls(DetailLevel.STANDARD, false, groupBy));
        Object enforced = new McpResponseTruncator().enforce(new SearchArtifactsTool().descriptor(), payload);
        byte[] wire = ResponseJson.toJson(enforced).getBytes(StandardCharsets.UTF_8);
        return JSON.readTree(wire);
    }
}
