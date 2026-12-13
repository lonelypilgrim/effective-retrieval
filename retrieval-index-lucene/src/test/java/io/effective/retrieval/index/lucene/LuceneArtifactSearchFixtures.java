package io.effective.retrieval.index.lucene;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.RetrievalControls;
import java.util.List;
import java.util.Map;
import java.util.Set;

final class LuceneArtifactSearchFixtures {
    static final RetrievalControls DEFAULT_CONTROLS =
            new RetrievalControls(0.0, 20, 32768, 8, 8, 200, true, Set.of(), Set.of());

    private LuceneArtifactSearchFixtures() {
    }

    static Artifact artifact(
            String id,
            String kind,
            String module,
            String name,
            String qualifiedName,
            String searchableText,
            String sourceLocation
    ) {
        return artifact(id, kind, module, name, qualifiedName, searchableText, sourceLocation, "test-fixture");
    }

    /** Feature 091a: fixture variant that lets a test set the producer (for producerFilter coverage). */
    static Artifact artifact(
            String id,
            String kind,
            String module,
            String name,
            String qualifiedName,
            String searchableText,
            String sourceLocation,
            String producer
    ) {
        Evidence evidence = new Evidence("test-fixture", sourceLocation == null ? "missing" : sourceLocation,
                1, 1, name, "fixture", Confidence.EXACT);
        return new Artifact(id, kind, module, name, qualifiedName, "summary for " + name,
                searchableText, sourceLocation, Map.of(), producer, "generation-006", List.of(evidence));
    }
}
