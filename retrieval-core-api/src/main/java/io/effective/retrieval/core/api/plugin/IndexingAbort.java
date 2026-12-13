package io.effective.retrieval.core.api.plugin;

import io.effective.retrieval.core.api.model.Diagnostic;
import java.util.Objects;

/** An extractor cannot safely complete this index attempt. No replacement facts may be published. */
public final class IndexingAbort extends RuntimeException {
    private final Diagnostic diagnostic;

    public IndexingAbort(Diagnostic diagnostic) {
        super(Objects.requireNonNull(diagnostic, "diagnostic").message());
        this.diagnostic = diagnostic;
    }

    public Diagnostic diagnostic() {
        return diagnostic;
    }
}
