package io.effective.retrieval.core.runtime.trace;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.core.runtime.trace.fixtures.TraceFixtures;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.function.ToIntFunction;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 524 (US2, FR-004..FR-006) — the read models choose each page's rows with a caller-supplied served-size
 * function and the {@code maxResponseSize} budget. The size function here is synthetic, {@code 50 + 100 * rows}, so
 * a 1,000-byte budget fits 9 rows and a 100-byte budget fits none (one row with a WARN). Every cursor followed
 * yields the default row sequence in both directions.
 */
class TraceBudgetPagingTest {

    @TempDir
    Path projectRoot;

    private static int rows(EntrypointTraceResult r) {
        return r.candidates().size() + r.downstreamCalls().size() + r.tables().size() + r.tests().size();
    }

    private static int rows(TableTraceResult r) {
        return r.statementReadersWriters().size() + r.entityRepositoryMappers().size() + r.tests().size();
    }

    private static final ToIntFunction<EntrypointTraceResult> FORWARD_SIZE = r -> 50 + 100 * rows(r);
    private static final ToIntFunction<TableTraceResult> REVERSE_SIZE = r -> 50 + 100 * rows(r);

    private static RetrievalControls budget(int bytes) {
        RetrievalControls d = RetrievalControls.defaults();
        return new RetrievalControls(d.minScore(), d.maxResults(), bytes, d.maxHops(), d.maxDepth(),
                d.bm25MaxCandidates(), d.includeLowConfidence(), Set.of(), Set.of());
    }

    private static List<EntrypointTraceResult> forwardPages(RetrievalService service, RetrievalControls controls,
                                                            ToIntFunction<EntrypointTraceResult> size) {
        List<EntrypointTraceResult> pages = new ArrayList<>();
        String cursor = null;
        do {
            EntrypointTraceResult page = service.traceFromEntrypoint("/wide/{id}", null, controls, cursor, size);
            pages.add(page);
            cursor = page.envelope().continuation() == null ? null : page.envelope().continuation().cursor();
        } while (cursor != null && pages.size() < 40);
        return pages;
    }

    private static List<String> forwardRows(List<EntrypointTraceResult> pages) {
        List<String> rows = new ArrayList<>();
        for (EntrypointTraceResult p : pages) {
            p.candidates().forEach(c -> rows.add(c.artifactId()));
            p.downstreamCalls().forEach(h -> rows.add(h.artifactId()));
            p.tables().forEach(h -> rows.add(h.artifactId()));
            p.tests().forEach(h -> rows.add(h.artifactId()));
        }
        return rows;
    }

    private static List<TableTraceResult> reversePages(RetrievalService service, RetrievalControls controls,
                                                       ToIntFunction<TableTraceResult> size) {
        List<TableTraceResult> pages = new ArrayList<>();
        String cursor = null;
        do {
            TableTraceResult page = service.traceFromTable("events", controls, cursor, size);
            pages.add(page);
            cursor = page.envelope().continuation() == null ? null : page.envelope().continuation().cursor();
        } while (cursor != null && pages.size() < 40);
        return pages;
    }

    private static List<String> reverseRows(List<TableTraceResult> pages) {
        List<String> rows = new ArrayList<>();
        for (TableTraceResult p : pages) {
            p.statementReadersWriters().forEach(r -> rows.add(r.statement().artifactId()));
            p.entityRepositoryMappers().forEach(r -> rows.add(r.entity().artifactId()));
            p.tests().forEach(h -> rows.add(h.artifactId()));
        }
        return rows;
    }

    private static List<String> codes(List<Diagnostic> diagnostics) {
        return diagnostics.stream().map(Diagnostic::code).toList();
    }

    @Test
    void aForwardBudgetShortensEveryPageAndTheCursorChainKeepsTheDefaultSequence() {
        RetrievalService service = TraceServiceTestSupport.indexed(projectRoot, TraceFixtures.wideHandler());

        List<EntrypointTraceResult> defaults = forwardPages(service, RetrievalControls.defaults(), null);
        List<EntrypointTraceResult> budgeted = forwardPages(service, budget(1_000), FORWARD_SIZE);

        // 30 rows at 9 per page (50 + 900 <= 1000 < 50 + 1000).
        assertThat(budgeted).extracting(TraceBudgetPagingTest::rows).containsExactly(9, 9, 9, 3);
        assertThat(forwardRows(budgeted)).containsExactlyElementsOf(forwardRows(defaults));
        assertThat(budgeted).allSatisfy(p -> assertThat(FORWARD_SIZE.applyAsInt(p)).isLessThanOrEqualTo(1_000));
        assertThat(budgeted).extracting(p -> p.envelope().truncated()).containsExactly(true, true, true, false);
        assertThat(budgeted).extracting(p -> p.envelope().pageInfo().total()).containsOnly(30);
        assertThat(budgeted).extracting(p -> p.envelope().pageInfo().omittedCount()).containsExactly(21, 12, 3, 0);
        assertThat(budgeted).allSatisfy(p -> assertThat(codes(p.envelope().diagnostics()))
                .doesNotContain("entrypoint.page_budget_exceeded"));
    }

    @Test
    void aForwardBudgetBelowOneRowServesOneRowPerPageEachWithAWarnAtItsOffset() {
        RetrievalService service = TraceServiceTestSupport.indexed(projectRoot, TraceFixtures.wideHandler());

        List<EntrypointTraceResult> defaults = forwardPages(service, RetrievalControls.defaults(), null);
        List<EntrypointTraceResult> pages = forwardPages(service, budget(100), FORWARD_SIZE);

        assertThat(pages).hasSize(30);
        assertThat(pages).extracting(TraceBudgetPagingTest::rows).containsOnly(1);
        assertThat(forwardRows(pages)).containsExactlyElementsOf(forwardRows(defaults));
        for (int i = 0; i < pages.size(); i++) {
            List<Diagnostic> warns = pages.get(i).envelope().diagnostics().stream()
                    .filter(d -> d.code().equals("entrypoint.page_budget_exceeded")).toList();
            assertThat(warns).hasSize(1);
            assertThat(warns.get(0).details()).containsEntry("maxResponseSize", 100).containsEntry("offset", i);
        }
        assertThat(pages.get(29).envelope().truncated()).isFalse();
        assertThat(pages.get(29).envelope().continuation()).isNull();
    }

    @Test
    void theDefaultBudgetLeavesADefaultPageAsItIs() {
        RetrievalService service = TraceServiceTestSupport.indexed(projectRoot, TraceFixtures.wideHandler());

        List<EntrypointTraceResult> plain = forwardPages(service, RetrievalControls.defaults(), null);
        List<EntrypointTraceResult> measured = forwardPages(service, RetrievalControls.defaults(), FORWARD_SIZE);

        assertThat(measured).hasSameSizeAs(plain);
        for (int i = 0; i < plain.size(); i++) {
            assertThat(measured.get(i)).isEqualTo(plain.get(i));
        }
    }

    @Test
    void aCursorMintedAtTheDefaultBudgetContinuesUnderASmallerOne() {
        RetrievalService service = TraceServiceTestSupport.indexed(projectRoot, TraceFixtures.wideHandler());

        List<EntrypointTraceResult> defaults = forwardPages(service, RetrievalControls.defaults(), null);
        EntrypointTraceResult first = defaults.get(0);
        List<EntrypointTraceResult> pages = new ArrayList<>(List.of(first));
        String cursor = first.envelope().continuation().cursor();
        while (cursor != null && pages.size() < 40) {
            EntrypointTraceResult page = service.traceFromEntrypoint("/wide/{id}", null, budget(1_000), cursor,
                    FORWARD_SIZE);
            pages.add(page);
            cursor = page.envelope().continuation() == null ? null : page.envelope().continuation().cursor();
        }

        // 20 rows at the default budget, then the remaining 10 at 9 per page.
        assertThat(pages).extracting(TraceBudgetPagingTest::rows).containsExactly(20, 9, 1);
        assertThat(forwardRows(pages)).containsExactlyElementsOf(forwardRows(defaults));
    }

    @Test
    void aReverseBudgetPagesTheReadersAndKeepsTheirSequence() {
        RetrievalService service = TraceServiceTestSupport.indexed(projectRoot, TraceFixtures.hotTable(25));

        List<TableTraceResult> defaults = reversePages(service, RetrievalControls.defaults(), null);
        List<TableTraceResult> budgeted = reversePages(service, budget(1_000), REVERSE_SIZE);
        List<TableTraceResult> oneRow = reversePages(service, budget(100), REVERSE_SIZE);

        assertThat(budgeted).extracting(TraceBudgetPagingTest::rows).containsExactly(9, 9, 7);
        assertThat(reverseRows(budgeted)).containsExactlyElementsOf(reverseRows(defaults));
        assertThat(budgeted).extracting(p -> p.envelope().truncated()).containsExactly(true, true, false);
        assertThat(oneRow).hasSize(25);
        assertThat(reverseRows(oneRow)).containsExactlyElementsOf(reverseRows(defaults));
        Diagnostic warn = oneRow.get(24).envelope().diagnostics().stream()
                .filter(d -> d.code().equals("table.page_budget_exceeded")).findFirst().orElseThrow();
        assertThat(warn.details()).containsEntry("maxResponseSize", 100).containsEntry("offset", 24);
        assertThat(oneRow.get(24).envelope().truncated()).isFalse();
    }
}
