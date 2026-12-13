package io.effective.retrieval.core.runtime.trace;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.GenerationFreshnessState;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 169 (T-d, RC-003/RC-004) — an unwired/unindexed service returns an HONEST envelope from BOTH
 * tools: a {@code *.not_indexed} diagnostic, {@code NOT_INDEXED} freshness, and empty sections — never an
 * exception, never a fabricated result.
 */
class TraceNotIndexedTest {

    private static RetrievalService unwired() {
        return new RetrievalService();
    }

    @Test
    void entrypointTraceOnUnindexedServiceIsHonestlyEmptyWithNotIndexedDiagnostic() {
        EntrypointTraceResult result = unwired()
                .traceFromEntrypoint("/users/{id}", null, RetrievalControls.defaults(), null);

        assertThat(result.envelope().freshnessState()).isEqualTo(GenerationFreshnessState.NOT_INDEXED);
        assertThat(result.envelope().diagnostics()).extracting(Diagnostic::code)
                .containsExactly("entrypoint.not_indexed");
        assertThat(result.candidates()).isEmpty();
        assertThat(result.downstreamCalls()).isEmpty();
        assertThat(result.tables()).isEmpty();
        assertThat(result.tests()).isEmpty();
    }

    @Test
    void tableTraceOnUnindexedServiceIsHonestlyEmptyWithNotIndexedDiagnostic() {
        TableTraceResult result = unwired()
                .traceFromTable("ORDERS", RetrievalControls.defaults(), null);

        assertThat(result.envelope().freshnessState()).isEqualTo(GenerationFreshnessState.NOT_INDEXED);
        assertThat(result.envelope().diagnostics()).extracting(Diagnostic::code)
                .containsExactly("table.not_indexed");
        assertThat(result.statementReadersWriters()).isEmpty();
        assertThat(result.entityRepositoryMappers()).isEmpty();
        assertThat(result.tests()).isEmpty();
    }
}
