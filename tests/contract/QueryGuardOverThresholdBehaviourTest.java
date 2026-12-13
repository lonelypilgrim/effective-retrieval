package contract;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.effective.retrieval.core.api.model.AgentNavigationResponse;
import io.effective.retrieval.core.api.model.QueryGuardBounds;
import io.effective.retrieval.core.api.model.QueryReduction;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 384 (SC-003 contract clause, US1, US3): the over-threshold query is a MUST-CHANGE control,
 * not a byte-identity one, and its two halves say different things.
 *
 * <p>On the pre-feature build this query does not return a large page — it raises
 * {@code TooComplexToDeterminize} out of {@code LuceneArtifactSearch.probeCandidateQuery}, because the
 * probe compiles the whole query string into one automaton. That is ROADMAP {@code #278}, reproduced
 * here in-process against a ten-artifact fixture with no benchmark corpus involved, and the captured
 * pre-feature baseline recorded the throw rather than bytes.
 *
 * <p>So the guard's contract on this input is sharper than "different bytes":
 * <ul>
 *   <li>under {@code auto} it must RETURN ROWS where the pre-feature build threw;</li>
 *   <li>under {@code verbatim} it must STILL THROW — identically. An escape hatch whose whole purpose
 *       is to change nothing must not quietly fix a previously-failing query, or a caller who asked for
 *       the old behaviour did not get it.</li>
 * </ul>
 */
class QueryGuardOverThresholdBehaviourTest {

    @TempDir
    Path projectRoot;

    private static final String LONG_QUERY = QueryGuardBaselineFixture.overThresholdQuery();

    private RetrievalService service() {
        return QueryGuardBaselineFixture.fixtureService(projectRoot);
    }

    private static RetrievalControls mode(String queryMode) {
        return QueryGuardBaselineFixture.controls().withQueryMode(queryMode);
    }

    @Test
    void theQueryThatThrewPreFeatureNowReturnsTheExpectedFilesUnderAuto() {
        AgentNavigationResponse<RankedResult> response =
                service().searchArtifactsForAgent(LONG_QUERY, null, null, mode(null));

        assertThat(response.data()).isNotEmpty();
        assertThat(response.data().stream().map(RankedResult::artifactId).toList())
                .as("exact ordered artifact IDs, not merely a non-empty list")
                .containsExactly(
                        "java.method:com.example.billing.InvoiceRenderer.renderTotals",
                        "java.method:com.example.orders.OrderService.placeOrder",
                        "java.class:com.example.orders.OrderService",
                        "java.class:com.example.orders.OrderServiceImpl",
                        "java.class:com.example.billing.InvoiceRenderer",
                        "java.class:com.example.orders.OrderController");
    }

    @Test
    void theReductionReportsExactlyWhatWasExecuted() {
        AgentNavigationResponse<RankedResult> response =
                service().searchArtifactsForAgent(LONG_QUERY, null, null, mode("auto"));

        QueryReduction reduction = response.queryReduction();
        assertThat(reduction).isNotNull();
        assertThat(reduction.mode()).isEqualTo("auto");
        assertThat(reduction.reason()).isEqualTo("extracted");
        assertThat(reduction.originalLength())
                .isEqualTo(LONG_QUERY.codePointCount(0, LONG_QUERY.length()));
        assertThat(reduction.executedQuery().codePointCount(0, reduction.executedQuery().length()))
                .isLessThanOrEqualTo(QueryGuardBounds.OUTPUT_CAP);
        // The fixture query has no line break, so its ENTIRE 4,000 code points are the "first line"
        // (FR-003b) and TITLE_BUDGET clips it at 500 before the terms are appended. That is the
        // contract, not an accident: a caller who pastes a report as one unbroken line still gets a
        // bounded query, and the identifiers still keep half of it.
        String executed = reduction.executedQuery();
        assertThat(executed).startsWith("OrderService placeOrder invoice renderTotals ");
        // FEATURE 391 CHANGED THIS ASSERTION, AND THE CHANGE IS THE POINT OF THE FEATURE.
        //
        // Before 391 this ended "Order OrderService placeOrder renderTotals renderTo": TITLE_BUDGET
        // clipped the repeated first line MID-WORD, leaving the fragment "Order" in the executed
        // query. That fragment is ROADMAP #286 gap (c), and this contract test was pinning it as
        // expected behaviour. The title now ends on a whole token, so the fragment is gone.
        //
        // A FACTUAL CORRECTION to the comment 391 replaced, which misattributed the other half:
        // "renderTo" is NOT produced by the title budget. It is a genuine camelCase TERM, because
        // the fixture builds its query with repeatTo(..., 4000) and that cut lands inside
        // "renderTotals", so the input really does end in the identifier "renderTo". The extractor
        // is right to find it, 391 does not remove it, and no guard bound is responsible for it.
        //
        // The trailing "OrderService" is the second half of 391: TYPE_NAME now runs LAST, so the
        // one TYPE_NAME hit trails the two camelCase hits instead of leading them.
        assertThat(executed).endsWith("placeOrder renderTotals renderTo OrderService");
        // Every segment is a whole token from the fixture's own vocabulary. This is what an
        // exact-length assertion cannot say, and it is the property the feature actually adds: a
        // code-point-only cut leaves a fragment that matches none of these.
        // Feature 480 (FR-003): the title is followed by a blank line, so segments split on any whitespace,
        // and exactly one blank line appears: the title-over-body shape the BM25 phase weights.
        assertThat(executed.split("\n\n", -1)).hasSize(2);
        for (String segment : executed.split("\\s+")) {
            assertThat(segment).matches("OrderService|placeOrder|invoice|renderTotals|renderTo");
        }
        assertThat(executed.codePointCount(0, executed.length()))
                .as("bounded, and well under the cap: the title budget is the binding constraint here")
                .isEqualTo(541)   // 480: the blank line is two code points where 391's single space was one
                .isLessThanOrEqualTo(QueryGuardBounds.OUTPUT_CAP);
    }

    @Test
    void reIssuingTheReportedQueryVerbatimReproducesTheSameRanking() {
        // US3 AS1: the reported text is checkable, not decorative. If these disagree, the tool is
        // reporting something other than what it ran.
        RetrievalService service = service();
        AgentNavigationResponse<RankedResult> guarded =
                service.searchArtifactsForAgent(LONG_QUERY, null, null, mode("auto"));
        AgentNavigationResponse<RankedResult> replayed = service.searchArtifactsForAgent(
                guarded.queryReduction().executedQuery(), null, null, mode("verbatim"));

        assertThat(ids(replayed)).isEqualTo(ids(guarded));
        assertThat(replayed.queryReduction()).isNull();
    }

    @Test
    void verbatimNoLongerThrowsBecauseFeature385BoundedTheQueryShape() {
        // SUPERSEDED BY FEATURE 385, deliberately and with the reason recorded here rather than in a
        // commit message. This test used to assert that `verbatim` reproduced the pre-384 outcome
        // "whatever it was", and for this 4,000-code-point query that outcome was
        // TooComplexToDeterminize out of the probe's whole-query wildcard (ROADMAP #278).
        //
        // 384's contract was never "verbatim throws". It was "verbatim changes nothing 384 does" —
        // and the throw was a property of the INDEX layer, which 385 has now fixed for every caller,
        // guarded or not. So the honest successor assertion is that verbatim still applies no query
        // reduction, while the query now returns because the layer below stopped refusing it.
        RetrievalService service = service();
        AgentNavigationResponse<RankedResult> response =
                service.searchArtifactsForAgent(LONG_QUERY, null, null, mode("verbatim"));

        assertThat(response.queryReduction())
                .as("verbatim must still mean 'no reduction' — 385 changed the index layer, not 384")
                .isNull();
        assertThat(response.queryBounds())
                .as("and the reason it now returns must be visible: a bound fired")
                .isNotEmpty();
        assertThat(response.diagnostics())
                .contains(io.effective.retrieval.core.api.model.SearchDiagnosticCodes
                        .QUERY_BOUND_CONTAINS_TIER_SKIPPED);
    }

    @Test
    void anOverThresholdArtifactIdTokenIsNowGuardedBecauseFR006bWasRetired() {
        // A deliberate behaviour change, and the pre-feature baseline for this input was DELETED
        // rather than re-blessed in place: it used to be exempt. The exemption is gone because
        // every version of it that reached far enough to cover this token also covered scheme-less
        // URLs, which the index answers with TooComplexToDeterminize — and bounded to exclude
        // those, it could never fire at all. A real lookup is far below the threshold and is still
        // untouched; this one is 1,000+ code points and is not a lookup anyone makes.
        String longId = QueryGuardBaselineFixture.longArtifactIdToken();
        assertThat(longId.codePointCount(0, longId.length()))
                .isGreaterThan(QueryGuardBounds.THRESHOLD);

        AgentNavigationResponse<RankedResult> response =
                service().searchArtifactsForAgent(longId, null, null, mode("auto"));
        assertThat(response.queryReduction()).isNotNull();
        assertThat(response.queryReduction().reason()).isEqualTo("extracted");

        // And the short form it was written to protect is still untouched, by length alone.
        assertThat(service().searchArtifactsForAgent(
                        "java.class:com.example.orders.OrderController", null, null, mode("auto"))
                .queryReduction()).isNull();
    }

    @Test
    void anUnrecognisedModeIsGuardedBecauseItResolvesToAuto() {
        AgentNavigationResponse<RankedResult> response =
                service().searchArtifactsForAgent(LONG_QUERY, null, null, mode("nonsense"));
        assertThat(response.queryReduction()).isNotNull();
        assertThat(response.queryReduction().mode()).isEqualTo("auto");
    }

    private static List<String> ids(AgentNavigationResponse<RankedResult> r) {
        return r.data().stream().map(RankedResult::artifactId).toList();
    }
}
