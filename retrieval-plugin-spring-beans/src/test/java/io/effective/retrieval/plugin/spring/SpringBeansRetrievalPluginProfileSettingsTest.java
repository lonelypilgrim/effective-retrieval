package io.effective.retrieval.plugin.spring;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.ArtifactLookupResult;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.model.ResolutionState;
import io.effective.retrieval.core.api.plugin.ArtifactExtractor;
import io.effective.retrieval.core.api.plugin.ExtractionContext;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

class SpringBeansRetrievalPluginProfileSettingsTest {

    @TempDir
    Path projectRoot;

    @Test
    void springBeansPluginReceivesForwardCompatibleSettingsKey() {
        Map<String, Object> pluginSettings = Map.of(
                "spring-beans", Map.of("future-key", "future-value", "another-key", 42)
        );
        ProjectProfile profile = new ProjectProfile(
                "test", projectRoot, List.of(), List.of(), pluginSettings, List.of(), Map.of(), "test-gen"
        );
        SpringBeansRetrievalPlugin plugin = new SpringBeansRetrievalPlugin();

        List<Artifact> allArtifacts = new ArrayList<>();
        assertThatCode(() -> {
            for (ArtifactExtractor extractor : plugin.artifactExtractors()) {
                ExtractionContext context = new ExtractionContext(profile,
                        query -> new ArtifactLookupResult(query, List.of(), ResolutionState.UNRESOLVED, List.of()));
                List<Artifact> extracted = extractor.extract(projectRoot, context);
                if (extracted != null) {
                    allArtifacts.addAll(extracted);
                }
            }
        }).doesNotThrowAnyException();

        assertThat(allArtifacts).isEmpty();
    }
}
