package contract;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.AgentNavigationResponse;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.mcp.render.ResponseFormat;
import io.effective.retrieval.mcp.render.SearchResultsRenderer;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 386 (T022, RC-005): the operator reading plain or markdown CLI output is told the
 * follow-up query they can see is a shortened echo.
 *
 * <p>The JSON surfaces carry {@code omittedQueryCharacters}, but a human running
 * {@code er search --format markdown} never sees that key. Without a line here they would read a
 * truncated command as though it were the command that ran. Feature 384 set the precedent with its
 * "Query reduced" notice for the same reason.
 */
class EnvelopeRendererDisclosureTest {

    @TempDir
    Path projectRoot;

    private String render(String query, ResponseFormat format) {
        RetrievalService service = EnvelopeEchoBaselineFixture.fixtureService(projectRoot);
        AgentNavigationResponse<RankedResult> response = service.searchArtifactsForAgent(
                query, null, null, EnvelopeEchoBaselineFixture.controls("verbatim"));
        return new SearchResultsRenderer(format).render(response);
    }

    @Test
    void aClippedEchoIsDisclosedOnBothHumanFormats() {
        for (ResponseFormat format : new ResponseFormat[] {ResponseFormat.PLAIN, ResponseFormat.MARKDOWN}) {
            String rendered = render(EnvelopeEchoBaselineFixture.queryOf(4000), format);
            assertThat(rendered)
                    .as("format %s must disclose the shortened echo", format)
                    .contains("Follow-up query echo shortened")
                    .contains("character(s) of the executed query were withheld")
                    .contains("names your query symbolically instead");
            assertThat(rendered)
                    .as("and must say plainly that paging still works, since that is the operator's "
                            + "first worry on seeing a truncated command")
                    .contains("pageInfo.cursor");
        }
    }

    @Test
    void anUnclippedSearchReadsExactlyAsItDidBefore() {
        // The other direction, and the one that is easy to skip: a notice that appears when nothing
        // happened is noise on every ordinary search, and would change output for queries this
        // feature is required not to touch.
        for (ResponseFormat format : new ResponseFormat[] {ResponseFormat.PLAIN, ResponseFormat.MARKDOWN}) {
            assertThat(render("OrderService placeOrder invoice", format))
                    .as("format %s must say nothing when nothing was clipped", format)
                    .doesNotContain("Follow-up query echo shortened");
        }
    }
}
