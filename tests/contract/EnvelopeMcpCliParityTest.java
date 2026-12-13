package contract;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.cli.RetrievalCliFacade;
import io.effective.retrieval.core.api.model.AgentNavigationResponse;
import io.effective.retrieval.core.api.model.DetailLevel;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.mcp.McpRetrievalFacade;
import io.effective.retrieval.mcp.tools.SearchArtifactsTool;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 386 (T019, RC-003, Constitution Principle V): MCP and CLI clip identically.
 *
 * <p>Driven through the TWO FACADES, not through the service twice. That distinction is the test: a
 * clip sited per surface would reduce on one path and not the other, and a version that called
 * {@code service.searchArtifactsForAgent} twice would compare the same path with itself and pass
 * under exactly the divergence it exists to catch. Feature 384's parity test records that its first
 * draft did precisely that.
 */
class EnvelopeMcpCliParityTest {

    @TempDir
    Path projectRoot;

    private static final String LONG_QUERY = EnvelopeEchoBaselineFixture.queryOf(4000);

    @Test
    void bothSurfacesClipTheSameTextAndReportTheSameOmissions() {
        RetrievalService service = EnvelopeEchoBaselineFixture.fixtureService(projectRoot);
        McpRetrievalFacade mcpFacade = new McpRetrievalFacade(service);
        RetrievalCliFacade cliFacade = new RetrievalCliFacade(service);

        AgentNavigationResponse<RankedResult> mcp =
                new SearchArtifactsTool(mcpFacade).handle(toolArgs());
        AgentNavigationResponse<RankedResult> cli = cliFacade.searchForAgent(
                LONG_QUERY, null, null, EnvelopeEchoBaselineFixture.controls("verbatim"));

        assertThat(ids(cli)).isEqualTo(ids(mcp));
        assertThat(mcp.continuation().omittedQueryCharacters())
                .as("the query must actually be clipped, or parity is asserted over nothing")
                .isNotNull();
        assertThat(cli.continuation().omittedQueryCharacters())
                .isEqualTo(mcp.continuation().omittedQueryCharacters());
        assertThat(cli.continuation().followupQuery())
                .isEqualTo(mcp.continuation().followupQuery());
    }

    @Test
    void theOmissionKeyReachesTheWireAndCarriesTheSameValue() {
        // The in-JVM record agreeing is not the contract; the SERIALIZED payload is. Feature 385's
        // final review found exactly this gap -- a reporting requirement that read as met because
        // every test inspected the object the production code had just built, while the tool never
        // wrote the key at all.
        RetrievalService service = EnvelopeEchoBaselineFixture.fixtureService(projectRoot);
        AgentNavigationResponse<RankedResult> response =
                new SearchArtifactsTool(new McpRetrievalFacade(service)).handle(toolArgs());
        // SERIALIZED, not the map. The earlier version's own comment said the wire is the contract
        // and then asserted containsKey on the in-memory map -- so a regression in the compaction
        // layer that dropped the key would have gone unseen. ResponseJson.compact() runs between the
        // two, and it is the thing that decides whether a key survives.
        String json = io.effective.retrieval.core.runtime.output.ResponseJson.toJson(
                SearchArtifactsTool.toPayload(response, DetailLevel.STANDARD));
        assertThat(json).contains("\"omittedQueryCharacters\"");

        // The expected value is derived from the INPUT, not read back from what production just
        // computed. The echo is all-or-nothing, so the whole query was withheld.
        int expected = LONG_QUERY.codePointCount(0, LONG_QUERY.length());
        assertThat(json).contains("\"omittedQueryCharacters\":" + expected);
    }

    @Test
    void anUnclippedResponseOmitsTheKeyEntirelyOnBothSurfaces() {
        RetrievalService service = EnvelopeEchoBaselineFixture.fixtureService(projectRoot);
        AgentNavigationResponse<RankedResult> response = new SearchArtifactsTool(
                new McpRetrievalFacade(service)).handle(Map.of("query", "OrderService",
                        "maxResults", 100, "maxResponseSize", 10_000_000, "minScore", 0.0,
                        "queryMode", "verbatim"));
        assertThat(response.continuation().omittedQueryCharacters()).isNull();

        // And the serializer strips it, so an unclipped payload is byte-for-byte what it always was.
        String json = io.effective.retrieval.core.runtime.output.ResponseJson.toJson(
                SearchArtifactsTool.toPayload(response, DetailLevel.STANDARD));
        assertThat(json).doesNotContain("omittedQueryCharacters");
    }

    private static Map<String, Object> toolArgs() {
        return Map.of("query", LONG_QUERY, "maxResults", 100, "maxResponseSize", 10_000_000,
                "minScore", 0.0, "queryMode", "verbatim");
    }

    private static List<String> ids(AgentNavigationResponse<RankedResult> r) {
        return r.data().stream().map(RankedResult::artifactId).toList();
    }
}
