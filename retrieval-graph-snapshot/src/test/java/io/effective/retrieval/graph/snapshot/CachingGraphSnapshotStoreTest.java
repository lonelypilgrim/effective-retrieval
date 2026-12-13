package io.effective.retrieval.graph.snapshot;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.graph.snapshot.testutil.MigrationFixtures;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Feature 136: {@link CachingGraphSnapshotStore} parses the snapshot ONCE per generation (same instance
 * on a cache hit) and re-parses when the file changes. Instance identity is an exact proxy for "parsed":
 * the base {@link GraphSnapshotStore#load} builds a fresh {@code InMemoryGraphSnapshot} on every parse,
 * so two loads returning the SAME instance proves the second was served from cache (no re-parse).
 */
class CachingGraphSnapshotStoreTest {

    @TempDir
    Path tempDir;

    private GraphSnapshot snapshot(int artifactCount) {
        Artifact[] artifacts = new Artifact[artifactCount];
        for (int i = 0; i < artifactCount; i++) {
            artifacts[i] = MigrationFixtures.artifact("java.class:N" + i);
        }
        List<Link> links = artifactCount >= 2
                ? List.of(MigrationFixtures.link("java.class:N0", "java.class:N1", "calls"))
                : List.of();
        return new GraphSnapshotStore().build("gen-" + artifactCount, "gen-" + artifactCount,
                List.of(artifacts), links);
    }

    private Path saved(int artifactCount) {
        Path file = tempDir.resolve("snapshot.json");
        new GraphSnapshotStore().save(file, snapshot(artifactCount));
        return file;
    }

    @Test
    void repeatedLoadsOfUnchangedFileReturnTheSameCachedInstance() {
        CachingGraphSnapshotStore store = new CachingGraphSnapshotStore();
        Path file = saved(3);

        GraphSnapshot first = store.load(file);
        GraphSnapshot second = store.load(file);
        GraphSnapshot third = store.load(file);

        // Same instance ⇒ parsed exactly once (INV-1 / SC-001).
        assertThat(second).isSameAs(first);
        assertThat(third).isSameAs(first);
    }

    @Test
    void cacheHitIsSemanticallyIdenticalToAFreshParse() {
        CachingGraphSnapshotStore store = new CachingGraphSnapshotStore();
        Path file = saved(5);

        GraphSnapshot cached = store.load(file);       // populates
        GraphSnapshot cachedAgain = store.load(file);  // hit
        GraphSnapshot fresh = new GraphSnapshotStore().load(file);

        // INV-3 / SC-003: a cache hit reflects the same content as an independent fresh parse.
        assertThat(cachedAgain.artifactCount()).isEqualTo(fresh.artifactCount());
        assertThat(cachedAgain.linkCount()).isEqualTo(fresh.linkCount());
        assertThat(cachedAgain.graphGenerationId()).isEqualTo(fresh.graphGenerationId());
        assertThat(cached.artifactCount()).isEqualTo(5);
    }

    @Test
    void rewritingTheFileWithADifferentSizeInvalidatesTheCache() throws Exception {
        CachingGraphSnapshotStore store = new CachingGraphSnapshotStore();
        Path file = tempDir.resolve("snapshot.json");

        new GraphSnapshotStore().save(file, snapshot(3));
        long sizeBefore = Files.size(file);
        GraphSnapshot before = store.load(file);

        // Re-index: rewrite the same file with MORE artifacts → a different size (no sleep/mtime reliance).
        new GraphSnapshotStore().save(file, snapshot(6));
        assertThat(Files.size(file)).as("size must change so the miss is deterministic")
                .isNotEqualTo(sizeBefore);

        GraphSnapshot after = store.load(file);
        // INV-2 / SC-002: a NEW instance reflecting the rewritten content; never the stale cached one.
        assertThat(after).isNotSameAs(before);
        assertThat(after.artifactCount()).isEqualTo(6);
        assertThat(before.artifactCount()).isEqualTo(3);
    }

    @Test
    void saveDoesNotPoisonTheCacheSoTheNextLoadObservesTheNewFile() throws Exception {
        // G-2: the inherited save does NOT populate/refresh the cache; after a save the cached entry's
        // (mtime,size) no longer match the new file ⇒ miss ⇒ reload of the saved content.
        CachingGraphSnapshotStore store = new CachingGraphSnapshotStore();
        Path file = tempDir.resolve("snapshot.json");

        new GraphSnapshotStore().save(file, snapshot(3));
        GraphSnapshot loadedThree = store.load(file);
        assertThat(loadedThree.artifactCount()).isEqualTo(3);

        // Save a different snapshot to the SAME file via the caching store's inherited save.
        store.save(file, snapshot(7));
        GraphSnapshot loadedSeven = store.load(file);
        assertThat(loadedSeven).isNotSameAs(loadedThree);
        assertThat(loadedSeven.artifactCount()).isEqualTo(7);
    }

    @Test
    void missingFileRaisesAndNeverServesAStaleSnapshot() throws Exception {
        CachingGraphSnapshotStore store = new CachingGraphSnapshotStore();
        Path file = saved(3);
        GraphSnapshot cached = store.load(file);
        assertThat(cached.artifactCount()).isEqualTo(3);

        // G-4: the previously-cached file is deleted → the next load must RAISE, not serve the stale cache.
        Files.delete(file);
        assertThatThrownBy(() -> store.load(file))
                .isInstanceOf(GraphSnapshotLoadException.class);

        // A brand-new store loading a never-present file also raises (INV-4 / SC-004).
        assertThatThrownBy(() -> new CachingGraphSnapshotStore().load(tempDir.resolve("absent.json")))
                .isInstanceOf(GraphSnapshotLoadException.class);
    }

    @Test
    void aDifferentPathIsAMissThatReplacesTheSingleEntry() {
        CachingGraphSnapshotStore store = new CachingGraphSnapshotStore();
        Path a = tempDir.resolve("a.json");
        Path b = tempDir.resolve("b.json");
        new GraphSnapshotStore().save(a, snapshot(3));
        new GraphSnapshotStore().save(b, snapshot(4));

        GraphSnapshot loadA = store.load(a);
        GraphSnapshot loadB = store.load(b);   // different path ⇒ miss, replaces the entry
        GraphSnapshot loadBAgain = store.load(b);

        assertThat(loadB).isNotSameAs(loadA);
        assertThat(loadBAgain).isSameAs(loadB);  // now b is cached
        assertThat(loadB.artifactCount()).isEqualTo(4);
    }
}
