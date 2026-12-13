package io.effective.retrieval.core.api.plugin;

import io.effective.retrieval.core.api.model.Artifact;
import java.nio.file.Path;
import java.util.List;

public interface ArtifactExtractor {
    List<Artifact> extract(Path projectRoot, ExtractionContext context);
}
