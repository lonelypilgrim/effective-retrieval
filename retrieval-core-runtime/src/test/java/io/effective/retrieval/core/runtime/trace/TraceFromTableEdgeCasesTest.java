package io.effective.retrieval.core.runtime.trace;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.core.runtime.trace.fixtures.TraceFixtures;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 169 (T029, edge) — table with neither idiom → both sections empty + table.no_readers_writers;
 * one section empty → table.section_empty; unmatched table name → table.no_match; ambiguous →
 * table.ambiguous (cross-checks T024). Structured diagnostics, never an error.
 */
class TraceFromTableEdgeCasesTest {

    @TempDir
    Path projectRoot;

    private static List<String> codes(List<Diagnostic> diagnostics) {
        return diagnostics.stream().map(Diagnostic::code).toList();
    }

    @Test
    void tableWithNeitherIdiomReportsNoReadersWriters() {
        TraceFixtures.Fixture fixture = new TraceFixtures.Fixture(List.of(
                TraceFixtures.art("db.table:public.lonely", "db.table", "lonely", "public.lonely",
                        "src/main/resources/schema.sql", 1, Map.of())),
                List.of());
        RetrievalService service = TraceServiceTestSupport.indexed(projectRoot, fixture);

        TableTraceResult result = service.traceFromTable("lonely", RetrievalControls.defaults(), null);

        assertThat(result.statementReadersWriters()).isEmpty();
        assertThat(result.entityRepositoryMappers()).isEmpty();
        assertThat(codes(result.envelope().diagnostics())).contains("table.no_readers_writers");
    }

    @Test
    void oneSectionEmptyReportsSectionEmpty() {
        RetrievalService service = TraceServiceTestSupport.indexed(projectRoot, TraceFixtures.myBatisOnly());
        TableTraceResult result = service.traceFromTable("users", RetrievalControls.defaults(), null);

        assertThat(result.statementReadersWriters()).isNotEmpty();
        assertThat(result.entityRepositoryMappers()).isEmpty();
        assertThat(codes(result.envelope().diagnostics())).contains("table.section_empty");
    }

    @Test
    void unmatchedTableNameReportsNoMatch() {
        RetrievalService service = TraceServiceTestSupport.indexed(projectRoot, TraceFixtures.myBatisOnly());
        TableTraceResult result = service.traceFromTable("nonexistent", RetrievalControls.defaults(), null);

        assertThat(result.statementReadersWriters()).isEmpty();
        assertThat(result.entityRepositoryMappers()).isEmpty();
        assertThat(codes(result.envelope().diagnostics())).contains("table.no_match");
    }

    @Test
    void ambiguousTableNameReportsAmbiguousNoSilentRoot() {
        RetrievalService service = TraceServiceTestSupport.indexed(projectRoot, TraceFixtures.tableAmbiguous());
        TableTraceResult result = service.traceFromTable("ledger", RetrievalControls.defaults(), null);

        assertThat(codes(result.envelope().diagnostics())).contains("table.ambiguous");
        assertThat(result.statementReadersWriters()).isEmpty();
    }
}
