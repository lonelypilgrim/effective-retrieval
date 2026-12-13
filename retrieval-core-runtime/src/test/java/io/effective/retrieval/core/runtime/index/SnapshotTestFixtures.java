package io.effective.retrieval.core.runtime.index;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.plugin.ArtifactExtractor;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import java.util.List;
import java.util.Map;

/**
 * Shared test fixtures for snapshot tests (feature 094).
 */
public final class SnapshotTestFixtures {

    private SnapshotTestFixtures() {}

    /** A minimal plugin that produces one java.class artifact. Used across snapshot tests. */
    public static class MinimalPlugin implements RetrievalPlugin {
        @Override
        public PluginDescriptor descriptor() {
            return new PluginDescriptor("minimal-snap", "0.1.0",
                    List.of(), List.of(), List.of("java.class"), List.of(), List.of(),
                    List.of(), List.of(), List.of());
        }

        @Override
        public List<ArtifactExtractor> artifactExtractors() {
            return List.of((root, ctx) -> List.of(
                    new Artifact("java.class:com.example.App", "java.class",
                            "root", "App", "com.example.App", "App",
                            "App class", "src/main/java/App.java:L1-L1",
                            Map.of(), "minimal-snap", "snap-gen-placeholder",
                            List.of(new Evidence("minimal-snap", "src/main/java/App.java",
                                    1, 1, "class App", "minimal-snap", Confidence.EXACT)))
            ));
        }
    }

    /** A plugin that tracks how many times extractors were called. */
    public static class TrackingPlugin implements RetrievalPlugin {
        private int callCount = 0;

        public int callCount() {
            return callCount;
        }

        @Override
        public PluginDescriptor descriptor() {
            return new PluginDescriptor("tracking-snap", "0.1.0",
                    List.of(), List.of(), List.of("java.class"), List.of(), List.of(),
                    List.of(), List.of(), List.of());
        }

        @Override
        public List<ArtifactExtractor> artifactExtractors() {
            return List.of((root, ctx) -> {
                callCount++;
                return List.of(
                        new Artifact("java.class:com.example.App", "java.class",
                                "root", "App", "com.example.App", "App",
                                "App class", "src/main/java/App.java:L1-L1",
                                Map.of(), "tracking-snap", "snap-gen-placeholder",
                                List.of(new Evidence("tracking-snap", "src/main/java/App.java",
                                        1, 1, "class App", "tracking-snap", Confidence.EXACT)))
                );
            });
        }
    }
}
