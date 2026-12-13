package io.effective.retrieval.cli.commands;

import io.effective.retrieval.cli.RetrievalCliFacade;
import io.effective.retrieval.core.api.model.GenerationFreshnessState;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.core.runtime.trace.TableTraceResult;
import io.effective.retrieval.core.runtime.trace.TraceResponseConfidence;
import io.effective.retrieval.core.runtime.trace.TraceResponseEnvelope;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 169 (T038) — the trace-from-table command builds the shared controls and delegates to the
 * shared RetrievalService trace path (FR-015/SC-005).
 */
class TraceFromTableCommandTest {

    @Test
    void commandBuildsControlsFromFlags() {
        TraceFromTableCommand command = new TraceFromTableCommand("ORDERS", 5, 9, "cursor-2");
        RetrievalControls controls = command.controls();
        assertThat(controls.maxDepth()).isEqualTo(5);
        assertThat(controls.maxResults()).isEqualTo(9);
        assertThat(command.tableName()).isEqualTo("ORDERS");
        assertThat(command.cursor()).isEqualTo("cursor-2");
    }

    @Test
    void facadeDelegatesTraceFromTableToSharedService() {
        CapturingService service = new CapturingService();
        RetrievalCliFacade facade = new RetrievalCliFacade(service);

        facade.traceFromTable("ORDERS", RetrievalControls.defaults(), null);

        assertThat(service.lastTable).isEqualTo("ORDERS");
    }

    private static TableTraceResult result() {
        TraceResponseEnvelope envelope = new TraceResponseEnvelope("db.table:public.orders", 8, 20, null,
                false, TraceResponseConfidence.from(List.of()), GenerationFreshnessState.CURRENT,
                List.of(), null);
        return new TableTraceResult(envelope, List.of(), List.of(), List.of());
    }

    private static final class CapturingService extends RetrievalService {
        private String lastTable;

        @Override
        public TableTraceResult traceFromTable(String tableName, RetrievalControls controls, String cursor) {
            this.lastTable = tableName;
            return result();
        }
    }
}
