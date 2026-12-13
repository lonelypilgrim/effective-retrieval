package contract;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.AgentNavigationResponse;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 386 (T017, FR-009/INV-6): the Refuse clause. Bounding the guidance fields must not cost
 * the caller the ability to page.
 *
 * <p>ROADMAP #279 says plainly: do not delete {@code refinementHints} or {@code continuation},
 * because {@code continuation.followupQuery} is load-bearing for paging. Measurement narrowed that:
 * the field is a SYMBOLIC pointer carrying the literal {@code <pageInfo.cursor>} placeholder, and
 * two pre-existing contract tests already assert it must NOT contain the real cursor. Paging runs on
 * {@code pageInfo.cursor}, which this feature does not touch. This test is what turns that reasoning
 * into evidence.
 */
class EnvelopeCursorWalkTest {

    @TempDir
    Path projectRoot;

    @Test
    void theClipDoesNotChangeWhatACursorWalkReturns() {
        // The claim that is actually about THIS feature. Comparing a 12-row walk against a 100-row
        // single call would test feature 131's cross-window cursor contract instead -- those two
        // windows legitimately produce different orderings, and an earlier draft of this test failed
        // on exactly that, having proved nothing about the echo bound either way.
        //
        // So the comparison is the walk WITH the bounds against the same walk with them OFF. If
        // clipping the guidance fields cost the caller anything about paging, these two lists would
        // differ. Nothing else in the run changes.
        RetrievalService service = EnvelopeEchoBaselineFixture.fixtureService(projectRoot);
        String query = EnvelopeEchoBaselineFixture.queryOf(4000);

        List<String> bounded = walk(service, query);

        List<String> unbounded;
        try {
            for (String boundId : EnvelopeEchoBoundsSeam.allBoundIds()) {
                assertThat(EnvelopeEchoBoundsSeam.disable(boundId))
                        .as("every bound must actually be disabled: the seam accumulates, and a "
                                + "replacing one would leave exactly one bound on")
                        .isTrue();
            }
            assertThat(EnvelopeEchoBoundsSeam.enabledCount()).isZero();
            unbounded = walk(service, query);
        } finally {
            EnvelopeEchoBoundsSeam.enableAll();
        }

        assertThat(bounded)
                .as("the echo bound must not change one row of a cursor walk")
                .containsExactlyElementsOf(unbounded);
        assertThat(bounded).doesNotHaveDuplicates();
        assertThat(bounded.size())
                .as("the walk must actually have crossed more than one page")
                .isGreaterThan(PAGE);
    }

    private static final int PAGE = 12;

    /** Walks every page at a small window, asserting the pointer survives the clip on each one. */
    private List<String> walk(RetrievalService service, String query) {
        RetrievalControls paged = new RetrievalControls(0.0, PAGE, 10_000_000, 8, 8, 200,
                true, java.util.Set.of(), java.util.Set.of()).withQueryMode("verbatim");
        List<String> walked = new ArrayList<>();
        String cursor = null;
        for (int page = 0; page < 200; page++) {
            AgentNavigationResponse<RankedResult> response =
                    service.searchArtifactsForAgent(query, null, null, paged, cursor);
            walked.addAll(ids(response));
            if (response.continuation() == null || !response.continuation().hasMore()) {
                break;
            }
            assertThat(response.continuation().followupQuery())
                    .as("the pointer must survive on every page, not only the first")
                    .contains("--cursor").contains("pageInfo.cursor");
            cursor = response.pageInfo().cursor();
            assertThat(cursor)
                    .as("paging runs on pageInfo.cursor, which this feature must not touch")
                    .isNotBlank();
        }
        return walked;
    }

    @Test
    void theClippedPointerStillNeverContainsTheRealCursorValue() {
        // The invariant two pre-386 contract tests already assert, re-checked under a CLIPPED
        // followupQuery: clipping must remove echoed query text and nothing else.
        RetrievalService service = EnvelopeEchoBaselineFixture.fixtureService(projectRoot);
        AgentNavigationResponse<RankedResult> response = service.searchArtifactsForAgent(
                EnvelopeEchoBaselineFixture.queryOf(4000), null, null,
                EnvelopeEchoBaselineFixture.controls("verbatim"));

        assertThat(response.continuation()).isNotNull();
        assertThat(response.continuation().omittedQueryCharacters())
                .as("this query must actually be clipped, or the test proves nothing")
                .isNotNull();
        assertThat(response.continuation().followupQuery())
                .doesNotContain(response.continuation().cursor());
    }

    private static List<String> ids(AgentNavigationResponse<RankedResult> r) {
        return r.data().stream().map(RankedResult::artifactId).toList();
    }
}
