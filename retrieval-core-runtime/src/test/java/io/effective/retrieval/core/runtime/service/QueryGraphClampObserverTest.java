package io.effective.retrieval.core.runtime.service;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.GraphQueryDiagnosticCodes;
import io.effective.retrieval.core.runtime.service.RetrievalService.Direction;
import io.effective.retrieval.core.runtime.service.RetrievalService.GraphNodeRef;
import io.effective.retrieval.core.runtime.service.RetrievalService.GraphQueryRequest;
import io.effective.retrieval.core.runtime.service.RetrievalService.GraphQueryResult;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 329 FR-011 — the co-located observer for the three {@code query_graph} bound ceilings.
 *
 * <h2>This is observation RELOCATION, not first proof</h2>
 *
 * Clamping is already observed, by four tests in the downstream {@code retrieval-tests} module
 * ({@code GraphQueryBoundsAndDeterminismTest}, {@code GraphQueryDiagnosticRoleAndFilterTest},
 * {@code GraphQueryEngineSemanticsTest}, {@code GraphQueryRegressionGateTest}). What was measured
 * before this feature is narrower and is the gap this test closes: with {@code clampGraphQuery}
 * disabled so the three ceilings are unenforced and {@code graph_query.clamped} is never emitted,
 * <b>all 3,850 {@code retrieval-core-runtime} tests passed and the module reported BUILD SUCCESS</b>.
 *
 * <p>A <i>total</i> kill of {@code queryGraph} <b>is</b> caught locally — by seven methods across
 * {@code LexicalWalkSurfaceEnumerationTest} and {@code QueryGraphLexicalExclusionTest}. But both test
 * the lexical-exclusion lens, not the arms. So neither "queryGraph is untested" nor "clamping is
 * observed locally" is accurate, and this javadoc says which.
 *
 * <h2>What each ceiling can and cannot assert</h2>
 *
 * Every case pins the named {@code CLAMPED} diagnostic with its {@code parameter}, {@code requested}
 * and {@code ceiling}. The <i>effective bound</i> — proof the clamped value was actually used rather
 * than merely announced — differs per ceiling:
 *
 * <ul>
 *   <li><b>{@code maxDepth}</b> — every returned node sits at depth ≤ 8.</li>
 *   <li><b>{@code limit}</b> — exactly 1000 nodes come back and the result reports truncation by
 *       {@code limit}. This needs a <b>star</b> fixture: a chain cannot reach 1000 nodes within any
 *       in-ceiling depth, so the assertion could never go green on one.</li>
 *   <li><b>{@code budget}</b> — <b>not asserted.</b> {@code budget} caps visited nodes at 100,000,
 *       so observing its enforcement needs a graph larger than that, which is not a unit test.
 *       <b>Accepted residual:</b> an "emit {@code CLAMPED} but still use {@code requested}"
 *       regression on {@code budget} alone would survive this observer. Recorded in the feature's
 *       evidence; do not read this class as pinning all three ceilings' enforcement.</li>
 * </ul>
 *
 * <p>Verified RED for all three cases with {@code clampGraphQuery} returning {@code requested};
 * transcript in {@code specs/329-querygraph-extraction-into/evidence.md}.
 */
class QueryGraphClampObserverTest {

    @TempDir
    Path parent;

    private static GraphQueryRequest request(int maxDepth, int limit, int budget) {
        return new GraphQueryRequest(QueryGraphGolden329Fixture.START, Set.of(), Direction.OUTGOING,
                maxDepth, Map.of(), null, limit, budget);
    }

    private static Diagnostic clamped(GraphQueryResult result, String parameter) {
        return result.diagnostics().stream()
                .filter(d -> GraphQueryDiagnosticCodes.CLAMPED.equals(d.code()))
                .filter(d -> parameter.equals(d.details().get("parameter")))
                .findFirst()
                .orElseThrow(() -> new AssertionError(
                        "no graph_query.clamped diagnostic for parameter '" + parameter
                                + "'; diagnostics were " + result.diagnostics().stream()
                                        .map(Diagnostic::code).toList()));
    }

    @Test
    void maxDepthAboveItsCeilingIsClampedAndTheClampedDepthIsTheOneActuallyWalked() throws IOException {
        // A 12-hop chain: with maxDepth honoured at 99 the walk would reach depth 12.
        RetrievalService service = QueryGraphGolden329Fixture.chain(parent, "clamp-depth", 12);

        GraphQueryResult result = service.queryGraph(request(99, 50, 10_000));

        Diagnostic d = clamped(result, "maxDepth");
        assertThat(d.severity()).isEqualTo(DiagnosticSeverity.INFO);
        assertThat(d.details())
                .containsEntry("parameter", "maxDepth")
                .containsEntry("requested", 99)
                .containsEntry("ceiling", 8);
        assertThat(result.nodes()).extracting(GraphNodeRef::depth)
                .as("the EFFECTIVE bound: nothing deeper than the ceiling was walked. Without this, "
                        + "a regression that emits the diagnostic but still uses `requested` passes")
                .allMatch(depth -> depth <= 8);
        assertThat(result.nodes())
                .as("and the walk really did run — an empty result would satisfy the depth bound "
                        + "vacuously")
                .isNotEmpty();
    }

    @Test
    void limitAboveItsCeilingIsClampedAndOnlyTheCeilingManyNodesComeBack() throws IOException {
        // A STAR of 1100 leaves, all at depth 1. A chain cannot serve this case: maxDepth defaults
        // to 3 for a non-positive value (GraphQueryReadModel.java:151), so a chain reaches three
        // nodes and `size() == 1000` could never hold.
        RetrievalService service = QueryGraphGolden329Fixture.star(parent, "clamp-limit", 1100);

        GraphQueryResult result = service.queryGraph(request(3, 9999, 10_000));

        Diagnostic d = clamped(result, "limit");
        assertThat(d.details())
                .containsEntry("parameter", "limit")
                .containsEntry("requested", 9999)
                .containsEntry("ceiling", 1000);
        assertThat(result.nodes())
                .as("the EFFECTIVE bound: exactly the ceiling many nodes, not the 1100 available")
                .hasSize(1000);
        assertThat(result.truncated())
                .as("and the envelope reports the truncation")
                .isTrue();
        Diagnostic truncated = result.diagnostics().stream()
                .filter(x -> GraphQueryDiagnosticCodes.TRUNCATED.equals(x.code()))
                .findFirst()
                .orElseThrow(() -> new AssertionError("no graph_query.truncated diagnostic"));
        assertThat(truncated.details())
                .as("naming WHICH bound truncated — GraphQueryResult has no truncatedBound accessor, "
                        + "the bound name lives in this details key")
                .containsEntry("bound", "limit");
    }

    @Test
    void budgetAboveItsCeilingIsClampedAndTheDiagnosticIsAllThisObserverCanPin() throws IOException {
        RetrievalService service = QueryGraphGolden329Fixture.star(parent, "clamp-budget", 20);

        GraphQueryResult result = service.queryGraph(request(3, 50, 9_999_999));

        Diagnostic d = clamped(result, "budget");
        assertThat(d.details())
                .containsEntry("parameter", "budget")
                .containsEntry("requested", 9_999_999)
                .containsEntry("ceiling", 100_000);
        // ACCEPTED RESIDUAL, stated here so nobody reads this method as pinning enforcement:
        // budget caps VISITED NODES at 100,000, so an effective-bound assertion needs a graph of
        // more than 100,000 nodes. That is not a unit test, and building one would trade a real gap
        // for a slow one. A regression that emits this diagnostic while still using `requested`
        // would survive this method.
    }
}
