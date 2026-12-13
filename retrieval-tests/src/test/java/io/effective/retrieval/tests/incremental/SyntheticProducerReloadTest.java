package io.effective.retrieval.tests.incremental;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.plugin.ArtifactExtractor;
import io.effective.retrieval.core.api.plugin.IncrementalCapabilities;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.index.FileFactCache;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 355 (FR-009), as the spec asks for it: <b>a synthetic per-file-safe plugin that mints under
 * a producer id which is not its own</b>, driven through a real {@link IndexingCoordinator}.
 *
 * <p>Everything else in this feature tests the mechanism from one side or the other — the reload
 * predicate on string lists, the factory in isolation, the real properties plugin end to end. None of
 * them pins the two things in between: that {@code FileFactEntry.producerPluginIds} is populated from
 * {@code Artifact.producer()} (so it holds producer strings, not plugin ids), and that the reload site
 * passes the right plugin-id collection to the predicate. Both are assumptions this feature's fix
 * rests on, and the first was wrong in the fix's own first draft.
 *
 * <p>Deliberately generic: no real plugin appears here. If a future plugin mints under a synthetic
 * producer, this is the test that says whether the incremental path keeps its artifacts.
 */
class SyntheticProducerReloadTest {

    private static final String PLUGIN_ID = "synthetic-fixture";
    /** Not the plugin id — the whole point. */
    private static final String SYNTHETIC_PRODUCER = "synthetic-derived";
    private static final String EXTENSION = ".synth";

    /**
     * Emits TWO artifacts per {@code *.synth} file: one under the plugin's own id, one under a
     * synthetic producer. The pair is what makes the test discriminating — before this feature the
     * first survived an incremental reload and the second silently did not.
     */
    private static final class SyntheticPlugin implements RetrievalPlugin {
        @Override
        public PluginDescriptor descriptor() {
            return new PluginDescriptor(PLUGIN_ID, "0.1.0", List.of(), List.of(),
                    List.of("test.own", "test.derived"), List.of(), List.of(), List.of(), List.of(),
                    List.of(), List.of(), List.of(), List.of(),
                    List.of(IncrementalCapabilities.PER_FILE_SAFE), List.of());
        }

        @Override
        public List<ArtifactExtractor> artifactExtractors() {
            return List.of((projectRoot, context) -> {
                List<Artifact> artifacts = new ArrayList<>();
                try (Stream<Path> files = Files.walk(projectRoot)) {
                    files.filter(p -> p.toString().endsWith(EXTENSION)).sorted().forEach(file -> {
                        String rel = projectRoot.relativize(file).toString().replace('\\', '/');
                        if (!context.accepts(rel)) {
                            return;
                        }
                        String name;
                        try {
                            name = Files.readString(file).strip();
                        } catch (IOException ex) {
                            throw new UncheckedIOException(ex);
                        }
                        artifacts.add(artifact("test.own:" + name, "test.own", name, rel, PLUGIN_ID));
                        artifacts.add(artifact("test.derived:" + name, "test.derived", name, rel,
                                SYNTHETIC_PRODUCER));
                    });
                } catch (IOException ex) {
                    throw new UncheckedIOException(ex);
                }
                return artifacts;
            });
        }

        private static Artifact artifact(String id, String kind, String name, String rel, String producer) {
            Evidence evidence = new Evidence(producer, rel, 1, 1, name, "declared", Confidence.EXACT);
            return new Artifact(id, kind, "root", name, name, "summary", name, rel, Map.of(),
                    producer, "gen-1", List.of(evidence));
        }
    }

    private static io.effective.retrieval.core.runtime.index.IndexingManifest index(Path root,
            boolean force) {
        return new IndexingCoordinator(new LuceneArtifactSearch(), new GraphSnapshotStore(),
                new IndexingManifestStore(), List.of(new SyntheticPlugin())).index(root, force);
    }

    /** I6: a comparison that was secretly full-vs-full proves nothing about the reload. */
    private static void assertTookIncrementalPath(
            io.effective.retrieval.core.runtime.index.IndexingManifest manifest) {
        assertThat(IncrementalOracleHarness.runType(manifest))
                .isEqualTo(IncrementalOracleHarness.RunType.INCREMENTAL_REINDEX);
    }

    private static GraphSnapshot snapshot(Path root) {
        return new GraphSnapshotStore().load(root.resolve(".effective-retrieval/graph-snapshot.json"));
    }

    private static List<String> ids(Path root) {
        return java.util.stream.StreamSupport.stream(snapshot(root).artifacts().spliterator(), false)
                .map(Artifact::id).sorted().toList();
    }

    private static void write(Path root, String rel, String content) throws IOException {
        Path file = root.resolve(rel);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }

    @org.junit.jupiter.api.Test
    void theCacheRecordsProducerStringsNotPluginIds(@org.junit.jupiter.api.io.TempDir Path root)
            throws IOException {
        write(root, "a.synth", "alpha");
        index(root, true);

        Optional<FileFactCache.CacheContents> cache =
                FileFactCache.load(root.resolve(".effective-retrieval"));
        assertThat(cache).isPresent();
        assertThat(cache.get().entries().get("a.synth").producerPluginIds())
                .as("the field is named producerPluginIds but is populated from Artifact.producer(), "
                        + "which is the fact the reload rule has to be written around — the fix's own "
                        + "first draft assumed otherwise and changed nothing")
                .containsExactlyInAnyOrder(PLUGIN_ID, SYNTHETIC_PRODUCER);
    }

    /**
     * FR-009, the behaviour itself: an artifact minted under a producer that is no plugin's id must
     * survive an incremental re-index driven by an edit to a DIFFERENT file.
     */
    @org.junit.jupiter.api.Test
    void anArtifactMintedUnderASyntheticProducerSurvivesAnIncrementalReindex(
            @org.junit.jupiter.api.io.TempDir Path root) throws IOException {
        write(root, "a.synth", "alpha");
        write(root, "b.synth", "beta");
        index(root, true);

        List<String> full = ids(root);
        assertThat(full).containsExactly(
                "test.derived:alpha", "test.derived:beta", "test.own:alpha", "test.own:beta");

        // Edit ONE file; the other is unchanged and must be reloaded from the cache in its entirety.
        write(root, "b.synth", "beta2");
        assertTookIncrementalPath(index(root, false));

        assertThat(ids(root))
                .as("test.derived:alpha comes only from the cache — its file did not change and its "
                        + "producer is no plugin's id. Before feature 355 it was dropped here.")
                .containsExactly(
                        "test.derived:alpha", "test.derived:beta2", "test.own:alpha", "test.own:beta2");
    }

    /**
     * Feature 162 FR-011, which feature 355 nearly broke one line below its own fix. The reloaded
     * artifact's producer is not a plugin id, so the manifest's per-plugin attribution lookup — keyed
     * by plugin id — missed it. Pre-355 the artifact was absent from the graph AND the count, which is
     * consistently wrong; the fix would have made it present in the graph and missing from the count,
     * which is the state FR-011 exists to forbid.
     *
     * <p>Asserted against a FULL REBUILD's count rather than a constant, because that is what FR-011
     * actually promises.
     */
    @org.junit.jupiter.api.Test
    void theManifestCountsAReloadedSyntheticProducerArtifact(
            @org.junit.jupiter.api.io.TempDir Path incremental,
            @org.junit.jupiter.api.io.TempDir Path fresh) throws IOException {
        write(incremental, "a.synth", "alpha");
        write(incremental, "b.synth", "beta");
        index(incremental, true);
        write(incremental, "b.synth", "beta2");
        var incrementalManifest = index(incremental, false);
        assertTookIncrementalPath(incrementalManifest);

        write(fresh, "a.synth", "alpha");
        write(fresh, "b.synth", "beta2");
        var fullManifest = index(fresh, true);

        assertThat(incrementalManifest.pluginStatuses()).singleElement()
                .satisfies(status -> assertThat(status.artifactCount())
                        .as("the reloaded test.derived artifact carries a producer that is no plugin's "
                                + "id; it must still be credited to the plugin that owns its file, or "
                                + "the incremental manifest under-counts against the full rebuild")
                        .isEqualTo(fullManifest.pluginStatuses().getFirst().artifactCount()));
        assertThat(fullManifest.pluginStatuses().getFirst().artifactCount()).isEqualTo(4);
    }

    /**
     * TQ-006, discharged through the oracle harness rather than beside it. `ids()` comparisons catch a
     * missing artifact; {@link IncrementalOracleHarness}'s dimensions catch a divergent one — canonical
     * survivor including `sourceLocation`, `fields` and `duplicateOccurrenceCount`, plus sorted merged
     * evidence and the link multiset. C1 (the manifest under-count) was exactly the class of
     * divergence an id-set assertion cannot see, which is why this case exists as well as the one
     * below.
     */
    @org.junit.jupiter.api.Test
    void theSyntheticProducerEditClassSatisfiesTheFullRebuildOracle(
            @org.junit.jupiter.api.io.TempDir Path incremental,
            @org.junit.jupiter.api.io.TempDir Path fresh) throws IOException {
        write(incremental, "a.synth", "alpha");
        write(incremental, "b.synth", "beta");
        index(incremental, true);
        write(incremental, "b.synth", "beta2");
        assertTookIncrementalPath(index(incremental, false));

        write(fresh, "a.synth", "alpha");
        write(fresh, "b.synth", "beta2");
        index(fresh, true);

        var incrementalCapture = IncrementalOracleHarness.capture(incremental);
        var fullCapture = IncrementalOracleHarness.capture(fresh);
        assertThat(incrementalCapture.artifactsById())
                .as("canonical survivor per id — sourceLocation, fields, dupCount and sorted evidence, "
                        + "not just the id set")
                .isEqualTo(fullCapture.artifactsById());
        assertThat(incrementalCapture.linksByKey()).isEqualTo(fullCapture.linksByKey());
    }

    /** And the incremental result equals a full rebuild of the same edited tree. */
    @org.junit.jupiter.api.Test
    void theIncrementalResultEqualsAFullRebuildOfTheSameTree(
            @org.junit.jupiter.api.io.TempDir Path incremental,
            @org.junit.jupiter.api.io.TempDir Path fresh) throws IOException {
        write(incremental, "a.synth", "alpha");
        write(incremental, "b.synth", "beta");
        index(incremental, true);
        write(incremental, "b.synth", "beta2");
        assertTookIncrementalPath(index(incremental, false));

        write(fresh, "a.synth", "alpha");
        write(fresh, "b.synth", "beta2");
        index(fresh, true);

        assertThat(ids(incremental)).isEqualTo(ids(fresh));
    }
}
