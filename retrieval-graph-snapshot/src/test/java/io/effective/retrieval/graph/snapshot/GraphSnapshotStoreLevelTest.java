package io.effective.retrieval.graph.snapshot;

import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.graph.snapshot.testutil.GzipMembers;
import io.effective.retrieval.graph.snapshot.testutil.Oracle502;
import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 502 (FR-004, FR-005, TQ-006): the graph snapshot is written at deflate level 3, member by member,
 * with content byte-identical to the merge-base build's. Files from either level load in both directions.
 *
 * <p>The level is read back by recompression ({@link GzipMembers#writtenAtLevel}). The header member is
 * about 124 bytes, and on input that small, whether levels 3 and 6 differ depends on the exact text. For
 * the oracle fixture's header they differ, so both members are asserted to be level 3 AND not level 6. For
 * the re-stamped header in the lever-A case they do not differ, so that case asserts no header level.
 */
class GraphSnapshotStoreLevelTest {

    @TempDir
    Path tempDir;

    private byte[] saveFixture(Path file) throws Exception {
        new GraphSnapshotStore().save(file, Oracle502.snapshotFixture());
        return Files.readAllBytes(file);
    }

    @Test
    void inflatedContentEqualsTheMergeBaseWhileTheCompressedBytesChange() throws Exception {
        byte[] saved = saveFixture(tempDir.resolve("graph-snapshot.json"));

        Map<String, String> oracle = Oracle502.read(getClass(), Level6ReferenceTest.ORACLE);
        Map<String, String> now = Oracle502.describe(saved);
        assertThat(Oracle502.content(now))
                .as("member count, and every member's inflated length and sha256, as the merge base wrote them")
                .isEqualTo(Oracle502.content(oracle));
        assertThat(saved).as("the compressed bytes are not what the merge-base writer writes: the level changed")
                .isNotEqualTo(GzipMembers.mergeBaseWrite(saved));
    }

    @Test
    void bothMembersAreWrittenAtLevelThree() throws Exception {
        byte[] saved = saveFixture(tempDir.resolve("graph-snapshot.json"));

        List<byte[]> members = GzipMembers.split(saved);
        assertThat(members).as("framing: header member then body member").hasSize(2);
        byte[] header = members.get(0);
        byte[] body = members.get(1);
        assertThat(new String(GzipMembers.inflate(header), java.nio.charset.StandardCharsets.UTF_8))
                .startsWith("{\"schemaVersion\":").endsWith(",");
        assertThat(GzipMembers.writtenAtLevel(header, 3)).as("header member is a level-3 write").isTrue();
        assertThat(GzipMembers.writtenAtLevel(header, 6))
                .as("for this fixture's header the two levels differ, so the check above discriminates").isFalse();
        assertThat(GzipMembers.writtenAtLevel(body, 3)).as("body member is a level-3 write").isTrue();
        assertThat(GzipMembers.writtenAtLevel(body, 6)).as("body member is not a level-6 write").isFalse();
    }

    @Test
    void bodyReuseWritesALevelThreeHeaderAndStaysLoadable() throws Exception {
        Path file = tempDir.resolve("graph-snapshot.json");
        GraphSnapshotStore store = new GraphSnapshotStore();
        GraphSnapshot first = Oracle502.snapshotFixture();
        store.save(file, first);
        byte[] bodyBefore = GzipMembers.split(Files.readAllBytes(file)).get(1);

        GraphSnapshot regenerated = store.build("gen-reuse-a", "gen-reuse-g", list(first.artifacts()),
                list(first.linksUnboundedScan()));
        boolean reused = store.saveReusingBody(file, regenerated);

        assertThat(reused).as("lever A reused the in-memory body").isTrue();
        List<byte[]> members = GzipMembers.split(Files.readAllBytes(file));
        assertThat(members).hasSize(2);
        // No header-level assertion here: for THIS header's text, levels 3 and 6 emit identical bytes
        // (observed on the merge base), so it could not fail. bothMembersAreWrittenAtLevelThree covers the
        // header with a fixture whose two levels differ.
        assertThat(members.get(1)).as("the body member's bytes are reused as is").isEqualTo(bodyBefore);
        GraphSnapshot loaded = new GraphSnapshotStore().load(file);
        assertThat(loaded.graphGenerationId()).isEqualTo("gen-reuse-g");
        assertThat(loaded.artifactGenerationId()).isEqualTo("gen-reuse-a");
        assertThat(loaded.linkCount()).isEqualTo(first.linkCount());
    }

    @Test
    void aLevelSixBodyBehindALevelThreeHeaderLoadsToTheSameContent() throws Exception {
        Path file = tempDir.resolve("graph-snapshot.json");
        byte[] saved = saveFixture(file);
        List<byte[]> members = GzipMembers.split(saved);
        byte[] levelSixBody = GzipMembers.deflate(GzipMembers.inflate(members.get(1)), 6);
        assertThat(GzipMembers.writtenAtLevel(levelSixBody, 6)).isTrue();
        Path mixed = tempDir.resolve("mixed.json");
        Files.write(mixed, concat(members.get(0), levelSixBody));

        assertThat(resavedInflated(mixed)).isEqualTo(GzipMembers.inflate(saved));
    }

    @Test
    void aMergeBaseLevelSixFileLoadsToTheSameContent() throws Exception {
        byte[] saved = saveFixture(tempDir.resolve("graph-snapshot.json"));
        byte[] mergeBaseFile = GzipMembers.mergeBaseWrite(saved);
        Path old = tempDir.resolve("old.json");
        Files.write(old, mergeBaseFile);

        assertThat(resavedInflated(old)).isEqualTo(GzipMembers.inflate(saved));
    }

    /** Loads {@code file}, saves the result again with a fresh store, and returns the new file inflated. */
    private byte[] resavedInflated(Path file) throws Exception {
        GraphSnapshot loaded = new GraphSnapshotStore().load(file);
        Path again = tempDir.resolve("resaved-" + file.getFileName());
        new GraphSnapshotStore().save(again, loaded);
        return GzipMembers.inflate(Files.readAllBytes(again));
    }

    private static byte[] concat(byte[] a, byte[] b) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.writeBytes(a);
        out.writeBytes(b);
        return out.toByteArray();
    }

    private static <T> List<T> list(Iterable<T> items) {
        List<T> out = new ArrayList<>();
        items.forEach(out::add);
        return out;
    }
}
