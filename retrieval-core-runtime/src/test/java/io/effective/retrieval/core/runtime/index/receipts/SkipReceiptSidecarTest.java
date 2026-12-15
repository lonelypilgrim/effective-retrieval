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

    @Test
    void exclusionsAreOptionalOrderedAndFrozenWithTheGeneration() throws IOException {
        ReceiptSet base = sample();
        String legacy = SkipReceiptSidecar.write(workspace, base);
        try (var in = new GZIPInputStream(Files.newInputStream(SkipReceiptSidecar.path(workspace)))) {
            assertThat(SkipReceiptSidecar.MAPPER.readTree(in).has("inputSuffixes")).isFalse();
        }
        assertThat(SkipReceiptSidecar.read(workspace, legacy).orElseThrow().inputSuffixes()).isEmpty();
        var suffixes = new java.util.LinkedHashSet<>(List.of(".xml", ".JAVA", ".java"));
        Map<String, java.util.Set<String>> declared = new TreeMap<>();
        declared.put("legacy", suffixes);
        declared.put("java", java.util.Set.of(".txt"));
        ReceiptSet next = withSuffixes(base, declared);
        suffixes.clear();
        declared.clear();
        assertThat(next.inputSuffixes()).containsOnlyKeys("legacy");
        assertThat(next.inputSuffixes().get("legacy")).containsExactly(".JAVA", ".java", ".xml");
        String sha = SkipReceiptSidecar.write(workspace, next);
        assertThat(sha).isNotEqualTo(legacy);
        assertThat(SkipReceiptSidecar.read(workspace, legacy)).isEmpty();
        assertThat(SkipReceiptSidecar.read(workspace, sha)).contains(next);
        assertThat(SkipReceiptSidecar.write(workspace, withSuffixes(base,
                Map.of("legacy", java.util.Set.of(".java", ".xml", ".JAVA"))))).isEqualTo(sha);
        assertThat(SkipReceiptSidecar.write(workspace, base)).isEqualTo(legacy);
    }

    private static ReceiptSet withSuffixes(ReceiptSet base, Map<String, java.util.Set<String>> suffixes) {
        return new ReceiptSet(base.undeterminedDomainPlugins(), base.inventory(), base.receipts(),
                base.unattributedByPlugin(), base.linkUnattributedByPlugin(), suffixes);
    }

    @Test
    void anInvalidMemberInvalidatesTheEntireExclusion() {
        ReceiptSet base = sample();
        var declarations = new TreeMap<String, java.util.Set<String>>();
        for (String invalid : Arrays.asList("java", ".", ".*", ".foo/bar", ".txt ", "", null)) {
            declarations.put("legacy", new java.util.HashSet<>(Arrays.asList(".java", invalid)));
            assertThat(withSuffixes(base, declarations)).as("bad suffix %s", invalid).isEqualTo(base);
        }
        declarations.put("legacy", null);
        assertThat(withSuffixes(base, declarations)).isEqualTo(base);
        declarations.put("legacy", java.util.Set.of());
        assertThat(withSuffixes(base, declarations)).isEqualTo(base);
    }

    @Test
    void closeFailureLeavesThePriorFileIntactAndRemovesThePrivateTemp() throws IOException {
        var file = SkipReceiptSidecar.path(workspace);
        Files.writeString(file, "prior");
        var closed = new java.util.concurrent.atomic.AtomicBoolean();
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> SkipReceiptSidecar.write(workspace, sample(),
                output -> new java.io.FilterOutputStream(output) {
                    @Override
                    public void close() throws IOException {
                        super.close();
                        if (closed.compareAndSet(false, true)) {
                            throw new IOException("close failed");
                        }
                    }
                })).isInstanceOf(SkipReceiptSidecar.StorageFailure.class)
                .hasRootCauseMessage("close failed");
        assertThat(closed).isTrue();
        assertThat(Files.readString(file)).isEqualTo("prior");
        try (var paths = Files.list(workspace)) {
            assertThat(paths.toList()).containsExactly(file);
        }
    }

    @Test
    void invalidDetailsFailPublicationEvenThoughJacksonThrowsAnIOException() throws IOException {
        var row = new SkipReceipt("test", "notes.txt", "bad", SkipCategory.OTHER, Map.of("invalid", new Object()));
        var bad = new ReceiptSet(new TreeSet<>(), new TreeMap<>(), List.of(row), Map.of());
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> SkipReceiptSidecar.write(workspace, bad))
                .isInstanceOf(java.io.UncheckedIOException.class)
                .isNotInstanceOf(SkipReceiptSidecar.StorageFailure.class)
                .hasCauseInstanceOf(com.fasterxml.jackson.core.JsonProcessingException.class);
        try (var paths = Files.list(workspace)) {
            assertThat(paths.toList()).isEmpty();
        }
    }

    @Test
    void anUnsafeWorkspaceOrTargetIsNeverRecoverable() throws IOException {
        var target = SkipReceiptSidecar.path(workspace);
        var unrelated = Files.writeString(workspace.resolve("unrelated"), "do not touch");
        Files.createSymbolicLink(target, unrelated);
        assertUnsafe(workspace);
        assertThat(Files.isSymbolicLink(target)).isTrue();
        assertThat(Files.readString(unrelated)).isEqualTo("do not touch");
        Files.delete(target);
        Files.createSymbolicLink(target, workspace.resolve("absent"));
        assertUnsafe(workspace);
        assertThat(Files.isSymbolicLink(target)).isTrue();
        Files.delete(target);
        Files.createDirectory(target);
        assertUnsafe(workspace);
        assertThat(Files.isDirectory(target)).isTrue();
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> SkipReceiptSidecar.write(unrelated, sample()))
                .isInstanceOf(java.io.UncheckedIOException.class)
                .isNotInstanceOf(SkipReceiptSidecar.StorageFailure.class);
    }

    private static void assertUnsafe(Path workspace) {
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> SkipReceiptSidecar.write(workspace, sample()))
                .isInstanceOf(java.io.UncheckedIOException.class)
                .isNotInstanceOf(SkipReceiptSidecar.StorageFailure.class);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> SkipReceiptSidecar.delete(workspace))
                .isInstanceOf(java.io.UncheckedIOException.class)
                .isNotInstanceOf(SkipReceiptSidecar.StorageFailure.class);
    }

    @Test
    void failedMandatoryCleanupCannotBeReportedAsOptionalStorageLoss() {
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> SkipReceiptSidecar.write(workspace, sample(),
                output -> new java.io.FilterOutputStream(output) {
                    @Override
                    public void close() throws IOException {
                        super.close();
                        try (var files = Files.list(workspace)) {
                            Path temp = files.filter(path -> path.toString().endsWith(".tmp")).findFirst().orElseThrow();
                            if (Files.isRegularFile(temp)) {
                                Files.delete(temp);
                                Files.createDirectory(temp);
                                Files.writeString(temp.resolve("unrelated"), "owned elsewhere");
                                throw new IOException("sink failed");
                            }
                        }
                    }
                })).isInstanceOf(java.io.UncheckedIOException.class)
                .isNotInstanceOf(SkipReceiptSidecar.StorageFailure.class)
                .hasCauseInstanceOf(java.nio.file.DirectoryNotEmptyException.class);
        assertThat(SkipReceiptSidecar.path(workspace)).doesNotExist();
    }

    @Test
    void aSerializerThrowingPlainIoMustNotLookLikeADiskFailure() {
        var badValue = new com.fasterxml.jackson.databind.JsonSerializable.Base() {
            @Override
            public void serialize(com.fasterxml.jackson.core.JsonGenerator generator,
                    com.fasterxml.jackson.databind.SerializerProvider provider) throws IOException {
                throw new IOException("serialization failed");
            }

            @Override
            public void serializeWithType(com.fasterxml.jackson.core.JsonGenerator generator,
                    com.fasterxml.jackson.databind.SerializerProvider provider,
                    com.fasterxml.jackson.databind.jsontype.TypeSerializer type) throws IOException {
                serialize(generator, provider);
            }
        };
        var row = new SkipReceipt("test", "x", "bad", SkipCategory.OTHER, Map.of("bad", badValue));
        var input = new ReceiptSet(new TreeSet<>(), new TreeMap<>(), List.of(row), Map.of());
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> SkipReceiptSidecar.write(workspace, input))
                .isInstanceOf(java.io.UncheckedIOException.class)
                .isNotInstanceOf(SkipReceiptSidecar.StorageFailure.class)
                .hasRootCauseMessage("serialization failed");
        assertThat(SkipReceiptSidecar.path(workspace)).doesNotExist();
    }

    @Test
    void aShortWriteDoesNotPublishTheTruncatedGzipStream() {
        // Exceed the compressor buffer so the disk fails during JSON emission, before gzip.close().
        byte[] data = new byte[128 * 1024];
        new java.util.Random(548).nextBytes(data);
        var row = new SkipReceipt("test", "x", "too.large", SkipCategory.TOO_LARGE,
                Map.of("fragment", java.util.Base64.getEncoder().encodeToString(data)));
        var input = new ReceiptSet(new TreeSet<>(), new TreeMap<>(), List.of(row), Map.of());
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> SkipReceiptSidecar.write(workspace, input,
                output -> new java.io.FilterOutputStream(output) {
                    int remaining = 12;

                    @Override
                    public void write(int value) throws IOException {
                        if (--remaining < 0) {
                            throw new IOException("no space");
                        }
                        super.write(value);
                    }
                })).isInstanceOf(SkipReceiptSidecar.StorageFailure.class).hasRootCauseMessage("no space");
        assertThat(SkipReceiptSidecar.path(workspace)).doesNotExist();
    }
}
