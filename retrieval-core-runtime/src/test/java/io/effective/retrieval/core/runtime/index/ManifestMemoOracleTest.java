package io.effective.retrieval.core.runtime.index;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

import io.effective.retrieval.core.runtime.index.ManifestMemoFixtures.Outcome;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 495 (T004; FR-003, TQ-003, contract table): the memoized {@link IndexingManifestStore} is the SAME
 * function as the pre-feature store ({@link ManifestReference}) on every input -- valid, malformed, re-encoded,
 * over-limit and I/O-failing -- including when the same path is read repeatedly and rewritten in between, which
 * is where a memo could return a stale or a wrong-function result. The store is the public one, so this test runs
 * unchanged before and after the memo lands: before, it pins the reference; after, it proves the memo invisible.
 */
class ManifestMemoOracleTest {

    @TempDir
    Path root;

    @TempDir
    Path work;

    private final IndexingManifestStore store = new IndexingManifestStore();

    private final Map<String, byte[]> inputs = new LinkedHashMap<>();

    @BeforeEach
    void corpus() throws Exception {
        byte[] real = ManifestMemoFixtures.indexed(root);
        byte[] rich = ManifestMemoFixtures.rich(real);
        inputs.put("real", real);
        inputs.put("rich", rich);
        inputs.put("rich-flipped", ManifestMemoFixtures.flipCompletedAt(rich));
        inputs.putAll(ManifestMemoFixtures.mutations(rich));
        Random random = new Random(495);
        for (int i = 0; i < 20; i++) {
            int cut = 1 + random.nextInt(rich.length - 1);
            inputs.put("truncated-" + cut, java.util.Arrays.copyOf(rich, cut));
        }
    }

    @Test
    void everyInputReadOnceThenAgainAgreesWithThePreFeatureStore() throws Exception {
        for (Map.Entry<String, byte[]> input : inputs.entrySet()) {
            Path file = work.resolve(input.getKey() + ".json");
            Files.write(file, input.getValue());
            for (int repeat = 0; repeat < 3; repeat++) {
                String step = input.getKey() + " #" + repeat;
                Outcome.of(() -> store.load(file)).assertMatches(Outcome.of(() -> ManifestReference.load(file)),
                        false, step + " load");
                Outcome.of(() -> store.generationId(file)).assertMatches(
                        Outcome.of(() -> ManifestReference.generationId(file)), false, step + " generationId");
            }
        }
    }

    /**
     * Diff gate r1 (Opus Important): a file over the memo's entry bound is never read into memory; it takes the
     * pre-feature streaming paths and must still be the same function. The bound is the plain indexed manifest's
     * own size: that manifest stays on the memo path (and is memoized), while the larger rich manifest and its
     * mutations stream, so both routes, and the switch between them on one shared path, are compared with the
     * reference (diff gate r2: a 1 KiB bound left only unparseable inputs on the memo path).
     */
    @Test
    void aFileOverTheEntryBoundStreamsAndStillAgreesWithThePreFeatureStore() throws Exception {
        long bound = inputs.get("real").length;
        ManifestMemo memo = new ManifestMemo(64, bound, 1L << 20);
        IndexingManifestStore small = new IndexingManifestStore(memo);
        int streamed = 0;
        int memoized = 0;
        Path shared = work.resolve("shared-slot.json");
        for (Map.Entry<String, byte[]> input : inputs.entrySet()) {
            Path file = work.resolve("bounded-" + input.getKey() + ".json");
            Files.write(file, input.getValue());
            ManifestMemoFixtures.replaceAtomically(shared, input.getValue());
            for (Path path : List.of(file, shared)) {
                for (int repeat = 0; repeat < 2; repeat++) {
                    String step = input.getKey() + " " + path.getFileName() + " #" + repeat;
                    Outcome.of(() -> small.load(path)).assertMatches(Outcome.of(() -> ManifestReference.load(path)),
                            false, step + " load");
                    Outcome.of(() -> small.generationId(path)).assertMatches(
                            Outcome.of(() -> ManifestReference.generationId(path)), false, step + " generationId");
                }
            }
            if (input.getValue().length > bound) {
                streamed++;
            } else {
                memoized++;
            }
        }
        assertThat(streamed).as("inputs routed to the streaming paths").isGreaterThanOrEqualTo(10);
        assertThat(memoized).as("inputs left on the memo path").isPositive();
        Path real = work.resolve("bounded-real.json");
        assertThat(memo.manifestFor(real, inputs.get("real"))).as("the in-bound manifest was memoized").isNotNull();
        assertThat(memo.generationFor(real, inputs.get("real"))).isNotNull();
        assertThat(memo.manifestFor(work.resolve("bounded-rich.json"), inputs.get("rich")))
                .as("the over-bound manifest was not").isNull();
    }

    @Test
    void theCorpusExercisesBothVerdictsAndBothReaders() throws Exception {
        // The oracle is only as strong as its corpus: it must contain inputs where the two functions disagree
        // (451's reader skips what the bind checks) and where both succeed and both fail.
        int bothOk = 0;
        int bothFail = 0;
        int readerOnly = 0;
        int bindOnly = 0;
        StringBuilder census = new StringBuilder();
        for (Map.Entry<String, byte[]> input : inputs.entrySet()) {
            Path file = work.resolve("census-" + input.getKey() + ".json");
            Files.write(file, input.getValue());
            boolean load = Outcome.of(() -> ManifestReference.load(file)).kind().equals("value");
            boolean gen = Outcome.of(() -> ManifestReference.generationId(file)).kind().equals("value");
            bothOk += load && gen ? 1 : 0;
            bothFail += !load && !gen ? 1 : 0;
            readerOnly += !load && gen ? 1 : 0;
            bindOnly += load && !gen ? 1 : 0;
            census.append(input.getKey()).append('=').append(load ? 'L' : '-').append(gen ? 'G' : '-').append(' ');
        }
        System.out.println("495 oracle corpus " + census);
        assertThat(bothOk).as("valid inputs (real, rich, flipped, BOM, UTF-16, near-limit nesting)").isEqualTo(7);
        assertThat(bothFail).as("inputs both reject (truncations, absent or blank id, roots, over-limit tokens)").isEqualTo(27);
        assertThat(readerOnly).as("inputs only the 451 reader accepts (unknown property, mistyped count)")
                .isEqualTo(2);
        assertThat(bindOnly).as("inputs only the bind accepts (trailing content, repeated or numeric id)")
                .isEqualTo(4);
    }

    @Test
    void aSeededSequenceOfRewritesAndReadsOnSharedPathsAgreesStepByStep() throws Exception {
        List<String> names = new ArrayList<>(inputs.keySet());
        Path[] slots = new Path[4];
        for (int i = 0; i < slots.length; i++) {
            slots[i] = work.resolve("slot-" + i + ".json");
        }
        Random random = new Random(20261124L);
        int reads = 0;
        for (int step = 0; step < 500; step++) {
            Path slot = slots[random.nextInt(slots.length)];
            int action = random.nextInt(10);
            if (action < 3) {
                ManifestMemoFixtures.replaceAtomically(slot, inputs.get(names.get(random.nextInt(names.size()))));
            } else if (action == 3) {
                Files.deleteIfExists(slot);
            } else if (action < 7) {
                reads++;
                Outcome.of(() -> store.load(slot)).assertMatches(Outcome.of(() -> ManifestReference.load(slot)),
                        false, "step " + step + " load " + slot.getFileName());
            } else {
                reads++;
                Outcome.of(() -> store.generationId(slot)).assertMatches(
                        Outcome.of(() -> ManifestReference.generationId(slot)), false,
                        "step " + step + " generationId " + slot.getFileName());
            }
        }
        assertThat(reads).as("the sequence mostly reads").isGreaterThan(250);
    }

    @Test
    void aStringOverTheLengthLimitBehavesAsBeforeFromBothReaders() throws Exception {
        byte[] huge = ManifestMemoFixtures.stringOverLimit(ManifestMemoFixtures.rich(ManifestMemoFixtures.indexed(root)));
        Path file = work.resolve("huge.json");
        Files.write(file, huge);
        for (int repeat = 0; repeat < 2; repeat++) {
            Outcome load = Outcome.of(() -> store.load(file));
            load.assertMatches(Outcome.of(() -> ManifestReference.load(file)), false, "huge load #" + repeat);
            assertThat(load.kind()).as("the bind rejects the over-limit string").isEqualTo("failure");
            Outcome.of(() -> store.generationId(file)).assertMatches(
                    Outcome.of(() -> ManifestReference.generationId(file)), false, "huge generationId #" + repeat);
        }
    }

    @Test
    void anUnreadableManifestFailsTheSameWayWithAnIoCause() throws Exception {
        assumeFalse("root".equals(System.getProperty("user.name")), "root reads a 000 file");
        Path file = work.resolve("unreadable.json");
        Files.write(file, inputs.get("real"));
        Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("---------"));
        try {
            for (int repeat = 0; repeat < 2; repeat++) {
                Outcome load = Outcome.of(() -> store.load(file));
                load.assertMatches(Outcome.of(() -> ManifestReference.load(file)), true, "unreadable load #" + repeat);
                assertThat(load.exception()).isEqualTo(IndexingException.class.getName());
                Outcome.of(() -> store.generationId(file)).assertMatches(
                        Outcome.of(() -> ManifestReference.generationId(file)), true, "unreadable generationId");
            }
        } finally {
            Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rw-------"));
        }
    }

    /**
     * A directory at the manifest path: {@code Files.exists} is true, so both stores read and fail with an
     * {@code IOException} cause (whose subclass may differ: FR-003). The exists-then-vanished race takes this same
     * catch, so it is covered by construction rather than raced (pre-impl gate r1, Important 3).
     */
    @Test
    void aDirectoryAtTheManifestPathFailsTheSameWayWithAnIoCause() throws Exception {
        Path dir = Files.createDirectory(work.resolve("a-directory.json"));
        for (int repeat = 0; repeat < 2; repeat++) {
            Outcome.of(() -> store.load(dir)).assertMatches(Outcome.of(() -> ManifestReference.load(dir)), true,
                    "directory load #" + repeat);
            Outcome.of(() -> store.generationId(dir)).assertMatches(
                    Outcome.of(() -> ManifestReference.generationId(dir)), true, "directory generationId #" + repeat);
        }
    }
}
