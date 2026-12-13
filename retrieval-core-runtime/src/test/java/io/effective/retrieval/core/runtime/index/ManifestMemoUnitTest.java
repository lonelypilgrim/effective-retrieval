package io.effective.retrieval.core.runtime.index;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

/**
 * Feature 495 (T006; plan D1, data model, contract C2/C3): the memo returns a verdict only for bytes identical to
 * the bytes that produced it, keeps the two verdicts apart, merges them only on identical bytes, keys on the
 * absolute normalized path, and accounts the retained bytes exactly.
 */
class ManifestMemoUnitTest {

    private static final Path KEY = Path.of("/memo-unit/a/index-manifest.json");

    private final ManifestMemo memo = new ManifestMemo(8, 1 << 20, 4 << 20);

    static IndexingManifest manifest(String generation) {
        return new IndexingManifest(generation, 0, Map.of(), List.of(), List.of(), List.of(),
                "2026-11-24T00:00:00Z", Map.of(), Map.of());
    }

    private static byte[] bytes(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }

    @Test
    void anEmptyMemoMissesBothVerdicts() {
        assertThat(memo.manifestFor(KEY, bytes("A"))).isNull();
        assertThat(memo.generationFor(KEY, bytes("A"))).isNull();
        assertThat(memo.size()).isZero();
        assertThat(memo.retainedBytes()).isZero();
    }

    @Test
    void identicalBytesInADifferentArrayHitTheSameInstanceAndAOneByteFlipMisses() {
        IndexingManifest m = manifest("g-a");
        memo.putManifest(KEY, bytes("{\"x\":1}"), m);

        assertThat(memo.manifestFor(KEY, bytes("{\"x\":1}"))).isSameAs(m);
        assertThat(memo.manifestFor(KEY, bytes("{\"x\":2}"))).isNull();
        assertThat(memo.manifestFor(KEY, bytes("{\"x\":1} "))).as("a longer file").isNull();
        assertThat(memo.manifestFor(KEY, bytes("{\"x\":1"))).as("a shorter file").isNull();
        assertThat(memo.manifestFor(Path.of("/memo-unit/b/index-manifest.json"), bytes("{\"x\":1}")))
                .as("another path").isNull();
    }

    @Test
    void aBindVerdictNeverAnswersAGenerationReadNorTheReverse() {
        memo.putManifest(KEY, bytes("A"), manifest("g-a"));
        assertThat(memo.generationFor(KEY, bytes("A"))).as("the manifest's own id does not count").isNull();

        memo.putGeneration(Path.of("/memo-unit/c/m.json"), bytes("C"), "g-c");
        assertThat(memo.manifestFor(Path.of("/memo-unit/c/m.json"), bytes("C"))).isNull();
    }

    @Test
    void bothVerdictsOnIdenticalBytesMergeIntoOneEntry() {
        IndexingManifest m = manifest("g-a");
        memo.putManifest(KEY, bytes("AAAA"), m);
        memo.putGeneration(KEY, bytes("AAAA"), "g-a");

        assertThat(memo.manifestFor(KEY, bytes("AAAA"))).isSameAs(m);
        assertThat(memo.generationFor(KEY, bytes("AAAA"))).isEqualTo("g-a");
        assertThat(memo.size()).isEqualTo(1);
        assertThat(memo.retainedBytes()).isEqualTo(4);
    }

    @Test
    void aVerdictOnDifferentBytesReplacesTheEntryAndDropsTheOtherVerdict() {
        memo.putManifest(KEY, bytes("AAAA"), manifest("g-a"));
        memo.putGeneration(KEY, bytes("BBBBBBBB"), "g-b");

        assertThat(memo.manifestFor(KEY, bytes("AAAA"))).isNull();
        assertThat(memo.generationFor(KEY, bytes("AAAA"))).isNull();
        assertThat(memo.manifestFor(KEY, bytes("BBBBBBBB"))).as("never paired with the other bytes' bind").isNull();
        assertThat(memo.generationFor(KEY, bytes("BBBBBBBB"))).isEqualTo("g-b");
        assertThat(memo.size()).isEqualTo(1);
        assertThat(memo.retainedBytes()).isEqualTo(8);
    }

    @Test
    void retainedBytesTrackReplacementsAndSumAcrossKeys() {
        memo.putManifest(KEY, new byte[10], manifest("g"));
        assertThat(memo.retainedBytes()).isEqualTo(10);
        memo.putManifest(KEY, new byte[25], manifest("g"));
        assertThat(memo.retainedBytes()).isEqualTo(25);
        memo.putGeneration(KEY, new byte[25], "g");
        assertThat(memo.retainedBytes()).as("a merge on equal bytes adds nothing").isEqualTo(25);
        memo.putGeneration(Path.of("/memo-unit/other.json"), new byte[7], "h");
        assertThat(memo.retainedBytes()).isEqualTo(32);
        assertThat(memo.size()).isEqualTo(2);
    }

    @Test
    void relativeAndAbsoluteSpellingsOfOnePathShareAnEntry() {
        Path relative = Path.of("target", "memo-unit", "..", "memo-unit", "index-manifest.json");
        memo.putGeneration(relative, bytes("R"), "g-r");

        assertThat(memo.generationFor(relative.toAbsolutePath(), bytes("R"))).isEqualTo("g-r");
        assertThat(memo.generationFor(Path.of("target/memo-unit/index-manifest.json"), bytes("R"))).isEqualTo("g-r");
        assertThat(memo.size()).isEqualTo(1);
    }

    @Test
    void racingVerdictsOnDifferentBytesNeverPairAVerdictWithTheWrongBytes() throws Exception {
        byte[] a = bytes("A-bytes");
        byte[] b = bytes("B-bytes-longer");
        IndexingManifest ma = manifest("g-a");
        ExecutorService pool = Executors.newFixedThreadPool(4);
        CountDownLatch start = new CountDownLatch(1);
        try {
            Future<?> writerA = pool.submit(() -> {
                await(start);
                for (int i = 0; i < 20_000; i++) {
                    memo.putManifest(KEY, a.clone(), ma);
                }
            });
            Future<?> writerB = pool.submit(() -> {
                await(start);
                for (int i = 0; i < 20_000; i++) {
                    memo.putGeneration(KEY, b.clone(), "g-b");
                }
            });
            Future<long[]> reader = pool.submit(() -> {
                await(start);
                long hits = 0;
                for (int i = 0; i < 40_000; i++) {
                    IndexingManifest onA = memo.manifestFor(KEY, a);
                    assertThat(onA == null || onA == ma).isTrue();
                    assertThat(memo.manifestFor(KEY, b)).isNull();
                    assertThat(memo.generationFor(KEY, a)).isNull();
                    String onB = memo.generationFor(KEY, b);
                    assertThat(onB == null || onB.equals("g-b")).isTrue();
                    hits += (onA != null ? 1 : 0) + (onB != null ? 1 : 0);
                }
                return new long[] {hits};
            });
            start.countDown();
            writerA.get(60, TimeUnit.SECONDS);
            writerB.get(60, TimeUnit.SECONDS);
            assertThat(reader.get(60, TimeUnit.SECONDS)[0]).as("the reader saw some hits").isPositive();
            assertThat(memo.size()).isEqualTo(1);
            assertThat(memo.retainedBytes()).isIn((long) a.length, (long) b.length);
        } finally {
            pool.shutdownNow();
        }
    }

    private static void await(CountDownLatch latch) {
        try {
            latch.await();
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(ex);
        }
    }
}
