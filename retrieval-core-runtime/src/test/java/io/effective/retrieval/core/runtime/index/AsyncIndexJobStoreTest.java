package io.effective.retrieval.core.runtime.index;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AsyncIndexJobStoreTest {
    @TempDir
    Path projectRoot;

    @Test
    void saveAndLoadPreservesAsyncJobStateFieldsExactly() {
        AsyncIndexJobStore store = new AsyncIndexJobStore();
        AsyncIndexJobState state = new AsyncIndexJobState(
                "index-job-123e4567-e89b-12d3-a456-426614174000",
                projectRoot.toString(),
                AsyncIndexState.ACCEPTED,
                Instant.parse("2026-05-24T10:15:30Z"),
                null,
                null,
                null,
                null,
                1,
                0,
                List.of(diagnostic("index.queued", "queued-generation")),
                null);

        store.save(projectRoot, state);

        assertThat(store.load(projectRoot)).contains(state);
        assertThat(Files.exists(AsyncIndexJobStore.statePath(projectRoot))).isTrue();
    }

    @Test
    void rejectsInvalidJobIdBeforePersistingState() {
        AsyncIndexJobStore store = new AsyncIndexJobStore();
        AsyncIndexJobState state = new AsyncIndexJobState(
                "job-123",
                projectRoot.toString(),
                AsyncIndexState.RUNNING,
                Instant.parse("2026-05-24T10:15:30Z"),
                Instant.parse("2026-05-24T10:15:31Z"),
                null,
                null,
                null,
                null,
                5,
                List.of(),
                null);

        assertThatThrownBy(() -> store.save(projectRoot, state))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("index-job-<uuid>");
        assertThat(store.load(projectRoot)).isEmpty();
    }

    @Test
    void terminalSucceededStateRequiresCompletedGenerationIdsAndCompletedAt() {
        AsyncIndexJobStore store = new AsyncIndexJobStore();
        AsyncIndexJobState state = new AsyncIndexJobState(
                "index-job-123e4567-e89b-12d3-a456-426614174000",
                projectRoot.toString(),
                AsyncIndexState.SUCCEEDED,
                Instant.parse("2026-05-24T10:15:30Z"),
                Instant.parse("2026-05-24T10:15:31Z"),
                null,
                "generation-artifacts",
                null,
                null,
                2,
                List.of(),
                null);

        assertThatThrownBy(() -> store.save(projectRoot, state))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("graphGenerationId")
                .hasMessageContaining("completedAt");
    }

    @Test
    void atomicSaveDoesNotLeaveSiblingTempFilesVisible() throws Exception {
        AsyncIndexJobStore store = new AsyncIndexJobStore();
        AsyncIndexJobState state = new AsyncIndexJobState(
                "index-job-123e4567-e89b-12d3-a456-426614174000",
                projectRoot.toString(),
                AsyncIndexState.REUSED,
                Instant.parse("2026-05-24T10:15:30Z"),
                null,
                Instant.parse("2026-05-24T10:15:31Z"),
                "generation-artifacts",
                "generation-graph",
                null,
                0,
                List.of(),
                null);

        store.save(projectRoot, state);

        Path statePath = AsyncIndexJobStore.statePath(projectRoot);
        assertThat(Files.list(statePath.getParent())
                .map(path -> path.getFileName().toString())
                .filter(name -> name.endsWith(".tmp"))
                .toList()).isEmpty();
        assertThat(store.load(projectRoot)).contains(state);
    }

    private Diagnostic diagnostic(String code, String generationId) {
        return new Diagnostic(code, DiagnosticSeverity.INFO, "Synthetic async indexing diagnostic.", List.of(),
                null, List.of(), "Poll index_status.", generationId, "async-index-job-store-test");
    }
}
