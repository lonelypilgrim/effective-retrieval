package io.effective.retrieval.core.runtime.index.receipts;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.plugin.skip.SkipCategory;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.zip.GZIPInputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Feature 533 (T017, D8): the sidecar round trip, its digest check and its determinism. */
class SkipReceiptSidecarTest {

    @TempDir
    Path workspace;

    static ReceiptSet sample() {
        TreeMap<String, ReceiptSet.InventoryRow> inventory = new TreeMap<>();
        inventory.put("src/A.java", new ReceiptSet.InventoryRow(new TreeSet<>(List.of("java")),
                new TreeSet<>(List.of("java"))));
        inventory.put("notes.txt", ReceiptSet.InventoryRow.EMPTY);
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("zeta", 1);
        details.put("alpha", List.of("x", 2));
        details.put("nested", Map.of("k", true));
        List<SkipReceipt> receipts = List.of(
                new SkipReceipt("jpa", "src/B.java", "jpa.parse_failure", SkipCategory.PARSE_FAILED, Map.of()),
                new SkipReceipt("java", "src/B.java", "java.parse.file-too-large", SkipCategory.TOO_LARGE,
                        SkipReceiptSidecar.normalise(details)));
        return new ReceiptSet(new TreeSet<>(List.of("legacy")), inventory, receipts,
                Map.of("java", Map.of(SkipCategory.UNREADABLE, 2L)));
    }

    @Test
    void aWrittenSetReadsBackEqualThroughItsDigest() {
        ReceiptSet set = sample();
        String sha = SkipReceiptSidecar.write(workspace, set);

        assertThat(sha).matches("[0-9a-f]{64}");
        assertThat(SkipReceiptSidecar.read(workspace, sha)).contains(set);
        assertThat(set.inventory()).as("every receipt path is in the inventory").containsKey("src/B.java");
        assertThat(set.receipts()).extracting(SkipReceipt::pluginId).as("sorted by path, plugin, code")
                .containsExactly("java", "jpa");
    }

    /** Feature 533 (final review fold): the link phase's share round-trips, and a set without one keeps its bytes. */
    @Test
    void theLinkPhaseShareRoundTripsAndIsWrittenOnlyWhenThereIsOne() throws IOException {
        ReceiptSet plain = sample();
        ReceiptSet withLink = new ReceiptSet(plain.undeterminedDomainPlugins(), plain.inventory(), plain.receipts(),
                plain.unattributedByPlugin(), Map.of("java", Map.of(SkipCategory.UNREADABLE, 1L)));

        String sha = SkipReceiptSidecar.write(workspace, withLink);
        assertThat(SkipReceiptSidecar.read(workspace, sha)).contains(withLink);
        assertThat(SkipReceiptSidecar.read(workspace, sha).orElseThrow().linkUnattributedByPlugin())
                .isEqualTo(Map.of("java", Map.of(SkipCategory.UNREADABLE, 1L)));

        SkipReceiptSidecar.write(workspace, plain);
        String body = new String(new java.util.zip.GZIPInputStream(
                Files.newInputStream(workspace.resolve(SkipReceiptSidecar.FILE_NAME))).readAllBytes(),
                java.nio.charset.StandardCharsets.UTF_8);
        assertThat(body).doesNotContain("linkUnattributedByPlugin").contains("unattributedByPlugin");
    }

    @Test
    void theSameSetAlwaysWritesTheSameBytes() throws IOException {
        String first = SkipReceiptSidecar.write(workspace, sample());
        byte[] firstBytes = Files.readAllBytes(SkipReceiptSidecar.path(workspace));
        String second = SkipReceiptSidecar.write(workspace, sample());
        assertThat(second).isEqualTo(first);
        assertThat(Files.readAllBytes(SkipReceiptSidecar.path(workspace))).isEqualTo(firstBytes);
        try (var listing = Files.list(workspace)) {
            assertThat(listing.map(p -> p.getFileName().toString()).toList())
                    .as("the temp file was moved into place, never left beside it")
                    .containsExactly(SkipReceiptSidecar.FILE_NAME);
        }
        try (GZIPInputStream gzip = new GZIPInputStream(Files.newInputStream(SkipReceiptSidecar.path(workspace)))) {
            String json = new String(gzip.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
            assertThat(json.indexOf("\"alpha\"")).as("details keys are written sorted")
                    .isLessThan(json.indexOf("\"nested\"")).isLessThan(json.indexOf("\"zeta\""));
        }
    }

    @Test
    void aMissingTruncatedOrAlteredSidecarIsUnavailable() throws IOException {
        assertThat(SkipReceiptSidecar.read(workspace, "0".repeat(64))).as("missing").isEmpty();
        String sha = SkipReceiptSidecar.write(workspace, sample());
        Path file = SkipReceiptSidecar.path(workspace);
        byte[] bytes = Files.readAllBytes(file);

        assertThat(SkipReceiptSidecar.read(workspace, null)).as("no digest to check against").isEmpty();
        assertThat(SkipReceiptSidecar.read(workspace, "f" + sha.substring(1))).as("another digest").isEmpty();

        Files.write(file, Arrays.copyOf(bytes, bytes.length - 7));
        assertThat(SkipReceiptSidecar.read(workspace, sha)).as("truncated").isEmpty();

        byte[] altered = bytes.clone();
        altered[altered.length / 2] ^= 0x10;
        Files.write(file, altered);
        assertThat(SkipReceiptSidecar.read(workspace, sha)).as("altered").isEmpty();

        Files.write(file, bytes);
        assertThat(SkipReceiptSidecar.read(workspace, sha)).as("restored").isPresent();
    }

    @Test
    void aSetWithoutReceiptsStillRoundTrips() {
        ReceiptSet empty = new ReceiptSet(new TreeSet<>(), new TreeMap<>(), List.of(), Map.of());
        String sha = SkipReceiptSidecar.write(workspace, empty);
        assertThat(SkipReceiptSidecar.read(workspace, sha)).contains(empty);
        SkipReceiptSidecar.delete(workspace);
        assertThat(Files.exists(SkipReceiptSidecar.path(workspace))).isFalse();
        SkipReceiptSidecar.delete(workspace); // idempotent
    }

    @Test
    void theSummaryCountsTheSet() {
        ReceiptSummary summary = ReceiptSummary.of(sample(), "a".repeat(64));
        assertThat(summary.rowCount()).isEqualTo(2);
        assertThat(summary.distinctFileCount()).isEqualTo(1);
        assertThat(summary.rowsByCategory())
                .isEqualTo(Map.of("too_large", 1, "parse_failed", 1, "unreadable", 0, "other", 0));
        assertThat(summary.rowsByPlugin()).containsExactly(Map.entry("java", 1), Map.entry("jpa", 1));
        assertThat(summary.unattributedByCategory())
                .isEqualTo(Map.of("too_large", 0, "parse_failed", 0, "unreadable", 2, "other", 0));
        assertThat(sample().skippedFileCountByPlugin()).isEqualTo(Map.of("java", 1, "jpa", 1));
    }
}
