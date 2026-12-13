package io.effective.retrieval.tests.incremental;

import io.effective.retrieval.core.api.model.ArtifactLookupResult;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.model.ResolutionState;
import io.effective.retrieval.core.api.plugin.ArtifactLookup;
import io.effective.retrieval.core.api.plugin.ExtractionContext;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

/** Feature 157 test helper: a minimal {@link ExtractionContext} over a project root. */
final class TestExtractionContexts {

    private TestExtractionContexts() {
    }

    static ExtractionContext forProject(Path projectRoot) {
        ProjectProfile profile = new ProjectProfile("default", projectRoot, List.of(), List.of(),
                Map.of(), List.of(), Map.of(), "gen-test");
        ArtifactLookup lookup = query -> new ArtifactLookupResult(query, List.of(),
                ResolutionState.UNRESOLVED, List.of());
        return new ExtractionContext(profile, lookup);
    }
}
