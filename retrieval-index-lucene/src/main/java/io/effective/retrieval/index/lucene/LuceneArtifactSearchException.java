package io.effective.retrieval.index.lucene;

import java.nio.file.Path;

public class LuceneArtifactSearchException extends IllegalStateException {
    private LuceneArtifactSearchException(String message, Throwable cause) {
        super(message, cause);
    }

    static LuceneArtifactSearchException save(Path workspace, Throwable cause) {
        return new LuceneArtifactSearchException("Unable to save Lucene artifact index " + workspace, cause);
    }

    static LuceneArtifactSearchException load(Path workspace, Throwable cause) {
        return new LuceneArtifactSearchException("Unable to load Lucene artifact index " + workspace, cause);
    }

    static LuceneArtifactSearchException load(Path workspace, String detail) {
        return new LuceneArtifactSearchException("Unable to load Lucene artifact index " + workspace + ": " + detail,
                null);
    }
}
