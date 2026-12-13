package contract;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.AgentNavigationResponse;
import io.effective.retrieval.core.api.model.QueryGrounding;
import io.effective.retrieval.core.api.model.QueryGuardBounds;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.core.runtime.service.Bm25SuppressionPolicy;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 384: the three envelope properties that are easy to state and easy to leave unasserted —
 * grounding fidelity (RC-003), cursor continuation under reduction (FR-009/FR-010), and one index
 * query per request (SC-005, which is what makes FR-012's refusal of fusion a fact rather than a
 * comment).
 */
class QueryGuardEnvelopeAndPagingTest {

    @TempDir
    Path projectRoot;

    private static final String LONG_QUERY = QueryGuardBaselineFixture.overThresholdQuery();

    private static RetrievalControls mode(String queryMode) {
        return QueryGuardBaselineFixture.controls().withQueryMode(queryMode);
    }

    // ------------------------------------------------------------------ RC-003: grounding fidelity

    @Test
    void groundingDescribesTheEXECUTEDQueryNotTheCallersQuery() {
        // A DIFFERENT failure from the round-trip test: that one catches the tool ranking for one
        // query while reporting another; this catches it GROUNDING one query while executing another.
        // queryGrounding is built from whatever the read model received, so siting the guard above the
        // read model makes this true — but "makes it true by construction" is precisely the kind of
        // claim that stops being true when someone moves the call.
        RetrievalService service = QueryGuardBaselineFixture.fixtureService(projectRoot);
        // Grounding speaks only when NOT ONE distinctive token is present in the index
        // (AgentSearchReadModel:1089 returns null on the first hit), so the fixture query must be
        // built entirely from vocabulary the ten-artifact index does not hold. That also means the
        // page is empty — which is correct and deliberate: 369 made grounding a query-by-vocabulary
        // fact precisely so it survives a zero-row response.
        StringBuilder b = new StringBuilder("PharmacyDispenseService fails on dispense\n");
        while (b.codePointCount(0, b.length()) <= QueryGuardBounds.THRESHOLD) {
            b.append("PharmacyDispenseService ZzzUnknownWidget QqqMissingThing .dispenseNow( ");
        }
        String query = b.toString();
        AgentNavigationResponse<RankedResult> response =
                service.searchArtifactsForAgent(query, null, null, mode("auto"));

        QueryGrounding grounding = response.queryGrounding();
        // NO conditional skip. An earlier version returned early when grounding was silent, which
        // meant the assertion below could stop running the moment the guard changed what it fed the
        // read model — a test that disables itself under exactly the regression it exists to catch.
        // If this query stops producing grounding, the fixture must be changed deliberately, and the
        // failure here is how that gets noticed.
        assertThat(grounding)
                .as("this fixture is chosen to ground; a silent grounding means the fixture drifted, "
                        + "not that the claim is untestable")
                .isNotNull();
        var executedTokens = new Bm25SuppressionPolicy()
                .distinctiveQueryTokens(response.queryReduction().executedQuery());
        assertThat(grounding.checkedTokens())
                .as("the tokens reported as checked must be the EXECUTED query's, not the caller's")
                .containsExactlyInAnyOrderElementsOf(executedTokens);
        // NO "and the two are different" clause here. One was added and removed: written as
        // `List.isNotEqualTo(Set)` it was a tautology (AbstractList.equals is false for any
        // non-List), and typed correctly it is FALSE — the executed query is assembled from the
        // caller's own vocabulary, so the two distinct-token SETS are identical element for element.
        // Length does not imply set difference. The assertion above is the one carrying this test,
        // and the discriminating signal is the executed STRING, asserted next.
        assertThat(response.queryReduction().executedQuery())
                .as("the executed text is genuinely shorter than what the caller sent")
                .isNotEqualTo(query)
                .hasSizeLessThan(query.length());
    }

    // ------------------------------------------------------------------ FR-009/FR-010: paging

    @Test
    void pageTwoOfAGuardedSearchContinuesTheSameExecutedQuery() {
        RetrievalService service = QueryGuardBaselineFixture.fixtureService(projectRoot);
        RetrievalControls paged = mode("auto").withMaxResults(2);

        AgentNavigationResponse<RankedResult> page1 =
                service.searchArtifactsForAgent(LONG_QUERY, null, null, paged);
        assertThat(page1.pageInfo().hasMore()).isTrue();
        String cursor = page1.pageInfo().cursor();
        assertThat(cursor).isNotNull();

        AgentNavigationResponse<RankedResult> page2 =
                service.searchArtifactsForAgent(LONG_QUERY, null, null, paged, cursor);

        assertThat(page2.diagnostics())
                .as("the cursor is fingerprinted over the EXECUTED query, so it validates on page 2")
                .doesNotContain("search.cursor_parameter_mismatch");
        assertThat(ids(page2)).isNotEmpty().doesNotContainAnyElementsOf(ids(page1));
        assertThat(page2.queryReduction())
                .as("and page 2 reports the same reduction, because it ran the same reduced query")
                .isEqualTo(page1.queryReduction());
    }

    @Test
    void anOverThresholdCursorDoesNotResumeUnderTheOtherMode() {
        // FR-010, on a query that RETURNS ROWS under both modes, so the mismatch path itself is
        // observable. The first version of this test used the 4,000-code-point query, where
        // `verbatim` throws: a throw does prove the caller did not silently receive page 2 of a
        // different ranking, but it can also HIDE a fingerprint still keyed off the caller's string.
        // A 1,001-code-point query is over the threshold and under the automaton ceiling, so the
        // diagnostic can be asserted directly — in both directions.
        RetrievalService service = QueryGuardBaselineFixture.fixtureService(projectRoot);
        String query = QueryGuardBaselineFixture.overThresholdNonThrowingQuery();
        RetrievalControls paged = mode("auto").withMaxResults(2);

        String autoCursor = service.searchArtifactsForAgent(query, null, null, paged)
                .pageInfo().cursor();
        assertThat(autoCursor).as("the guarded page must be resumable at all").isNotNull();
        assertThat(service.searchArtifactsForAgent(query, null, null,
                        paged.withQueryMode("verbatim"), autoCursor).diagnostics())
                .as("auto -> verbatim: the executed query changes, so the cursor must be refused")
                .contains("search.cursor_parameter_mismatch");

        String verbatimCursor = service.searchArtifactsForAgent(query, null, null,
                paged.withQueryMode("verbatim")).pageInfo().cursor();
        assertThat(verbatimCursor).isNotNull();
        assertThat(service.searchArtifactsForAgent(query, null, null, paged, verbatimCursor)
                        .diagnostics())
                .as("verbatim -> auto: the reverse direction, which the first version omitted")
                .contains("search.cursor_parameter_mismatch");
    }

    @Test
    void bothModesRankIdenticallyWhenTheGuardCannotChangeTheQuery() {
        // SC-004's verbatim ranking clause, which the throwing query could never exercise. On a
        // BELOW-threshold query the two modes execute identical text, so identical rows are the
        // contract — and this is the positive control for the mismatch test above: if the cursor
        // were keyed off the mode rather than the executed query, this pair would diverge too.
        RetrievalService service = QueryGuardBaselineFixture.fixtureService(projectRoot);
        assertThat(ids(service.searchArtifactsForAgent("OrderService", null, null, mode("verbatim"))))
                .isEqualTo(ids(service.searchArtifactsForAgent("OrderService", null, null, mode("auto"))));
    }

    @Test
    void aBelowThresholdCursorResumesUnderEitherModeBecauseTheExecutedQueryIsIdentical() {
        // The complementary half, and the reason queryMode is deliberately NOT in the cursor
        // fingerprint: forbidding this would break SC-002's "verbatim is byte-identical for EVERY
        // query" guarantee to prevent a resume that returns exactly the right rows.
        RetrievalService service = QueryGuardBaselineFixture.fixtureService(projectRoot);
        RetrievalControls paged = mode("auto").withMaxResults(2);

        AgentNavigationResponse<RankedResult> page1 =
                service.searchArtifactsForAgent("OrderService", null, null, paged);
        String cursor = page1.pageInfo().cursor();
        assertThat(cursor).isNotNull();

        AgentNavigationResponse<RankedResult> underAuto =
                service.searchArtifactsForAgent("OrderService", null, null, paged, cursor);
        AgentNavigationResponse<RankedResult> underVerbatim = service.searchArtifactsForAgent(
                "OrderService", null, null, paged.withQueryMode("verbatim"), cursor);

        assertThat(ids(underVerbatim)).isEqualTo(ids(underAuto));
        assertThat(underVerbatim.diagnostics()).doesNotContain("search.cursor_parameter_mismatch");
    }

    // ------------------------------------------------------------------ SC-005: one index query

    @Test
    void aGuardedRequestIssuesExactlyOneIndexQuery() {
        // The RRF/fusion sabotage. Without this counter FR-012's refusal is a comment: an
        // implementation that quietly issued three searches and fused them would pass every other
        // assertion in this feature, including the recall gate, while tripling the cost.
        AtomicInteger searches = new AtomicInteger();
        LuceneArtifactSearch counting = new LuceneArtifactSearch() {
            @Override
            public synchronized List<RankedResult> searchCandidates(String query, String kindFilter,
                                                                    String moduleFilter,
                                                                    RetrievalControls controls) {
                searches.incrementAndGet();
                return super.searchCandidates(query, kindFilter, moduleFilter, controls);
            }
        };
        counting.index(QueryGuardBaselineFixture.artifacts(), QueryGuardBaselineFixture.GENERATION);
        RetrievalService service = new RetrievalService(null, counting, new GraphTraversalService(),
                new GraphSnapshotStore(), new IndexingManifestStore(), projectRoot);

        service.searchArtifactsForAgent(LONG_QUERY, null, null, mode("auto"));

        assertThat(searches.get())
                .as("one guarded request, one index query — no fusion, no re-search")
                .isEqualTo(1);
    }

    private static List<String> ids(AgentNavigationResponse<RankedResult> r) {
        return r.data().stream().map(RankedResult::artifactId).toList();
    }
}
