package io.effective.retrieval.mcp;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.RetrievalStatus;
import java.lang.reflect.Method;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class AsyncIndexingStateMatrixTest {
    @Test
    void acceptedQueuedStateHasNoStartedAtAndOneBasedQueuePosition() throws Exception {
        Map<String, Object> payload = statusPayload(RetrievalStatus.async(
                "ACCEPTED",
                "/synthetic/project",
                "index-job-123e4567-e89b-12d3-a456-426614174000",
                null,
                null,
                "INDEXING",
                Instant.parse("2026-05-24T10:15:30Z"),
                null,
                null,
                1,
                0,
                List.of(),
                null));

        assertThat(payload).containsEntry("state", "ACCEPTED")
                .containsEntry("projectRoot", "/synthetic/project")
                .containsEntry("startedAt", null)
                .containsEntry("completedAt", null)
                .containsEntry("queuePosition", 1)
                .containsEntry("timeInStateSeconds", 0L);
    }

    @Test
    void foreignRunningStateAllowsNullJobIdAndDuplicateWriterDiagnostic() throws Exception {
        Map<String, Object> payload = statusPayload(RetrievalStatus.async(
                "RUNNING",
                "/synthetic/project",
                null,
                null,
                null,
                "INDEXING",
                Instant.parse("2026-05-24T10:15:30Z"),
                Instant.parse("2026-05-24T10:15:31Z"),
                null,
                null,
                4,
                List.of(diagnostic("index.duplicate_writer")),
                null));

        assertThat(payload).containsEntry("state", "RUNNING")
                .containsEntry("jobId", null)
                .containsEntry("queuePosition", null)
                .containsEntry("timeInStateSeconds", 4L);
        assertThat((List<?>) payload.get("diagnostics")).singleElement()
                .extracting("code")
                .isEqualTo("index.duplicate_writer");
    }

    @Test
    void terminalSucceededStateCarriesBothGenerationIdsAndCompletedAt() throws Exception {
        Map<String, Object> payload = statusPayload(RetrievalStatus.async(
                "SUCCEEDED",
                "/synthetic/project",
                "index-job-123e4567-e89b-12d3-a456-426614174000",
                "generation-artifacts",
                "generation-graph",
                "FRESH",
                Instant.parse("2026-05-24T10:15:30Z"),
                Instant.parse("2026-05-24T10:15:31Z"),
                Instant.parse("2026-05-24T10:15:40Z"),
                null,
                0,
                List.of(),
                null));

        assertThat(payload).containsEntry("state", "SUCCEEDED")
                .containsEntry("artifactGenerationId", "generation-artifacts")
                .containsEntry("graphGenerationId", "generation-graph")
                .containsEntry("queuePosition", null)
                .containsEntry("completedAt", "2026-05-24T10:15:40Z");
    }

    private Diagnostic diagnostic(String code) {
        return new Diagnostic(code, DiagnosticSeverity.WARN, "Synthetic async diagnostic.", List.of(), null,
                List.of(), "Poll index_status.", "generation-async", "async-indexing-state-matrix-test");
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> statusPayload(RetrievalStatus status) throws Exception {
        Method method = McpServerMain.class.getDeclaredMethod("statusPayload", RetrievalStatus.class);
        method.setAccessible(true);
        return (Map<String, Object>) method.invoke(null, status);
    }
}
