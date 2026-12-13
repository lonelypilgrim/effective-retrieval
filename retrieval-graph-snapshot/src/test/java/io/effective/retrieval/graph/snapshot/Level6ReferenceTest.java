package io.effective.retrieval.graph.snapshot;

import io.effective.retrieval.graph.snapshot.testutil.GzipMembers;
import io.effective.retrieval.graph.snapshot.testutil.Oracle502;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 502 (T002): {@link GzipMembers#reDeflate} at level 6 reproduces, byte for byte, the snapshot file
 * the merge-base build wrote. This is what lets the upgrade tests manufacture a merge-base ("old format")
 * file from the feature build's own output.
 *
 * <p>The expectation is {@link GzipMembers#mergeBaseWrite}: the merge base's writer configuration, run on
 * this JVM's zlib. A digest captured on one machine would tie the test to that machine's zlib (diff gate
 * r1, Opus). The captured {@code file.sha256} is provenance: on the capture JVM (Mac, Temurin 25) it equals
 * this reference, which is printed, not asserted. The inflated digests are asserted, because they are
 * zlib-independent: the merge-base CONTENT.
 */
class Level6ReferenceTest {

    static final String ORACLE = "/502/snapshot-oracle.txt";

    @TempDir
    Path tempDir;

    @Test
    void levelSixReDeflateReproducesTheMergeBaseSnapshotFile() throws Exception {
        Path file = tempDir.resolve("graph-snapshot.json");
        new GraphSnapshotStore().save(file, Oracle502.snapshotFixture());
        byte[] saved = Files.readAllBytes(file);

        if (Oracle502.capturing()) {
            Oracle502.write(ORACLE, Oracle502.describe(GzipMembers.mergeBaseWrite(saved))); // provenance stays the merge-base writer's
            return;
        }

        Map<String, String> oracle = Oracle502.read(getClass(), ORACLE);
        byte[] reference = GzipMembers.reDeflate(saved, 6);
        assertThat(reference).as("a level-6 re-deflate of every member is what the merge-base writer writes")
                .isEqualTo(GzipMembers.mergeBaseWrite(saved));
        assertThat(Oracle502.content(Oracle502.describe(reference))).isEqualTo(Oracle502.content(oracle));
        assertThat(GzipMembers.split(reference)).hasSize(2);
        System.out.println("[502] captured merge-base snapshot sha256 reproduced on this JVM's zlib: "
                + GzipMembers.sha256(reference).equals(oracle.get("file.sha256")));
    }
}
