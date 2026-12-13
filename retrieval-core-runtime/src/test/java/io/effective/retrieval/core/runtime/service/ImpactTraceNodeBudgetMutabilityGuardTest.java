package io.effective.retrieval.core.runtime.service;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.ImpactResult;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 327 FR-010 — {@code traceNodeBudget} must be read through the impact seam on EVERY call,
 * never captured when {@code ImpactReadModel} is constructed.
 *
 * <p>The same trap feature 326 proved on the traverse seam, one surface over. {@code traceNodeBudget}
 * is mutable via the public fluent setter {@code withTraceNodeBudget(int)}
 * ({@code RetrievalService:1529}) and read by {@code ImpactReadModel:201}; the read model is
 * cached in a {@code volatile} field and built once. A construction-time capture would silently
 * ignore any later {@code withTraceNodeBudget(...)} and stop emitting
 * {@code impact.search_budget_exhausted} ({@code ImpactReadModel:204-205}).
 *
 * <p><b>And the suite would stay green.</b> 326 measured exactly this shape: under a
 * construction-time capture, 46 tests across 8 traverse classes passed — all 11 traverse goldens
 * included — and only a purpose-built guard failed. The reason is ordering: every existing call site
 * sets the budget BEFORE the first call, where a capture reads the right value. So this guard calls
 * {@code impact} first and sets the budget second. That is the only ordering that can separate the
 * two implementations.
 *
 * <p>Expected RED against a construction-time capture — recorded in
 * {@code specs/327-retrieval-service-read/evidence.md}.
 */
class ImpactTraceNodeBudgetMutabilityGuardTest {

    @TempDir
    Path projectRoot;

    private static final int CHAIN_DEPTH = 4;

    @Test
    void aBudgetSetAfterTheFirstImpactIsHonouredByTheNextImpact() {
        RetrievalService service = ImpactGuardFixture.origin().chain(CHAIN_DEPTH).index(projectRoot);

        // Generous default budget: the whole reverse chain is walked and no budget diagnostic fires.
        // This call also builds and caches the read model.
        ImpactResult before = service.impact(ImpactGuardFixture.ORIGIN_ID);
        assertThat(before.impacted())
                .as("the four-deep reverse chain is fully walked on the default budget")
                .hasSize(CHAIN_DEPTH);
        assertThat(before.diagnostics()).extracting(Diagnostic::code)
                .doesNotContain("impact.search_budget_exhausted");

        // Starve it — AFTER the first impact.
        service.withTraceNodeBudget(1);

        ImpactResult after = service.impact(ImpactGuardFixture.ORIGIN_ID);
        assertThat(after.diagnostics()).extracting(Diagnostic::code)
                .as("a budget set after the first impact must be observed by the second; if this "
                        + "fails, the budget was captured at construction rather than read per call")
                .contains("impact.search_budget_exhausted");
    }

    @Test
    void raisingTheBudgetAfterAStarvedImpactAlsoTakesEffect() {
        // The mirror direction, for the same reason 326 drove both: a capture could be refreshed on
        // a shrink but not a growth depending on where it was cached.
        RetrievalService service = ImpactGuardFixture.origin().chain(CHAIN_DEPTH).index(projectRoot)
                .withTraceNodeBudget(1);

        assertThat(service.impact(ImpactGuardFixture.ORIGIN_ID).diagnostics())
                .extracting(Diagnostic::code)
                .contains("impact.search_budget_exhausted");

        service.withTraceNodeBudget(10_000);

        ImpactResult recovered = service.impact(ImpactGuardFixture.ORIGIN_ID);
        assertThat(recovered.diagnostics()).extracting(Diagnostic::code)
                .as("raising the budget after a starved impact must also be observed")
                .doesNotContain("impact.search_budget_exhausted");
        assertThat(recovered.impacted()).hasSize(CHAIN_DEPTH);
    }
}
