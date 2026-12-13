package io.effective.retrieval.core.runtime.index;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Random;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 495 (T007; FR-005, plan D1/R5): the memo stays within its entry and byte bounds at every step, evicts
 * least-recently-used first, never retains an oversized file, and an evicted or oversized manifest is still read
 * correctly -- a bound costs only a hit.
 */
class ManifestMemoBoundsTest {

    @TempDir
    Path root;

    @TempDir
    Path work;

    private static Path key(int i) {
        return Path.of("/memo-bounds/k" + i + ".json");
    }

    private static byte[] filled(int length, int seed) {
        byte[] b = new byte[length];
        java.util.Arrays.fill(b, (byte) seed);
        return b;
    }

    @Test
    void theLeastRecentlyUsedEntryIsEvictedFirst() {
        ManifestMemo memo = new ManifestMemo(2, 1_000, 10_000);
        memo.putGeneration(key(1), filled(10, 1), "g1");
        memo.putGeneration(key(2), filled(10, 2), "g2");
        assertThat(memo.generationFor(key(1), filled(10, 1))).as("touch k1").isEqualTo("g1");

        memo.putGeneration(key(3), filled(10, 3), "g3");

        assertThat(memo.size()).isEqualTo(2);
        assertThat(memo.generationFor(key(2), filled(10, 2))).as("k2 was least recently used").isNull();
        assertThat(memo.generationFor(key(1), filled(10, 1))).isEqualTo("g1");
        assertThat(memo.generationFor(key(3), filled(10, 3))).isEqualTo("g3");
        assertThat(memo.retainedBytes()).isEqualTo(20);
    }

    @Test
    void theByteBoundEvictsEvenUnderTheEntryBound() {
        ManifestMemo memo = new ManifestMemo(8, 1_000, 1_500);
        memo.putGeneration(key(1), filled(600, 1), "g1");
        memo.putGeneration(key(2), filled(600, 2), "g2");
        memo.putGeneration(key(3), filled(600, 3), "g3");

        assertThat(memo.size()).isEqualTo(2);
        assertThat(memo.retainedBytes()).isEqualTo(1_200);
        assertThat(memo.generationFor(key(1), filled(600, 1))).isNull();
    }

    @Test
    void anOversizedFileIsNeverRetained() {
        ManifestMemo memo = new ManifestMemo(8, 100, 1_000);
        memo.putManifest(key(1), filled(101, 1), ManifestMemoUnitTest.manifest("g"));
        memo.putGeneration(key(1), filled(101, 1), "g");

        assertThat(memo.size()).isZero();
        assertThat(memo.retainedBytes()).isZero();
        assertThat(memo.generationFor(key(1), filled(101, 1))).isNull();

        memo.putGeneration(key(2), filled(100, 2), "g2");
        assertThat(memo.generationFor(key(2), filled(100, 2))).as("exactly at the bound is retained").isEqualTo("g2");
    }

    @Test
    void anOversizedFileReplacingAnEntryDropsTheStaleEntry() {
        ManifestMemo memo = new ManifestMemo(8, 100, 1_000);
        memo.putGeneration(key(1), filled(50, 1), "old");
        memo.putGeneration(key(1), filled(101, 2), "new");

        assertThat(memo.generationFor(key(1), filled(50, 1))).as("no stale verdict survives").isNull();
        assertThat(memo.size()).isZero();
        assertThat(memo.retainedBytes()).isZero();
    }

    @Test
    void aSeededSequenceNeverExceedsEitherBound() {
        ManifestMemo memo = new ManifestMemo(2, 900, 1_500);
        Random random = new Random(495_007L);
        for (int step = 0; step < 200; step++) {
            Path k = key(random.nextInt(5));
            byte[] b = filled(1 + random.nextInt(1_000), random.nextInt(3));
            if (random.nextBoolean()) {
                memo.putManifest(k, b, ManifestMemoUnitTest.manifest("g" + step));
            } else {
                memo.putGeneration(k, b, "g" + step);
            }
            assertThat(memo.size()).as("entries after step " + step).isLessThanOrEqualTo(2);
            assertThat(memo.retainedBytes()).as("bytes after step " + step).isLessThanOrEqualTo(1_500);
        }
    }

    @Test
    void throughTheStoreAnOversizedAndAnEvictedManifestStillReadCorrectly() throws Exception {
        byte[] real = ManifestMemoFixtures.indexed(root);
        ManifestMemo memo = new ManifestMemo(1, real.length - 1L, 10L * real.length);
        IndexingManifestStore store = new IndexingManifestStore(memo);
        Path big = work.resolve("big.json");
        Files.write(big, real);
        for (int i = 0; i < 3; i++) {
            assertThat(store.load(big)).isEqualTo(ManifestReference.load(big));
            assertThat(store.generationId(big)).isEqualTo(ManifestReference.generationId(big));
        }
        assertThat(memo.size()).as("one byte over the entry bound").isZero();

        ManifestMemo roomy = new ManifestMemo(1, 10L * real.length, 10L * real.length);
        IndexingManifestStore second = new IndexingManifestStore(roomy);
        Path other = work.resolve("other.json");
        Files.write(other, ManifestMemoFixtures.flipCompletedAt(real));
        for (int i = 0; i < 3; i++) {
            assertThat(second.load(big)).isEqualTo(ManifestReference.load(big));
            assertThat(second.load(other)).isEqualTo(ManifestReference.load(other));
        }
        assertThat(roomy.size()).as("each read evicts the other").isEqualTo(1);
    }
}
