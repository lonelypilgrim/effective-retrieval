package io.effective.retrieval.core.runtime.stacktrace;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * Feature 193 — the thin shared facade behind BOTH the {@code explain_stack_trace} MCP tool and
 * the {@code explain-stack-trace} CLI command (constitution V; mirrors
 * {@code FindUnreferencedService}). Pins the active snapshot EXACTLY ONCE per call (182 lesson),
 * then runs the pure pipeline: validate → cap → parse → resolve → recommend. Stateless; never
 * throws — empty input yields the {@code explain_stack_trace.invalid_input} envelope, an unbound
 * project / missing or unreadable snapshot the {@code explain_stack_trace.not_indexed} envelope
 * (175 conventions).
 */
public final class StackTraceExplainService {

    private static final String PRODUCER = "explain-stack-trace";
    private static final ParsedTrace EMPTY_TRACE = new ParsedTrace(List.of(), List.of(),
            new ParsedTrace.ParseStats(0, 0, 0, 0, List.of(), null));

    private final StackTraceParser parser = new StackTraceParser();

    /** Explain with the raw size derived from the text itself (the MCP path). */
    public StackTraceExplainResult explain(Path projectRoot, String stackTrace,
                                           GraphSnapshotStore graphStore, String freshness) {
        long rawSize = stackTrace == null ? 0 : stackTrace.getBytes(StandardCharsets.UTF_8).length;
        return explain(projectRoot, stackTrace, rawSize, graphStore, freshness);
    }

    /**
     * Explain with an EXPLICIT raw input size — the CLI {@code --file} path reads only the capped
     * prefix from disk but reports the true file size in the truncation diagnostic honestly.
     */
    public StackTraceExplainResult explain(Path projectRoot, String stackTrace, long rawSizeBytes,
                                           GraphSnapshotStore graphStore, String freshness) {
        if (stackTrace == null || stackTrace.isBlank()) {
            return error(StackTraceExplainResult.STATUS_INVALID_INPUT, freshness,
                    "stackTrace is required and must contain at least one non-whitespace character "
                            + "(an empty input is an error, not a zero-frame success - FR-018).",
                    "Pass the raw Java stack trace text.");
        }
        GraphSnapshot snapshot = resolveSnapshot(projectRoot, graphStore);
        if (snapshot == null) {
            return error(StackTraceExplainResult.STATUS_NOT_INDEXED, freshness,
                    "No readable index for this project - frames cannot be resolved.",
                    "Index the project first (manage_project_index action=reindex) or bind the "
                            + "intended root via switch_project.");
        }
        ParsedTrace trace = parser.parse(stackTrace, rawSizeBytes);
        StackFrameResolver resolver = new StackFrameResolver(snapshot);
        List<FrameResolution> resolutions = resolver.resolveAll(trace.frames());
        Recommendation recommendation = StackTraceRecommender.recommend(trace, resolutions);
        return new StackTraceExplainResult(StackTraceExplainResult.STATUS_OK,
                snapshot.artifactGenerationId(), snapshot.graphGenerationId(), freshness,
                trace, resolutions, recommendation,
                StackTraceExplainResult.UnmappedSummary.tally(resolutions), List.of());
    }

    private StackTraceExplainResult error(String status, String freshness, String message,
                                          String recommendedAction) {
        Recommendation recommendation = new Recommendation(
                Recommendation.STATUS_NO_PROJECT_FRAME, null, null, null, null, null, null, null,
                "No frames were resolved: " + message, null);
        // The Diagnostic record requires a non-blank generationId; error envelopes have no pinned
        // snapshot, so the 191 "not-indexed" placeholder convention applies.
        Diagnostic diagnostic = new Diagnostic(status, DiagnosticSeverity.ERROR, message,
                List.of(), null, List.of(), recommendedAction, "not-indexed", PRODUCER);
        return new StackTraceExplainResult(status, null, null, freshness, EMPTY_TRACE, List.of(),
                recommendation, new StackTraceExplainResult.UnmappedSummary(0, 0, 0, 0, 0),
                List.of(diagnostic));
    }

    private static GraphSnapshot resolveSnapshot(Path projectRoot, GraphSnapshotStore graphStore) {
        if (projectRoot == null || graphStore == null) {
            return null;
        }
        Path snapshotPath = IndexingCoordinator.graphSnapshotPath(projectRoot);
        if (!Files.exists(snapshotPath)) {
            return null;
        }
        try {
            return graphStore.load(snapshotPath);
        } catch (RuntimeException ex) {
            return null;
        }
    }
}
