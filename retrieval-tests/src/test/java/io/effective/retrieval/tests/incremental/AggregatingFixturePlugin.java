package io.effective.retrieval.tests.incremental;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.plugin.ArtifactExtractor;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/**
 * Feature 157 oracle/guard fixture: a NON-per-file-safe (aggregating) plugin. It emits ONE
 * {@code test.summary} artifact attributed to the FIRST {@code .agg} file but DERIVED from the
 * content of ALL {@code .agg} files (a count of total lines across the whole tree). Because its
 * output for "file X" depends on OTHER files, reloading X's cached artifact would be STALE when a
 * sibling changes — so the coordinator MUST fall back to a full rebuild whenever it is active
 * (FR-012). It deliberately does NOT declare the {@code PER_FILE_SAFE} capability in its descriptor;
 * because not every active producer is per-file-safe, the fallback router routes to a full rebuild
 * (per-file-safety is a plugin-declared capability, not a hardcoded core-side plugin-id list).
 */
public final class AggregatingFixturePlugin implements RetrievalPlugin {

    static final String PLUGIN_ID = "maven"; // does NOT declare the PER_FILE_SAFE capability
    static final String KIND = "test.summary";
    static final String EXTENSION = ".agg";

    @Override
    public PluginDescriptor descriptor() {
        return new PluginDescriptor(PLUGIN_ID, "0.1.0", List.of(), List.of(),
                List.of(KIND), List.of(), List.of(), List.of(), List.of(), List.of());
    }

    @Override
    public List<ArtifactExtractor> artifactExtractors() {
        return List.of((projectRoot, context) -> {
            List<Path> aggFiles = new ArrayList<>();
            try (Stream<Path> walk = Files.walk(projectRoot)) {
                walk.filter(Files::isRegularFile)
                        .filter(p -> p.getFileName().toString().endsWith(EXTENSION))
                        .sorted()
                        .forEach(aggFiles::add);
            } catch (IOException ex) {
                throw new UncheckedIOException(ex);
            }
            if (aggFiles.isEmpty()) {
                return List.of();
            }
            int totalLines = 0;
            for (Path p : aggFiles) {
                try {
                    totalLines += Files.readAllLines(p).size();
                } catch (IOException ex) {
                    throw new UncheckedIOException(ex);
                }
            }
            // Attribute the aggregate to the FIRST .agg file, but its value depends on ALL of them.
            String firstRel = projectRoot.relativize(aggFiles.get(0)).toString().replace('\\', '/');
            Evidence ev = new Evidence(PLUGIN_ID, firstRel, 1, 1, "total=" + totalLines,
                    "aggregate over all .agg files", Confidence.HEURISTIC);
            return List.of(new Artifact(KIND + ":total", KIND, "root", "Total",
                    "total", "aggregate total " + totalLines, "lines " + totalLines, firstRel,
                    Map.of("totalLines", totalLines), PLUGIN_ID, "gen-fixture", List.of(ev)));
        });
    }
}
