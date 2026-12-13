package io.effective.retrieval.tests.incremental;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.plugin.ArtifactExtractor;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import io.effective.retrieval.tests.incremental.IncrementalOracleHarness.RunType;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 162 (T015/TQ-006(f)): the EVICTION case across the per-file-partial path. An UNSAFE plugin
 * (re-extracts every file) emits an id DERIVED from the content of the changed safe-owned file and
 * attributed to that file. When that file is modified, the unsafe plugin churns the id; the incremental
 * Lucene {@code applyIncremental} — fed the full post-dedup union and the changed file's prior ids as
 * eviction candidates — MUST evict the stale id from BOTH the snapshot and the served index, identically
 * to a full rebuild. (Proves the unsafe re-extraction's churn is correctly reconciled, not left stale.)
 */
class UnsafeIdEvictionTest {

    /** Unsafe plugin: emits {@code unsafe.token:<TOKEN>} where TOKEN = anchor.node's first id, attributed
     * to anchor.node. It scans the whole tree (aggregating → NOT per-file-safe; no PER_FILE_SAFE token). */
    static final class TokenUnsafePlugin implements RetrievalPlugin {
        @Override
        public PluginDescriptor descriptor() {
            return new PluginDescriptor("maven", "0.1.0", List.of(), List.of(),
                    List.of("unsafe.token"), List.of(), List.of(), List.of(), List.of(), List.of());
        }

        @Override
        public List<ArtifactExtractor> artifactExtractors() {
            return List.of((projectRoot, context) -> {
                Path anchor = projectRoot.resolve("anchor.node");
                if (!Files.exists(anchor)) {
                    return List.of();
                }
                String token;
                try {
                    String first = Files.readAllLines(anchor).stream().findFirst().orElse("X|X|");
                    token = first.split("\\|", -1)[0].trim();
                } catch (IOException ex) {
                    throw new UncheckedIOException(ex);
                }
                Evidence ev = new Evidence("maven", "anchor.node", 1, 1, token,
                        "derived token", Confidence.HEURISTIC);
                List<Artifact> out = new ArrayList<>();
                out.add(new Artifact("unsafe.token:" + token, "unsafe.token", "root", token, token,
                        "token " + token, token, "anchor.node", Map.of(), "maven", "gen-fixture", List.of(ev)));
                return out;
            });
        }
    }

    @Test
    void unsafeChurnedIdIsEvictedFromSnapshotAndServedIndex(@TempDir Path a, @TempDir Path b)
            throws IOException {
        Path proj = a.resolve("proj");
        Files.createDirectories(proj);
        Files.writeString(proj.resolve("anchor.node"), "OLD|OldName|\n");
        List<RetrievalPlugin> plugins = List.of(new NodeFixturePlugin(), new TokenUnsafePlugin());
        IncrementalOracleHarness.index(proj, plugins); // run 1: full + cache
        // Run 1 produced unsafe.token:OLD.
        assertThat(snapshotIds(proj)).contains("unsafe.token:OLD");

        // MODIFY anchor.node (safe-owned by NodeFixture): its first id flips OLD→NEW. Single-file modify
        // → INCREMENTAL. The unsafe plugin re-extracts → churns unsafe.token:OLD → unsafe.token:NEW.
        Files.writeString(proj.resolve("anchor.node"), "NEW|NewName|\n");
        IndexingManifest reindex = IncrementalOracleHarness.index(proj, plugins);
        assertThat(IncrementalOracleHarness.runType(reindex)).isEqualTo(RunType.INCREMENTAL_REINDEX);

        // The stale id is GONE from the snapshot, the new id is present.
        TreeSet<String> ids = snapshotIds(proj);
        assertThat(ids).as("the churned unsafe id is evicted from the snapshot").doesNotContain("unsafe.token:OLD");
        assertThat(ids).as("the new unsafe id is present").contains("unsafe.token:NEW");

        // And from the SERVED Lucene index (the applyIncremental eviction path — the 149/122 lesson).
        LuceneArtifactSearch served = new LuceneArtifactSearch();
        served.load(IndexingCoordinator.workspacePath(proj));
        assertThat(served.getById("unsafe.token:OLD")).as("stale id evicted from served index").isEmpty();
        assertThat(served.getById("unsafe.token:NEW")).as("new id served").isPresent();

        // Oracle-equal to a from-scratch full rebuild of the edited tree.
        Path projB = b.resolve("proj");
        Files.createDirectories(projB);
        IncrementalOracleHarness.copyTreeExcludingWorkspace(proj, projB);
        IncrementalOracleHarness.index(projB, List.of(new NodeFixturePlugin(), new TokenUnsafePlugin()));
        assertThat(IncrementalOracleHarness.capture(proj).artifactsById())
                .isEqualTo(IncrementalOracleHarness.capture(projB).artifactsById());
    }

    private TreeSet<String> snapshotIds(Path proj) {
        GraphSnapshot snapshot = new GraphSnapshotStore().load(IndexingCoordinator.graphSnapshotPath(proj));
        TreeSet<String> ids = new TreeSet<>();
        for (Artifact artifact : snapshot.artifacts()) {
            ids.add(artifact.id());
        }
        return ids;
    }
}
