package io.effective.retrieval.core.runtime.index;

import com.fasterxml.jackson.databind.exc.InvalidDefinitionException;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import java.io.IOException;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

class AsyncJobStateWriteFailureTest {
    private static final Instant REQUESTED = Instant.parse("2026-11-10T00:00:00Z");
    private static final String OTHER_ATTEMPT =
            "async-index-job.json.00000000-0000-0000-0000-000000000001.tmp";

    @TempDir
    Path root;

    @Test
    void failedMoveRemovesOnlyOwnedTempAndAllowsExactRetry() throws IOException {
        var store = new AsyncIndexJobStore();
        var intended = running(root);
        Path destination = AsyncIndexJobStore.statePath(root);
        Files.createDirectories(destination);
        Path sentinel = Files.writeString(destination.resolve("existing-state.txt"), "retained destination");
        Path unrelated = Files.writeString(destination.resolveSibling(OTHER_ATTEMPT), "other attempt");

        IndexingException failure = assertThrows(IndexingException.class, () -> store.save(root, intended));

        assertSaveFailure(failure, destination);
        assertThat(failure.getCause()).isInstanceOf(FileSystemException.class).hasNoCause();
        assertThat(destination).isDirectory();
        assertThat(Files.readString(sentinel)).isEqualTo("retained destination");
        assertThat(children(destination)).containsExactly("existing-state.txt");
        assertThat(Files.readString(unrelated)).isEqualTo("other attempt");
        // The actual move fails on a nonempty directory; this does not claim coverage of the
        // AtomicMoveNotSupportedException fallback or depend on filesystem permission enforcement.
        assertThat(children(destination.getParent())).containsExactly("async-index-job.json", OTHER_ATTEMPT);

        Files.delete(sentinel);
        Files.delete(destination);
        store.save(root, intended);

        assertThat(destination).isRegularFile();
        assertThat(store.load(root)).contains(intended);
        assertThat(Files.readString(unrelated)).isEqualTo("other attempt");
        assertThat(children(destination.getParent())).containsExactly("async-index-job.json", OTHER_ATTEMPT);
    }

    @Test
    void failedSerializationPreservesPriorBytesAndRemovesOnlyOwnedTempBeforeRetry() throws IOException {
        var store = new AsyncIndexJobStore();
        var prior = accepted(root);
        store.save(root, prior);
        Path destination = AsyncIndexJobStore.statePath(root);
        byte[] committedBytes = Files.readAllBytes(destination);
        Path unrelated = Files.writeString(destination.resolveSibling(OTHER_ATTEMPT), "unrelated partial state");
        var intended = running(root);
        var unserializable = intended.withDiagnostics(List.of(new Diagnostic(
                "index.write_fixture", DiagnosticSeverity.WARN, "Unsupported detail value.", List.of(),
                null, List.of(), "Retry with serializable details.", "generation-prior", "state-write-fixture",
                Map.of("unserializable", new Object()))));

        IndexingException failure = assertThrows(IndexingException.class,
                () -> store.save(root, unserializable));

        assertSaveFailure(failure, destination);
        assertThat(failure.getCause()).isExactlyInstanceOf(InvalidDefinitionException.class)
                .hasMessageContaining("No serializer found for class java.lang.Object")
                .hasNoCause();
        assertThat(Files.readAllBytes(destination)).isEqualTo(committedBytes);
        assertThat(store.load(root)).contains(prior);
        assertThat(Files.readString(unrelated)).isEqualTo("unrelated partial state");
        assertThat(children(destination.getParent())).containsExactly("async-index-job.json", OTHER_ATTEMPT);

        store.save(root, intended);

        assertThat(store.load(root)).contains(intended);
        assertThat(Files.readAllBytes(destination)).isNotEqualTo(committedBytes);
        assertThat(Files.readString(unrelated)).isEqualTo("unrelated partial state");
        assertThat(children(destination.getParent())).containsExactly("async-index-job.json", OTHER_ATTEMPT);
    }

    @Test
    void invalidIdentityIsRejectedBeforeCreatingRootOrWorkspace() {
        Path absentRoot = root.resolve("not-created");
        var invalid = new AsyncIndexJobState("not-a-job-id", absentRoot.toString(), AsyncIndexState.ACCEPTED,
                REQUESTED, null, null, null, null, 1, 0, List.of(), null, "queued");
        var store = new AsyncIndexJobStore();

        IllegalArgumentException failure = assertThrows(IllegalArgumentException.class,
                () -> store.save(absentRoot, invalid));

        assertThat(failure).hasMessage("jobId must use index-job-<uuid> format").hasNoCause();
        assertThat(failure.getSuppressed()).isEmpty();
        assertThat(absentRoot).doesNotExist();
        assertThat(AsyncIndexJobStore.statePath(absentRoot).getParent()).doesNotExist();
        assertThat(store.load(absentRoot)).isEmpty();
    }

    @Test
    void refusedTempDeletionIsSuppressedOnThePrimaryFailureAndAbsentTempAddsNothing() throws IOException {
        Path refused = Files.createDirectories(root.resolve("async-index-job.json.refused.tmp"));
        Path child = Files.writeString(refused.resolve("keeps-directory-nonempty"), "child");
        IOException primary = new IOException("primary write failure");

        AsyncIndexJobStore.deleteOwnedTemp(refused, primary);

        assertThat(primary).hasMessage("primary write failure").hasNoCause();
        assertThat(primary.getSuppressed()).singleElement()
                .isInstanceOf(java.nio.file.DirectoryNotEmptyException.class);
        assertThat(Files.readString(child)).isEqualTo("child");

        IllegalStateException absentPrimary = new IllegalStateException("primary");
        AsyncIndexJobStore.deleteOwnedTemp(root.resolve("never-allocated.tmp"), absentPrimary);
        assertThat(absentPrimary.getSuppressed()).isEmpty();
    }

    private static void assertSaveFailure(IndexingException failure, Path destination) {
        assertThat(failure).isExactlyInstanceOf(IndexingException.class)
                .hasMessage("Unable to save async index job state " + destination)
                .hasCauseInstanceOf(IOException.class);
        assertThat(failure.getSuppressed()).isEmpty();
        assertThat(failure.getCause().getSuppressed()).isEmpty();
    }

    private static List<String> children(Path directory) throws IOException {
        try (var children = Files.list(directory)) {
            return children.map(path -> path.getFileName().toString()).sorted().toList();
        }
    }

    private static AsyncIndexJobState accepted(Path projectRoot) {
        return new AsyncIndexJobState("index-job-123e4567-e89b-12d3-a456-426614174000",
                projectRoot.toString(), AsyncIndexState.ACCEPTED, REQUESTED, null, null,
                null, null, 3, 0, List.of(), null, "queued");
    }

    private static AsyncIndexJobState running(Path projectRoot) {
        return new AsyncIndexJobState("index-job-123e4567-e89b-12d3-a456-426614174001",
                projectRoot.toString(), AsyncIndexState.RUNNING, REQUESTED.plusSeconds(10),
                REQUESTED.plusSeconds(11), null, "generation-prior", "generation-prior", null, 7,
                List.of(new Diagnostic("index.write_fixture", DiagnosticSeverity.INFO,
                        "State saved after retry.", List.of(), null, List.of(), "Inspect the job.",
                        "generation-prior", "state-write-fixture", Map.of("attempt", 2))),
                null, "publication-before-retry");
    }
}
