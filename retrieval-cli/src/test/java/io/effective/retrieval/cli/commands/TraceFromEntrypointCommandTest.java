package io.effective.retrieval.cli.commands;

import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.core.runtime.trace.EntrypointTraceResult;
import io.effective.retrieval.core.runtime.trace.EntrypointTraceResult.EntrypointCandidate;
import io.effective.retrieval.core.runtime.trace.TraceResponseConfidence;
import io.effective.retrieval.core.runtime.trace.TraceResponseEnvelope;
import io.effective.retrieval.core.api.model.GenerationFreshnessState;
import io.effective.retrieval.cli.RetrievalCliFacade;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 169 (T038) — the trace-from-entrypoint command builds the shared controls and delegates to the
 * shared RetrievalService trace path (FR-015/SC-005).
 */
class TraceFromEntrypointCommandTest {

    @Test
    void commandBuildsControlsFromFlags() {
        TraceFromEntrypointCommand command = new TraceFromEntrypointCommand("/users/{id}", "GET", 4, 7,
                "cursor-1");
        RetrievalControls controls = command.controls();
        assertThat(controls.maxDepth()).isEqualTo(4);
        assertThat(controls.maxResults()).isEqualTo(7);
        assertThat(command.entrypoint()).isEqualTo("/users/{id}");
        assertThat(command.method()).isEqualTo("GET");
        assertThat(command.cursor()).isEqualTo("cursor-1");
    }

    @Test
    void facadeDelegatesTraceFromEntrypointToSharedService() {
        CapturingService service = new CapturingService();
        RetrievalCliFacade facade = new RetrievalCliFacade(service);

        facade.traceFromEntrypoint("/users/{id}", "GET", RetrievalControls.defaults(), null);

        assertThat(service.lastEntrypoint).isEqualTo("/users/{id}");
        assertThat(service.lastMethod).isEqualTo("GET");
    }

    private static EntrypointTraceResult result() {
        EntrypointCandidate candidate = new EntrypointCandidate("spring.endpoint:X", "spring.endpoint",
                "/users/{id}", 0, "reason", List.of("GET"), null, null);
        TraceResponseEnvelope envelope = new TraceResponseEnvelope("/users/{id}", 8, 20, null, false,
                TraceResponseConfidence.from(List.of()), GenerationFreshnessState.CURRENT, List.of(), null);
        return new EntrypointTraceResult(envelope, List.of(candidate), List.of(), List.of(), List.of());
    }

    private static final class CapturingService extends RetrievalService {
        private String lastEntrypoint;
        private String lastMethod;

        @Override
        public EntrypointTraceResult traceFromEntrypoint(String entrypoint, String method,
                RetrievalControls controls, String cursor) {
            this.lastEntrypoint = entrypoint;
            this.lastMethod = method;
            return result();
        }
    }
}
