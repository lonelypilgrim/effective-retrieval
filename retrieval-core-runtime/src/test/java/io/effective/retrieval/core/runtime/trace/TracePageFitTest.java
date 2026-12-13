package io.effective.retrieval.core.runtime.trace;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.BiFunction;
import java.util.function.ToIntFunction;
import org.junit.jupiter.api.Test;

/**
 * Feature 524 (FR-004, FR-006; plan D2) — the page-fit rule on a synthetic page whose served size is
 * {@code 40 + 25 * rows}: the largest row count that fits the budget, one row with a WARN when even one row does
 * not, and today's paging when there is no size function.
 */
class TracePageFitTest {

    private record Page(int rows, List<Diagnostic> extra) {
    }

    private static final ToIntFunction<Page> SIZE = p -> 40 + 25 * p.rows();

    /** Records every row count it is asked to build and the extra diagnostics each attempt received. */
    private static final class Builder implements BiFunction<Integer, List<Diagnostic>, Page> {
        final List<Integer> asked = new ArrayList<>();
        final List<List<Diagnostic>> extras = new ArrayList<>();

        @Override
        public Page apply(Integer rows, List<Diagnostic> extra) {
            asked.add(rows);
            extras.add(List.copyOf(extra));
            return new Page(rows, List.copyOf(extra));
        }
    }

    private static Page fit(Builder builder, ToIntFunction<Page> size, int budget, int remaining, int offset,
                            String prefix) {
        return TracePageFit.fit(builder, size, budget, 20, remaining, offset, prefix, "gen-524");
    }

    @Test
    void aPageThatFitsAtMaxResultsIsBuiltOnce() {
        Builder builder = new Builder();

        Page page = fit(builder, SIZE, 1_000, 30, 0, "entrypoint");

        assertThat(page.rows()).isEqualTo(20);
        assertThat(page.extra()).isEmpty();
        assertThat(builder.asked).containsExactly(20);
    }

    /**
     * Served size is not monotone in rows: from 8 rows the array-defaults hoist shrinks every row (here by 120 bytes),
     * so 8 rows (120) are smaller than 7 (215). The fit must still serve the largest count that fits and keep
     * descending past a band that does not fit (diff gate fold).
     */
    @Test
    void aSizeThatShrinksAtTheHoistThresholdStillServesTheLargestFittingCount() {
        ToIntFunction<Page> hoisting = p -> 40 + 25 * p.rows() - (p.rows() >= 8 ? 120 : 0);
        Builder at200 = new Builder();
        Builder at130 = new Builder();
        Builder at100 = new Builder();

        assertThat(fit(at200, hoisting, 200, 30, 0, "entrypoint").rows()).isEqualTo(11);
        assertThat(at200.asked).containsExactly(20, 19, 18, 17, 16, 15, 14, 13, 12, 11);
        assertThat(fit(at130, hoisting, 130, 30, 0, "entrypoint").rows()).isEqualTo(8);
        assertThat(at130.asked).containsExactly(20, 19, 18, 17, 16, 15, 14, 13, 12, 11, 10, 9, 8);
        Page past = fit(at100, hoisting, 100, 30, 0, "entrypoint");
        assertThat(past.rows()).isEqualTo(2);
        assertThat(past.extra()).isEmpty();
        assertThat(at100.asked).containsExactly(20, 19, 18, 17, 16, 15, 14, 13, 12, 11, 10, 9, 8, 7, 6, 5, 4, 3, 2);
    }

    @Test
    void anOversizePageDescendsToTheLargestRowCountThatFits() {
        Builder at200 = new Builder();
        Builder at400 = new Builder();

        Page small = fit(at200, SIZE, 200, 30, 0, "entrypoint");
        Page larger = fit(at400, SIZE, 400, 30, 0, "entrypoint");

        // 40 + 25k <= 200 -> k = 6; 40 + 25k <= 400 -> k = 14.
        assertThat(small.rows()).isEqualTo(6);
        assertThat(larger.rows()).isEqualTo(14);
        assertThat(at200.asked).containsExactly(20, 19, 18, 17, 16, 15, 14, 13, 12, 11, 10, 9, 8, 7, 6);
        assertThat(small.extra()).isEmpty();
        assertThat(larger.extra()).isEmpty();
    }

    @Test
    void theFirstAttemptIsCappedByTheRowsRemaining() {
        Builder builder = new Builder();

        Page page = fit(builder, SIZE, 1_000, 3, 27, "entrypoint");

        assertThat(page.rows()).isEqualTo(3);
        assertThat(builder.asked).containsExactly(3);
    }

    @Test
    void oneRowOverTheBudgetIsServedAloneWithAWarnNamingTheBudgetAndTheGlobalOffset() {
        Builder builder = new Builder();

        Page page = fit(builder, SIZE, 50, 30, 37, "table");

        assertThat(page.rows()).isEqualTo(1);
        assertThat(page.extra()).hasSize(1);
        Diagnostic warn = page.extra().get(0);
        assertThat(warn.code()).isEqualTo("table.page_budget_exceeded");
        assertThat(warn.severity()).isEqualTo(DiagnosticSeverity.WARN);
        assertThat(warn.message())
                .isEqualTo("One row and the reply envelope exceed maxResponseSize; this page carries only that row.");
        // Exactly these two entries; the wire order is fixed by ResponseJson's map canonicalization, not here.
        assertThat(warn.details()).isEqualTo(Map.of("maxResponseSize", 50, "offset", 37));
        assertThat(warn.generationId()).isEqualTo("gen-524");
    }

    @Test
    void onlyTheFinalAttemptCarriesTheWarnSoNoPageGetsItTwice() {
        Builder builder = new Builder();

        fit(builder, SIZE, 50, 2, 0, "entrypoint");

        // k = 2, k = 1 measured without extras, then the one-row page rebuilt once with the WARN.
        assertThat(builder.asked).containsExactly(2, 1, 1);
        assertThat(builder.extras.get(0)).isEmpty();
        assertThat(builder.extras.get(1)).isEmpty();
        assertThat(builder.extras.get(2)).extracting(Diagnostic::code)
                .containsExactly("entrypoint.page_budget_exceeded");
    }

    @Test
    void aLastRowThatFitsCarriesNoWarn() {
        Builder builder = new Builder();

        Page page = fit(builder, SIZE, 65, 1, 29, "entrypoint");

        assertThat(page.rows()).isEqualTo(1);
        assertThat(page.extra()).isEmpty();
        assertThat(builder.asked).containsExactly(1);
    }

    @Test
    void withoutASizeFunctionThePageIsTodaysWhateverTheBudget() {
        Builder builder = new Builder();

        Page page = fit(builder, null, 1, 30, 0, "entrypoint");

        assertThat(page.rows()).isEqualTo(20);
        assertThat(page.extra()).isEmpty();
        assertThat(builder.asked).containsExactly(20);
    }

    @Test
    void aPageWithNoRowsLeftIsBuiltOnceAndNeverMeasured() {
        Builder builder = new Builder();
        int[] measured = {0};
        ToIntFunction<Page> counting = p -> {
            measured[0]++;
            return SIZE.applyAsInt(p);
        };

        Page page = fit(builder, counting, 1, 0, 0, "entrypoint");

        assertThat(page.rows()).isEqualTo(20);
        assertThat(page.extra()).isEmpty();
        assertThat(measured[0]).isZero();
    }
}
