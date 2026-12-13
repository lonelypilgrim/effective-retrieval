package io.effective.retrieval.core.runtime.trace;

import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.core.runtime.trace.EntrypointTraceResult.EntrypointCandidate;
import io.effective.retrieval.core.runtime.trace.fixtures.TraceFixtures;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 169 (rework, FR-018/FR-006) — deterministic handler selection and direct-table de-duplication:
 * when an endpoint carries TWO {@code spring.endpoint.handled_by} links, the handler is the LOWEST-id
 * target (a stable tie-break, never arbitrary); and when two reached methods both read the SAME table,
 * {@code harvestDirectTables} emits that table exactly ONCE.
 */
class EntrypointHandlerSelectionAndHarvestTest {

    @TempDir
    Path projectRoot;

    @Test
    void twoHandledByLinksResolveToTheLowestIdTargetDeterministically() {
        RetrievalService service = TraceServiceTestSupport.indexed(projectRoot,
                TraceFixtures.twoHandlersSharedTable());

        EntrypointTraceResult result = service.traceFromEntrypoint("/dual", null,
                RetrievalControls.defaults(), null);

        EntrypointCandidate candidate = result.candidates().get(0);
        assertThat(candidate.handler()).isNotNull();
        // handlerA < handlerB by id -> handlerA is the deterministic pick.
        assertThat(candidate.handler().artifactId()).isEqualTo("java.method:DualController.handlerA");
    }

    @Test
    void directTableReadByBothHandlerAndDownstreamIsHarvestedExactlyOnce() {
        RetrievalService service = TraceServiceTestSupport.indexed(projectRoot,
                TraceFixtures.twoHandlersSharedTable());

        EntrypointTraceResult result = service.traceFromEntrypoint("/dual", null,
                RetrievalControls.defaults(), null);

        // handlerA (handler) and handlerB (downstream) both read db.table:public.shared -> exactly one row.
        assertThat(result.tables()).extracting(TraceHop::artifactId)
                .containsExactly("db.table:public.shared");
    }

    @Test
    void quartzJobIsResolvedByItsQualifiedNameNotOnlyItsPlainName() {
        RetrievalService service = TraceServiceTestSupport.indexed(projectRoot,
                TraceFixtures.quartzJobByQualifiedName());

        // The entrypoint string is a substring of the qualifiedName (com.acme.jobs.ReportJob).
        EntrypointTraceResult result = service.traceFromEntrypoint("com.acme.jobs.ReportJob", null,
                RetrievalControls.defaults(), null);

        assertThat(result.candidates()).extracting(EntrypointCandidate::artifactId)
                .containsExactly("scheduling.quartz_job:report");
        assertThat(result.candidates().get(0).handler().artifactId())
                .isEqualTo("java.method:ReportJob.execute");
    }
}
