package contract;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

import io.effective.retrieval.core.api.model.AgentNavigationResponse;
import io.effective.retrieval.core.api.model.QueryGuardBounds;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.api.model.SearchDiagnosticCodes;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 392 (T014, US2, FR-001/FR-002/FR-008, SC-004, SC-005, SC-011): the ceiling is strict,
 * counts code points, sits BEFORE the blank check, and leaves a {@code null} query on the path it
 * already had.
 *
 * <p>Half of these cannot go red on the unmodified tree (a served query is served today too). Each
 * of those names the TQ-006 sabotage it catches instead (letters below are TQ-006's, not a local
 * scheme): the exactly-at-ceiling tests catch (c) {@code >=}; the supplementary-plane test catches
 * (d) UTF-16 counting; the null test catches a null-unsafe check (no TQ-006 letter). The
 * one-over and blank-over tests are red on HEAD (T015) and catch (a), (b) and (f).
 */
class QueryCeilingBoundaryTest {

    private static final int CEILING = QueryGuardBounds.CEILING;
    private static final String CODE = SearchDiagnosticCodes.QUERY_CEILING_EXCEEDED;
    private static final String EMPTY = SearchDiagnosticCodes.EMPTY_QUERY_NO_ENUMERATION;

    @TempDir
    Path projectRoot;

    private AgentNavigationResponse<RankedResult> search(String query) {
        RetrievalService service = QueryGuardBaselineFixture.fixtureService(projectRoot);
        RetrievalControls controls = QueryGuardBaselineFixture.controls().withQueryMode("auto");
        return service.searchArtifactsForAgent(query, null, null, controls, null, false, false, false);
    }

    private static void assertServed(AgentNavigationResponse<RankedResult> response) {
        assertThat(response.diagnostics()).doesNotContain(CODE);
        assertThat(response.refinementHints()).noneMatch(h -> CODE.equals(h.reason()));
    }

    @Test
    void exactlyTheCeilingIsServed() {
        // TQ-006 (c): catches `>=`. The query is 25,000 code points of fixture names, so it is reduced by the
        // guard (it is over THRESHOLD) and served -- not refused.
        String atCeiling = QueryGuardBaselineFixture.ceilingQuery(CEILING);
        assertThat(atCeiling.codePointCount(0, atCeiling.length())).isEqualTo(CEILING);
        AgentNavigationResponse<RankedResult> response = search(atCeiling);
        assertServed(response);
        assertThat(response.queryReduction()).as("over THRESHOLD, so the guard reduced it").isNotNull();
    }

    @Test
    void oneCodePointOverTheCeilingIsRefused() {
        // Red on HEAD; catches TQ-006 (a), (b) and (f).
        AgentNavigationResponse<RankedResult> response =
                search(QueryGuardBaselineFixture.ceilingQuery(CEILING + 1));
        assertThat(response.diagnostics()).containsExactly(CODE);
        assertThat(response.data()).isEmpty();
    }

    @Test
    void theUnitIsCodePointsNotUtf16Units() {
        // TQ-006 (d): catches a UTF-16 count: under the ceiling in code points, over it in UTF-16 units.
        String supplementary = QueryGuardBaselineFixture.supplementaryUnderCeiling(CEILING);
        assertThat(supplementary.codePointCount(0, supplementary.length())).isLessThan(CEILING);
        assertThat(supplementary.length()).isGreaterThan(CEILING);
        assertServed(search(supplementary));
    }

    @Test
    void anOverCeilingBlankQueryMeetsTheCeilingBeforeTheBlankCheck() {
        // Red on HEAD, and the observable that pins the ORDER (SC-005): the read model's empty-query
        // routing would answer this with search.empty_query_no_enumeration; the ceiling must come
        // before it. (It cannot see whether the GUARD scanned the text first -- the guard passes a
        // blank query through unchanged -- so FR-002's no-scan property has no output oracle; see
        // evidence/sabotage.md, sabotage b.)
        AgentNavigationResponse<RankedResult> response = search(" ".repeat(CEILING + 1));
        assertThat(response.diagnostics()).containsExactly(CODE);
        assertThat(response.diagnostics()).doesNotContain(EMPTY);
    }

    @Test
    void anAtCeilingBlankQueryIsStillTheEmptyQuery() {
        // The complement: at the ceiling, the existing empty-query contract, not the code.
        AgentNavigationResponse<RankedResult> response = search(" ".repeat(CEILING));
        assertThat(response.diagnostics()).contains(EMPTY);
        assertThat(response.diagnostics()).doesNotContain(CODE);
    }

    @Test
    void aNullQueryStaysOnTheEmptyQueryPath() {
        // Catches a null-unsafe check (SC-011).
        assertThatCode(() -> search(null)).doesNotThrowAnyException();
        AgentNavigationResponse<RankedResult> response = search(null);
        assertThat(response.diagnostics()).contains(EMPTY);
        assertThat(response.diagnostics()).doesNotContain(CODE);
    }
}
