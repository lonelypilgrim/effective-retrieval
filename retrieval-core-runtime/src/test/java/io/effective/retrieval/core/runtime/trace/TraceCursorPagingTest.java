package io.effective.retrieval.core.runtime.trace;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.core.runtime.trace.TableTraceResult.StatementReaderWriter;
import io.effective.retrieval.core.runtime.trace.fixtures.TraceFixtures;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 169 (T034, SC-004) — the readers segment pages and resumes INSIDE the segment via the cursor
 * with ZERO duplicates / ZERO omissions; the first page is {@code truncated} and the last is not; a stale
 * cursor yields {@code table.stale_cursor}, not an error.
 */
class TraceCursorPagingTest {

    @TempDir
    Path projectRoot;

    private RetrievalControls withMaxResults(int maxResults) {
        RetrievalControls d = RetrievalControls.defaults();
        return new RetrievalControls(d.minScore(), maxResults, d.maxResponseSize(), d.maxHops(), d.maxDepth(),
                d.bm25MaxCandidates(), d.includeLowConfidence(), Set.of(), Set.of());
    }

    @Test
    void hotTableReadersPageAndResumeInsideTheReadersSegmentWithoutDuplicatesOrOmissions() {
        RetrievalService service = TraceServiceTestSupport.indexed(projectRoot, TraceFixtures.hotTable(25));
        RetrievalControls controls = withMaxResults(10);

        List<String> collected = new ArrayList<>();
        String cursor = null;
        int pages = 0;
        TableTraceResult result;
        do {
            result = service.traceFromTable("events", controls, cursor);
            for (StatementReaderWriter row : result.statementReadersWriters()) {
                collected.add(row.statement().artifactId());
            }
            cursor = result.envelope().continuation() == null ? null
                    : result.envelope().continuation().cursor();
            pages++;
        } while (cursor != null && pages < 10);

        // 25 readers in pages of 10 -> 3 pages, exhaustive, no duplicates, no omissions.
        assertThat(pages).isEqualTo(3);
        assertThat(collected).hasSize(25);
        assertThat(Set.copyOf(collected)).hasSize(25);
        // The first page is truncated (more remain); the last page is not.
        assertThat(result.envelope().truncated()).isFalse();
    }

    @Test
    void firstPageIsTruncatedAndCarriesAResumeCursor() {
        RetrievalService service = TraceServiceTestSupport.indexed(projectRoot, TraceFixtures.hotTable(25));
        TableTraceResult page1 = service.traceFromTable("events", withMaxResults(10), null);

        assertThat(page1.statementReadersWriters()).hasSize(10);
        assertThat(page1.envelope().truncated()).isTrue();
        assertThat(page1.envelope().continuation()).isNotNull();
        assertThat(page1.envelope().continuation().cursor()).isNotBlank();
        assertThat(page1.envelope().pageInfo().total()).isEqualTo(25);
        assertThat(page1.envelope().pageInfo().omittedCount()).isEqualTo(15);
    }

    @Test
    void staleCursorYieldsStaleDiagnosticAndRestartsNotAnError() {
        RetrievalService service = TraceServiceTestSupport.indexed(projectRoot, TraceFixtures.hotTable(25));
        String staleToken = TraceSegmentCursorCodec.encode(
                new TraceSegmentCursor(0, 5, "some-other-generation"));

        TableTraceResult result = service.traceFromTable("events", withMaxResults(10), staleToken);

        assertThat(result.envelope().diagnostics()).extracting(Diagnostic::code)
                .contains("table.stale_cursor");
        // Restart: first page begins at offset 0.
        assertThat(result.statementReadersWriters().get(0).statement().artifactId())
                .isEqualTo("mybatis.statement:EventMapper.select000");
    }
}
