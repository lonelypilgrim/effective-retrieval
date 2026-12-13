package io.effective.retrieval.core.api.plugin;

import io.effective.retrieval.core.api.model.ArtifactLookupResult;
import io.effective.retrieval.core.api.model.ResolutionQuery;

public interface ArtifactLookup {
    ArtifactLookupResult resolve(ResolutionQuery query);
}
