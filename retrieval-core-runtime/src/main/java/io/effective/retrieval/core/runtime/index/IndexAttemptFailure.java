package io.effective.retrieval.core.runtime.index;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.IndexingAbort;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.api.plugin.ParseRunState;
import java.util.List;
import java.util.Map;

/** A failed attempt with an actionable diagnostic for the CLI and MCP. */
public final class IndexAttemptFailure extends IndexingException {
    private final Diagnostic diagnostic;
    private final java.util.List<Diagnostic> diagnostics;

    public IndexAttemptFailure(Diagnostic diagnostic) {
        this(diagnostic, null);
    }

    public IndexAttemptFailure(Diagnostic diagnostic, Throwable cause) {
        this(diagnostic, cause, java.util.List.of());
    }

    /**
     * Feature 532: a failure carrying diagnostics another process already produced (the reindex child's
     * {@code ATTEMPT_FAILED} result), in their order. The list must not be empty.
     */
    public static IndexAttemptFailure of(java.util.List<Diagnostic> diagnostics) {
        if (diagnostics == null || diagnostics.isEmpty()) {
            throw new IllegalArgumentException("diagnostics must not be empty");
        }
        return new IndexAttemptFailure(diagnostics.get(0), null, diagnostics.subList(1, diagnostics.size()));
    }

    IndexAttemptFailure(Diagnostic diagnostic, Throwable cause, java.util.List<Diagnostic> context) {
        super(diagnostic.message(), cause);
        this.diagnostics = java.util.stream.Stream.concat(java.util.stream.Stream.of(diagnostic), context.stream())
                .toList();
        this.diagnostic = diagnostic;
    }

    static String fingerprint(RetrievalPlugin plugin, ProjectProfile profile, ParseRunState state, String generation) {
        try {
            return plugin.indexInputFingerprint(profile);
        } catch (IndexingAbort abort) {
            state.releaseTransient();
            throw new IndexAttemptFailure(restamp(abort.diagnostic(), generation), abort);
        }
    }

    private static Diagnostic restamp(Diagnostic supplied, String generation) {
        return new Diagnostic(supplied.code(), supplied.severity(), supplied.message(),
                supplied.affectedArtifactIds(), supplied.sourceLocation(), supplied.evidence(),
                supplied.recommendedAction(), generation, supplied.producer(), supplied.details());
    }

    static void abortExtraction(RuntimeException failure, ParseRunState state, String generation,
            String projectLinkProducer, List<Diagnostic> context) {
        Diagnostic diagnostic;
        if (failure instanceof IndexingAbort abort) {
            diagnostic = restamp(abort.diagnostic(), generation);
        } else if (projectLinkProducer != null) {
            diagnostic = new Diagnostic("index.link_extraction_refused", DiagnosticSeverity.ERROR,
                    "Project-wide link analysis failed before publication.", List.of(), null, List.of(),
                    "Resolve the extractor failure and reindex.", generation, "indexing-coordinator",
                    Map.of("pluginId", projectLinkProducer));
        } else {
            return;
        }
        state.releaseTransient();
        throw new IndexAttemptFailure(diagnostic, failure, context);
    }

    public java.util.List<Diagnostic> diagnostics() {
        return diagnostics;
    }

    public Diagnostic diagnostic() {
        return diagnostic;
    }
}
