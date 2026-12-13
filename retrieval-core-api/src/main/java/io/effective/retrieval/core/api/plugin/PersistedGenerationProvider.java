package io.effective.retrieval.core.api.plugin;

import io.effective.retrieval.core.api.model.PersistedGenerationManifest;
import java.util.Optional;

public interface PersistedGenerationProvider {
    Optional<PersistedGenerationManifest> currentManifest();
}
