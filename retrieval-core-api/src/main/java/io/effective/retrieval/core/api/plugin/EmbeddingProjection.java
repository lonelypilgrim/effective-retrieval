package io.effective.retrieval.core.api.plugin;

import io.effective.retrieval.core.api.model.Artifact;

/** Optional bounded input preparation. No authority to read files, select models or execute inference. */
public interface EmbeddingProjection {
    String kind();
    String revision();
    /** Optional deterministic alternative after full projection validation. */
    default String compact(Artifact artifact) {return "";}
    String prepare(Artifact artifact,String selectedSource,String generation);
}
