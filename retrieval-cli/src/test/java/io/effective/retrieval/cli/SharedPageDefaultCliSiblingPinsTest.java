package io.effective.retrieval.cli;

import io.effective.retrieval.core.api.model.FlowExplanationQuery;
import io.effective.retrieval.core.api.model.FlowExplanationResult;
import io.effective.retrieval.core.api.model.GenerationFreshnessState;
import io.effective.retrieval.core.api.model.ImpactQuery;
import io.effective.retrieval.core.api.model.ImpactResult;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.core.runtime.trace.EntrypointTraceResult;
import io.effective.retrieval.core.runtime.trace.TableTraceResult;
import io.effective.retrieval.core.runtime.trace.TraceResponseConfidence;
import io.effective.retrieval.core.runtime.trace.TraceResponseEnvelope;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 389 (FR-006, contract C4), CLI half: the commands that size their page from the shared
 * record default still resolve 20 when {@code --max-results} is omitted. Driven through
 * {@code JavaRetrievalCli.execute}, so the option parser's fallback — the actual CLI seam — is what is
 * observed, and read at the service (the controls the facade hands on), never as a row count.
 */
class SharedPageDefaultCliSiblingPinsTest {

    static final int RECORD_DEFAULT = 20;

    private static final class SeamCapturingService extends RetrievalService {
        RetrievalControls lastControls;

        @Override
        public ImpactResult impact(ImpactQuery query) {
            lastControls = query.controls();
            return new ImpactResult(query.artifactId(), List.of(), GenerationFreshnessState.CURRENT, null,
                    List.of());
        }

        @Override
        public FlowExplanationResult explainFlow(FlowExplanationQuery query) {
            lastControls = query.controls();
            return new FlowExplanationResult(query.entryArtifactId(), "gen-1",
                    GenerationFreshnessState.CURRENT, "flow", List.of(), null, List.of());
        }

        @Override
        public EntrypointTraceResult traceFromEntrypoint(String entrypoint, String method,
                RetrievalControls controls, String cursor) {
            lastControls = controls;
            return new EntrypointTraceResult(envelope(entrypoint), List.of(), List.of(), List.of(), List.of());
        }

        @Override
        public TableTraceResult traceFromTable(String tableName, RetrievalControls controls, String cursor) {
            lastControls = controls;
            return new TableTraceResult(envelope(tableName), List.of(), List.of(), List.of());
        }

        private static TraceResponseEnvelope envelope(String subject) {
            return new TraceResponseEnvelope(subject, 8, 20, null, false, TraceResponseConfidence.from(List.of()),
                    GenerationFreshnessState.CURRENT, List.of(), null);
        }
    }

    private static RetrievalControls resolvedBy(String... args) {
        SeamCapturingService service = new SeamCapturingService();
        CliTestFixture.Invocation inv = CliTestFixture.run(new RetrievalCliFacade(service), args);
        assertThat(inv.exitCode()).as("stderr: %s", inv.stderr()).isZero();
        assertThat(service.lastControls).as("the command must have reached the service seam").isNotNull();
        return service.lastControls;
    }

    @Test
    void impactResolvesTheRecordDefaultWithoutMaxResults() {
        assertThat(resolvedBy("impact", "java.class:X").maxResults()).isEqualTo(RECORD_DEFAULT);
    }

    @Test
    void explainForwardFlowResolvesTheRecordDefaultWithoutMaxResultsOrMaxPaths() {
        assertThat(resolvedBy("explain", "java.class:X").maxResults()).isEqualTo(RECORD_DEFAULT);
    }

    @Test
    void traceFromEntrypointResolvesTheRecordDefaultWithoutMaxResults() {
        assertThat(resolvedBy("trace-from-entrypoint", "/users/{id}").maxResults()).isEqualTo(RECORD_DEFAULT);
    }

    @Test
    void traceFromTableResolvesTheRecordDefaultWithoutMaxResults() {
        assertThat(resolvedBy("trace-from-table", "ORDERS").maxResults()).isEqualTo(RECORD_DEFAULT);
    }
}
