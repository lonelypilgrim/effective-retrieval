package io.effective.retrieval.mcp.index;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.IndexingValidationSummary;
import io.effective.retrieval.core.api.model.RetrievalStatus;
import io.effective.retrieval.core.runtime.index.AsyncIndexJobState;
import io.effective.retrieval.core.runtime.index.AsyncIndexJobStore;
import io.effective.retrieval.core.runtime.index.AsyncIndexState;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 532 (T007, plan D6, FR-008): the result file round-trips exactly as a persisted job state does, and
 * anything it cannot vouch for reads as unreadable.
 */
class IndexChildResultTest {
    private static final String JOB = "index-job-123e4567-e89b-12d3-a456-426614174000";

    @TempDir
    static Path shared;
    private static IndexingValidationSummary summary;
    private static String generation;

    @TempDir
    Path dir;

    @BeforeAll
    static void indexATinyProject() throws IOException {
        Path project = shared.resolve("project");
        Path source = project.resolve("src/main/java/a/A.java");
        Files.createDirectories(source.getParent());
        Files.writeString(project.resolve("pom.xml"), "<project><modelVersion>4.0.0</modelVersion></project>");
        Files.writeString(source, "package a;\n\npublic class A {\n    void run() {\n    }\n}\n");
        RetrievalStatus status = RetrievalRuntimeFactory.localDefault().create(project).indexProject(project);
        summary = status.validationSummary();
        generation = status.artifactGenerationId();
        assertThat(summary).isNotNull();
    }

    @Test
    void aWrittenResultReadsBackAsTheJobStoreRoundTripOfTheSameValues() {
        List<Diagnostic> diagnostics = List.of(
                new Diagnostic("index.some_warning", DiagnosticSeverity.WARN, "A warning.", List.of("a1"), "A.java:3",
                        List.of(), "Do the thing.", generation, "test-producer",
                        Map.of("count", 3L, "nested", Map.of("bytes", 5_000_000_000L, "origin", "operator"))),
                new Diagnostic("index.other", DiagnosticSeverity.INFO, "Info.", List.of(), null, List.of(), null,
                        generation, "test-producer"));
        Path file = dir.resolve("r.json");

        new IndexChildResult(JOB, IndexChildResult.Outcome.COMPLETED, generation, generation, diagnostics, summary,
                true).write(file);
        IndexChildResult.Read read = IndexChildResult.read(file, JOB);

        AsyncIndexJobStore store = new AsyncIndexJobStore();
        Path storeRoot = dir.resolve("store-root");
        Instant now = Instant.parse("2026-12-03T00:00:00Z");
        store.save(storeRoot, new AsyncIndexJobState(JOB, storeRoot.toString(), AsyncIndexState.SUCCEEDED, now, now,
                now, generation, generation, null, 0, diagnostics, summary));
        AsyncIndexJobState persisted = store.load(storeRoot).orElseThrow();

        assertThat(read.state()).isEqualTo(IndexChildResult.Read.State.READABLE);
        assertThat(read.result().diagnostics()).isEqualTo(persisted.diagnostics());
        assertThat(read.result().validationSummary()).isEqualTo(persisted.validationSummary());
        assertThat(read.result().validationSummary()).isEqualTo(summary);
        assertThat(read.result()).extracting(IndexChildResult::jobId, IndexChildResult::outcome,
                        IndexChildResult::artifactGenerationId, IndexChildResult::graphGenerationId,
                        IndexChildResult::refreshSucceeded)
                .containsExactly(JOB, IndexChildResult.Outcome.COMPLETED, generation, generation, true);
    }

    @Test
    void anAttemptFailedResultKeepsItsDiagnosticsInOrderAndNoGenerations() {
        List<Diagnostic> diagnostics = List.of(
                new Diagnostic("index.job_failed", DiagnosticSeverity.ERROR, "Background indexing failed: X",
                        List.of(), null, List.of(), "Retry.", "not-indexed", "async-indexing-coordinator"),
                new Diagnostic("index.second", DiagnosticSeverity.WARN, "Second.", List.of(), null, List.of(), null,
                        "not-indexed", "p"));
        Path file = dir.resolve("f.json");

        new IndexChildResult(JOB, IndexChildResult.Outcome.ATTEMPT_FAILED, null, null, diagnostics, null, false)
                .write(file);

        assertThat(IndexChildResult.read(file, JOB)).isEqualTo(IndexChildResult.Read.readable(
                new IndexChildResult(JOB, IndexChildResult.Outcome.ATTEMPT_FAILED, null, null, diagnostics, null,
                        false)));
    }

    @Test
    void aMissingFileIsAbsent() {
        assertThat(IndexChildResult.read(dir.resolve("none.json"), JOB)).isEqualTo(IndexChildResult.Read.absent());
    }

    @Test
    void anythingTheReaderCannotVouchForIsUnreadable() throws IOException {
        Path file = dir.resolve("r.json");
        new IndexChildResult(JOB, IndexChildResult.Outcome.COMPLETED, "g", "g", List.of(), null, true).write(file);
        String valid = Files.readString(file);

        assertThat(IndexChildResult.read(file, "index-job-other")).isEqualTo(IndexChildResult.Read.unreadable());

        for (String broken : List.of(
                valid.replace("er.index-child-result/1", "er.index-child-result/2"),
                valid.substring(0, valid.length() / 2),
                valid.replace("\"outcome\"", "\"outcomeX\""),
                valid.replace("COMPLETED", "MAYBE"),
                "",
                "[]")) {
            Files.writeString(file, broken);
            assertThat(IndexChildResult.read(file, JOB)).as(broken).isEqualTo(IndexChildResult.Read.unreadable());
        }
    }

    @Test
    void writingLeavesOnlyTheResultFileAndReplacesAnEarlierOne() throws IOException {
        Path file = dir.resolve("r.json");
        new IndexChildResult(JOB, IndexChildResult.Outcome.ATTEMPT_FAILED, null, null,
                List.of(new Diagnostic("index.a", DiagnosticSeverity.ERROR, "A.", List.of(), null, List.of(), null,
                        "not-indexed", "p")), null, false).write(file);
        new IndexChildResult(JOB, IndexChildResult.Outcome.COMPLETED, "g", "g", List.of(), null, true).write(file);

        try (Stream<Path> files = Files.list(dir)) {
            assertThat(files.map(p -> p.getFileName().toString()).toList()).containsExactly("r.json");
        }
        assertThat(IndexChildResult.read(file, JOB).result().outcome()).isEqualTo(IndexChildResult.Outcome.COMPLETED);
    }
}
