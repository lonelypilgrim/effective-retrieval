package io.effective.retrieval.javaparse.spi;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.ParseRunState;
import java.nio.file.Path;
import java.util.Objects;
import java.util.function.Consumer;

/**
 * Feature 241 (contracts/enricher-spi.md): the per-run inputs an enricher needs to decide availability
 * and resolve facts — the project root, the {@link ProjectProfile}, the shared {@link ParseRunState}
 * (where the ASM enricher caches its fact index), and a diagnostic sink. Neutral of any JavaParser/ASM
 * type so the SPI stays at the seam boundary.
 */
public record EnricherContext(
        Path projectRoot,
        ProjectProfile profile,
        ParseRunState runState,
        Consumer<Diagnostic> diagnosticSink
) {
    public EnricherContext {
        projectRoot = Objects.requireNonNull(projectRoot, "projectRoot");
        runState = Objects.requireNonNull(runState, "runState");
        diagnosticSink = diagnosticSink == null ? d -> { } : diagnosticSink;
    }

    /** Emit a diagnostic to the run's sink. */
    public void emit(Diagnostic diagnostic) {
        diagnosticSink.accept(diagnostic);
    }
}
