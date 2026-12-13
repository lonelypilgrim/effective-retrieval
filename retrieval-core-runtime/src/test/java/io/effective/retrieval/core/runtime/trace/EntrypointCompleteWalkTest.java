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
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 524 (US1, FR-001..FR-003, FR-005) — the forward trace serves every {@code calls} link its walk accepts
 * within {@code maxDepth}, not one {@code explainFlow} page. Before 524 a handler whose walk accepted more than 20
 * links lost the rest with no signal: here {@code m20..m27} and the {@code ledger} table hop off {@code m25}.
 */
class EntrypointCompleteWalkTest {

    private static final String ROUTE = "/wide/{id}";
    private static final String CANDIDATE = "spring.endpoint:WideController.get";
    private static final String LEDGER = "db.table:public.ledger";
    private static final String TEST = "test.junit.method:WideControllerTest.getWorks";

    @TempDir
    Path projectRoot;

    private record Read(List<String> rows, List<EntrypointTraceResult> pages) {
    }

    private static Read readAll(RetrievalService service, String route, RetrievalControls controls) {
        List<String> rows = new ArrayList<>();
        List<EntrypointTraceResult> pages = new ArrayList<>();
        String cursor = null;
        do {
            EntrypointTraceResult page = service.traceFromEntrypoint(route, null, controls, cursor);
            pages.add(page);
            page.candidates().forEach(c -> rows.add("CAND:" + c.artifactId()));
            page.downstreamCalls().forEach(h -> rows.add("DOWN:" + h.artifactId()));
            page.tables().forEach(h -> rows.add("TAB:" + h.artifactId()));
            page.tests().forEach(h -> rows.add("TEST:" + h.artifactId()));
            cursor = page.envelope().continuation() == null ? null : page.envelope().continuation().cursor();
        } while (cursor != null && pages.size() < 10);
        return new Read(rows, pages);
    }

    private static List<String> expectedRows() {
        List<String> expected = new ArrayList<>();
        expected.add("CAND:" + CANDIDATE);
        // Hop distance 1: m01..m26 by id; distance 2: m27 (called by m26).
        for (int i = 1; i <= TraceFixtures.WIDE_DIRECT_CALLS + 1; i++) {
            expected.add("DOWN:" + TraceFixtures.wideMethod(i));
        }
        expected.add("TAB:" + LEDGER);
        expected.add("TEST:" + TEST);
        return expected;
    }

    @Test
    void everyAcceptedCallAndTheTableBeyondTheOldCutAreServedInDistanceThenIdOrder() {
        RetrievalService service = TraceServiceTestSupport.indexed(projectRoot, TraceFixtures.wideHandler());

        Read read = readAll(service, ROUTE, RetrievalControls.defaults());

        // 1 candidate + 27 calls + 1 table + 1 test = 30 rows; 20 per page -> exactly 2 pages.
        assertThat(read.rows()).containsExactlyElementsOf(expectedRows());
        assertThat(read.pages()).hasSize(2);
        assertThat(read.pages().get(0).downstreamCalls()).hasSize(19);
        assertThat(read.pages().get(1).downstreamCalls()).extracting(TraceHop::artifactId)
                .containsExactly(TraceFixtures.wideMethod(20), TraceFixtures.wideMethod(21),
                        TraceFixtures.wideMethod(22), TraceFixtures.wideMethod(23), TraceFixtures.wideMethod(24),
                        TraceFixtures.wideMethod(25), TraceFixtures.wideMethod(26), TraceFixtures.wideMethod(27));
    }

    @Test
    void aTableReachedOnlyPastTheOldCutSuppressesTheNoPersistenceHop() {
        RetrievalService service = TraceServiceTestSupport.indexed(projectRoot, TraceFixtures.wideHandler());

        Read read = readAll(service, ROUTE, RetrievalControls.defaults());

        List<String> codes = read.pages().stream()
                .flatMap(p -> p.envelope().diagnostics().stream()).map(Diagnostic::code).toList();
        assertThat(codes).doesNotContain("entrypoint.no_persistence_hop");
        assertThat(read.pages().get(1).tables()).extracting(TraceHop::artifactId).containsExactly(LEDGER);
    }

    @Test
    void pageInfoTotalIsTheWholeHarvestOnEveryPageAndTheContinuationArithmeticAddsUp() {
        RetrievalService service = TraceServiceTestSupport.indexed(projectRoot, TraceFixtures.wideHandler());

        Read read = readAll(service, ROUTE, RetrievalControls.defaults());

        EntrypointTraceResult first = read.pages().get(0);
        EntrypointTraceResult last = read.pages().get(1);
        assertThat(first.envelope().pageInfo().total()).isEqualTo(30);
        assertThat(last.envelope().pageInfo().total()).isEqualTo(30);
        assertThat(first.envelope().pageInfo().returned()).isEqualTo(20);
        assertThat(first.envelope().pageInfo().omittedCount()).isEqualTo(10);
        assertThat(first.envelope().truncated()).isTrue();
        assertThat(first.envelope().continuation().offset()).isEqualTo(20);
        assertThat(last.envelope().pageInfo().returned()).isEqualTo(10);
        assertThat(last.envelope().pageInfo().omittedCount()).isZero();
        assertThat(last.envelope().truncated()).isFalse();
        assertThat(last.envelope().continuation()).isNull();
        assertThat(Set.copyOf(read.rows())).hasSize(read.rows().size());
    }

    @Test
    void aWalkTheFlowsByteMeasureCutIsServedWholeWithoutASizeFunction() {
        RetrievalService service = TraceServiceTestSupport.indexed(projectRoot, TraceFixtures.narrowHandler());
        RetrievalControls d = RetrievalControls.defaults();
        // 300 bytes is below explainFlow's own measure of three steps; the trace's page has no size function on
        // this path (the CLI's), so the byte value must not shorten anything.
        RetrievalControls small = new RetrievalControls(d.minScore(), d.maxResults(), 300, d.maxHops(),
                d.maxDepth(), d.bm25MaxCandidates(), d.includeLowConfidence(), Set.of(), Set.of());

        Read read = readAll(service, "/narrow", small);

        assertThat(read.pages()).hasSize(1);
        assertThat(read.pages().get(0).downstreamCalls()).extracting(TraceHop::artifactId)
                .containsExactly("java.method:Narrow.alpha", "java.method:Narrow.beta", "java.method:Narrow.gamma");
    }
}
