package io.effective.retrieval.tests.incremental;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.plugin.ArtifactExtractor;
import io.effective.retrieval.core.api.plugin.ExtractionContext;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.api.plugin.sdk.FileSelector;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 157 (T024/FR-012): the per-file-safety guard. Each plugin that DECLARES the
 * {@code PER_FILE_SAFE} capability MUST emit NOTHING for a file the (changed-file) selector excludes —
 * proving reloading an unchanged file's cached artifacts is sound. A producer that does NOT declare the
 * capability (the aggregator) emits for an excluded file and so MUST force a full rebuild. (Per-file-
 * safety is a plugin-declared capability read generically by core, not a hardcoded plugin-id list.)
 */
class PerFileSafeProducersGuardTest {

    private static void write(Path root, String rel, String content) throws IOException {
        Path file = root.resolve(rel);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }

    @Test
    void perFileSafePluginEmitsNothingForAnExcludedFile(@TempDir Path proj) throws IOException {
        write(proj, "included.node", "INC|Included|\n");
        write(proj, "excluded.node", "EXC|Excluded|\n");

        RetrievalPlugin plugin = new NodeFixturePlugin();
        ArtifactExtractor extractor = plugin.artifactExtractors().get(0);

        // A changed-file selector that accepts ONLY included.node. A genuinely per-file-safe extractor
        // must produce ZERO artifacts for the excluded file.
        ExtractionContext context = TestExtractionContexts.forProject(proj);
        context.setFileSelector(FileSelector.matchingExactly(java.util.Set.of("included.node")));

        List<Artifact> artifacts = extractor.extract(proj, context);
        assertThat(artifacts).extracting(Artifact::sourceLocation).containsExactly("included.node");
        assertThat(artifacts).noneMatch(a -> a.sourceLocation().equals("excluded.node"));
    }

    @Test
    void aggregatingProducerEmitsForExcludedFilesProvingItIsNotSafe(@TempDir Path proj) throws IOException {
        write(proj, "first.agg", "x\ny\n");
        write(proj, "second.agg", "z\n");

        RetrievalPlugin aggregator = new AggregatingFixturePlugin();
        ArtifactExtractor extractor = aggregator.artifactExtractors().get(0);

        // Restrict to ONLY first.agg; a per-file-safe extractor would then count only first.agg's lines.
        // The aggregator counts ALL .agg files (3 lines total), proving its output depends on an
        // EXCLUDED file — hence it must NOT be treated as per-file-safe.
        ExtractionContext context = TestExtractionContexts.forProject(proj);
        context.setFileSelector(FileSelector.matchingExactly(java.util.Set.of("first.agg")));

        List<Artifact> artifacts = extractor.extract(proj, context);
        assertThat(artifacts).hasSize(1);
        assertThat(artifacts.get(0).fields().get("totalLines")).isEqualTo(3); // counted the excluded file too
    }

    @Test
    void perFileSafetyIsAPluginDeclaredCapabilityNotACoreSideList() {
        // The per-file-safe NodeFixturePlugin DECLARES the capability; the aggregator does NOT — so the
        // router (which reads capabilities generically, naming no plugin id) engages incrementally only
        // for the former and falls back for the latter (proven by the fallback matrix). Core holds no
        // hardcoded plugin-id set (plugin-first modularity).
        assertThat(new NodeFixturePlugin().descriptor().capabilities())
                .contains(io.effective.retrieval.core.api.plugin.IncrementalCapabilities.PER_FILE_SAFE);
        assertThat(new AggregatingFixturePlugin().descriptor().capabilities())
                .doesNotContain(io.effective.retrieval.core.api.plugin.IncrementalCapabilities.PER_FILE_SAFE);
    }
}
