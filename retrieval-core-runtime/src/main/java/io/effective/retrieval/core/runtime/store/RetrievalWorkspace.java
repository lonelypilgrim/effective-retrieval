package io.effective.retrieval.core.runtime.store;

import java.nio.file.Path;

public record RetrievalWorkspace(Path root) {
    public Path luceneIndex() {
        return root.resolve("lucene");
    }

    public Path graphSnapshot() {
        return root.resolve("graph").resolve("graph-snapshot.json");
    }

    public Path generationManifest() {
        return root.resolve("generation.json");
    }

    public Path diagnostics() {
        return root.resolve("diagnostics.json");
    }
}
