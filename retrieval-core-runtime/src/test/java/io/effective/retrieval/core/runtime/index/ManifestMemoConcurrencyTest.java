package io.effective.retrieval.core.runtime.index;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 495 (T014; US3-2, TQ-004): 16 readers share one store (and one memo) on one path while a writer swaps
 * two valid manifests by atomic move; every value any reader gets is exactly one of the two files' pre-feature
 * results, never a mixture or a failure (which result goes with which bytes is the sequential oracle's job). A
 * schema-invalid manifest that the 451 reader accepts is read concurrently by both functions: the generation always
 * reads, the bind always fails.
 */
class ManifestMemoConcurrencyTest {

    private static final int READERS = 16;

    @TempDir
    Path root;

    @TempDir
    Path work;

    @Test
    void readersDuringAtomicSwapsSeeExactlyOneOfTheTwoFiles() throws Exception {
        byte[] a = ManifestMemoFixtures.rich(ManifestMemoFixtures.indexed(root));
        ObjectNode other = (ObjectNode) ManifestMemoFixtures.JSON.readTree(a);
        other.put("generationId", "generation-swap-b");
        byte[] b = ManifestMemoFixtures.bytes(other);
        Path file = work.resolve("index-manifest.json");
        Files.write(work.resolve("a.json"), a);
        Files.write(work.resolve("b.json"), b);
        IndexingManifest refA = ManifestReference.load(work.resolve("a.json")).orElseThrow();
        IndexingManifest refB = ManifestReference.load(work.resolve("b.json")).orElseThrow();
        assertThat(refA).isNotEqualTo(refB);
        Files.write(file, a);

        IndexingManifestStore store = new IndexingManifestStore();
        AtomicBoolean writing = new AtomicBoolean(true);
        ExecutorService pool = Executors.newFixedThreadPool(READERS + 1);
        CountDownLatch start = new CountDownLatch(1);
        try {
            Future<?> writer = pool.submit(() -> {
                start.await();
                for (int i = 0; i < 2_000; i++) {
                    ManifestMemoFixtures.replaceAtomically(file, i % 2 == 0 ? b : a);
                }
                writing.set(false);
                return null;
            });
            List<Future<int[]>> readers = new ArrayList<>();
            for (int r = 0; r < READERS; r++) {
                readers.add(pool.submit(() -> {
                    start.await();
                    int[] seen = new int[2];
                    do {
                        IndexingManifest m = store.load(file).orElseThrow();
                        assertThat(m.equals(refA) || m.equals(refB)).as("a whole file").isTrue();
                        seen[m.equals(refA) ? 0 : 1]++;
                        assertThat(store.generationId(file)).isIn(refA.generationId(), refB.generationId());
                    } while (writing.get());
                    return seen;
                }));
            }
            start.countDown();
            writer.get(120, TimeUnit.SECONDS);
            int[] total = new int[2];
            for (Future<int[]> reader : readers) {
                int[] seen = reader.get(120, TimeUnit.SECONDS);
                total[0] += seen[0];
                total[1] += seen[1];
            }
            assertThat(total[0]).as("reads of A").isPositive();
            assertThat(total[1]).as("reads of B").isPositive();
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void aManifestOnlyTheGenerationReaderAcceptsFailsEveryConcurrentBind() throws Exception {
        ObjectNode tree = (ObjectNode) ManifestMemoFixtures.JSON.readTree(ManifestMemoFixtures.indexed(root));
        tree.put("unknownProperty495", 1);
        Path file = work.resolve("schema-invalid.json");
        Files.write(file, ManifestMemoFixtures.bytes(tree));
        String generation = tree.path("generationId").textValue();
        IndexingManifestStore store = new IndexingManifestStore();
        ExecutorService pool = Executors.newFixedThreadPool(READERS);
        CountDownLatch start = new CountDownLatch(1);
        try {
            List<Future<int[]>> readers = new ArrayList<>();
            for (int r = 0; r < READERS; r++) {
                final int offset = r;
                readers.add(pool.submit(() -> {
                    start.await();
                    int[] counts = new int[2];
                    for (int i = 0; i < 50; i++) {
                        if ((i + offset) % 2 == 0) {
                            assertThat(store.generationId(file)).isEqualTo(generation);
                            counts[0]++;
                        } else {
                            try {
                                store.load(file);
                                throw new AssertionError("the bind accepted a schema-invalid manifest");
                            } catch (IndexingException expected) {
                                assertThat(expected).hasMessage("Unable to load indexing manifest " + file);
                                counts[1]++;
                            }
                        }
                    }
                    return counts;
                }));
            }
            start.countDown();
            int generations = 0;
            int failures = 0;
            for (Future<int[]> reader : readers) {
                int[] c = reader.get(120, TimeUnit.SECONDS);
                generations += c[0];
                failures += c[1];
            }
            assertThat(generations).isEqualTo(READERS * 25);
            assertThat(failures).isEqualTo(READERS * 25);
        } finally {
            pool.shutdownNow();
        }
    }
}
