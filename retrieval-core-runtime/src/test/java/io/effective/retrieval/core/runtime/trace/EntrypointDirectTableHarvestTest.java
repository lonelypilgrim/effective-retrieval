package io.effective.retrieval.core.runtime.trace;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.core.runtime.trace.fixtures.TraceFixtures;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 169 (T-a, FR-006) — the rare v1 case where a handler method has a DIRECT
 * {@code reads}→{@code db.table} edge: {@code harvestDirectTables} populates the {@code tables} segment
 * with the producing band, and the {@code entrypoint.no_persistence_hop} diagnostic is ABSENT. Covers
 * the previously-uncovered {@code harvestDirectTables} branch.
 */
class EntrypointDirectTableHarvestTest {

    @TempDir
    Path projectRoot;

    @Test
    void directReadsEdgeFromHandlerPopulatesTablesWithProducingBandAndNoNoPersistenceDiagnostic() {
        RetrievalService service = TraceServiceTestSupport.indexed(projectRoot,
                TraceFixtures.directReadHandler());

        EntrypointTraceResult result = service.traceFromEntrypoint("/report", null,
                RetrievalControls.defaults(), null);

        assertThat(result.tables()).extracting(TraceHop::artifactId)
                .containsExactly("db.table:public.report");
        TraceHop table = result.tables().get(0);
        assertThat(table.linkType()).isEqualTo("reads");
        // The producing band is carried verbatim (the reads edge was INFERRED) — never upgraded.
        assertThat(table.confidence()).isEqualTo(Confidence.INFERRED);
        assertThat(table.advisory()).isTrue();
        // Because a table WAS reached, the honest-empty diagnostic must NOT be emitted.
        assertThat(result.envelope().diagnostics()).extracting(Diagnostic::code)
                .doesNotContain("entrypoint.no_persistence_hop");
    }
}
