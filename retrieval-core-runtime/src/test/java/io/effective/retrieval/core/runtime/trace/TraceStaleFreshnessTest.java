package io.effective.retrieval.core.runtime.trace;

import io.effective.retrieval.core.api.model.GenerationFreshnessState;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.core.runtime.trace.fixtures.TraceFixtures;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 169 (T-e, RC-004) — when the on-disk graph/manifest generation differs from the Lucene
 * generation, BOTH tools still answer (the snapshot is loaded) but the envelope reports
 * {@code GenerationFreshnessState.STALE} so an agent can tell the index is not current.
 */
class TraceStaleFreshnessTest {

    @TempDir
    Path projectRoot;

    @Test
    void entrypointTraceReportsStaleFreshnessWhenGenerationsDiffer() {
        RetrievalService service = TraceServiceTestSupport.indexedStale(projectRoot,
                TraceFixtures.springMultiEndpoint());

        EntrypointTraceResult result = service.traceFromEntrypoint("/orders", null,
                RetrievalControls.defaults(), null);

        assertThat(result.envelope().freshnessState()).isEqualTo(GenerationFreshnessState.STALE);
        // It still answers (snapshot loaded), not an empty NOT_INDEXED result.
        assertThat(result.candidates()).isNotEmpty();
    }

    @Test
    void tableTraceReportsStaleFreshnessWhenGenerationsDiffer() {
        RetrievalService service = TraceServiceTestSupport.indexedStale(projectRoot,
                TraceFixtures.myBatisJpaCombined());

        TableTraceResult result = service.traceFromTable("orders", RetrievalControls.defaults(), null);

        assertThat(result.envelope().freshnessState()).isEqualTo(GenerationFreshnessState.STALE);
        assertThat(result.statementReadersWriters()).isNotEmpty();
    }
}
