package io.effective.retrieval.core.runtime.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 326 FR-010 — {@code traceNodeBudget} must be read through the seam on EVERY call, never
 * captured when the traverse read model is constructed.
 *
 * <h2>Why this guard exists, and why it has to set the budget late</h2>
 *
 * {@code traceNodeBudget} is a mutable field on {@code RetrievalService} with a public fluent
 * setter, {@code withTraceNodeBudget(int)}. Feature 325's composer is cached in a {@code volatile} field and
 * built once; the traverse read model follows the same pattern. If it captured the budget at
 * construction, a {@code withTraceNodeBudget(...)} call made after the first traverse would be
 * silently ignored and the {@code trace.search_budget_exhausted} diagnostic would stop firing.
 *
 * <p><b>The whole suite would still pass.</b> All three existing call sites —
 * {@code PolymorphicUnionIntegrationTest:112}, {@code RetrievalServiceTraverseTest:247} and
 * {@code tests/contract/TracePathBudgetContractTest:67} — set the budget BEFORE the first traverse,
 * where a construction-time capture reads the right value. That is precisely why this test traverses
 * first and sets the budget second: it is the only ordering that can tell the two implementations
 * apart.
 *
 * <p>The diagnostic asserted here is emitted by the traverse path itself — since feature 326 that
 * is {@code TraverseReadModel}, not {@code RetrievalService} — and is not inherited from the
 * trace-path tests, which exercise an independent implementation.
 *
 * <p>Demonstrated RED against a construction-time capture during implementation — see
 * {@code specs/326-graph-traversal-read/evidence.md}. An assertion that has never been shown to
 * fail is not evidence.
 */
class TraceNodeBudgetMutabilityGuardTest {

    @TempDir
    Path projectRoot;

    @Test
    void aBudgetSetAfterTheFirstTraverseIsHonouredBySubsequentTraverses() {
        RetrievalService service = TraverseGolden326Fixture.healthy(projectRoot);

        // First traverse on the generous default budget: the target is reachable, so the search
        // completes and reports no budget diagnostic. This is the call that would build and cache a
        // read model, freezing the budget if the implementation captured it.
        RetrievalService.TraverseResult beforeChange = service.traverse(targetQuery());
        assertThat(beforeChange.paths())
                .as("the seven-node chain is reachable on the default budget")
                .hasSize(1);
        assertThat(beforeChange.diagnostics()).doesNotContain("trace.search_budget_exhausted");

        // Now starve it — AFTER the first traverse.
        service.withTraceNodeBudget(1);

        RetrievalService.TraverseResult afterChange = service.traverse(targetQuery());
        assertThat(afterChange.diagnostics())
                .as("a budget set after the first traverse must be observed by the second; if this "
                        + "fails, the budget was captured at construction rather than read per call")
                .contains("trace.search_budget_exhausted");
        assertThat(afterChange.paths())
                .as("the starved search aborts before reaching the target")
                .isEmpty();
    }

    @Test
    void raisingTheBudgetAfterAStarvedTraverseAlsoTakesEffect() {
        // The mirror direction. A capture could in principle be refreshed on a shrink but not a
        // growth (or vice versa) depending on where it was cached, so both directions are driven.
        RetrievalService service = TraverseGolden326Fixture.healthy(projectRoot).withTraceNodeBudget(1);

        assertThat(service.traverse(targetQuery()).diagnostics())
                .contains("trace.search_budget_exhausted");

        service.withTraceNodeBudget(10_000);

        RetrievalService.TraverseResult recovered = service.traverse(targetQuery());
        assertThat(recovered.diagnostics())
                .as("raising the budget after a starved traverse must restore the search")
                .doesNotContain("trace.search_budget_exhausted");
        assertThat(recovered.paths()).hasSize(1);
    }

    private static RetrievalService.TraverseQuery targetQuery() {
        return new RetrievalService.TraverseQuery(TraverseGolden326Fixture.CHAIN_HEAD,
                TraverseGolden326Fixture.CHAIN_TAIL, 0, 0, Set.of(),
                RetrievalService.TraverseDirection.FORWARD);
    }
}
