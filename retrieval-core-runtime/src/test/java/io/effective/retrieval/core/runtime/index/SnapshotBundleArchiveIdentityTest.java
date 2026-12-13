package io.effective.retrieval.core.runtime.index;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import static io.effective.retrieval.core.runtime.index.SnapshotBundleTestFixtures.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertAll;

class SnapshotBundleArchiveIdentityTest {
    @TempDir Path root;
    private Path bundle;
    private Path target;
    private String g1;

    @BeforeEach
    void setUp() throws Exception {
        Path source = root.resolve("source");
        target = IndexingCoordinator.workspacePath(root.resolve("target"));
        build(source, "candidateAlpha");
        g1 = build(root.resolve("target"), "priorAlpha");
        bundle = root.resolve("canonical.zip");
        export(source, bundle, "candidate-profile");
    }

    @Test
    void aliasManifestCannotReplaceDigestCoveredManifest() throws Exception {
        var entries = readZip(bundle);
        var altered = JSON.readTree(entries.get(MANIFEST)).deepCopy();
        ((com.fasterxml.jackson.databind.node.ObjectNode) altered).put("artifactCount", 74);
        entries.put("./" + MANIFEST, JSON.writeValueAsBytes(altered));
        Path alias = root.resolve("alias.zip");
        writeZip(alias, entries);
        assertRefused(alias, "snapshot.unsafe_entry");

        assertThat(codes(new SnapshotBundleStore().importInto(bundle, target, true))).isEmpty();
        assertThat(JSON.readTree(target.resolve(MANIFEST).toFile()).path("artifactCount").asInt()).isEqualTo(2);
        assertThat(GenerationPublication.inspect(target.getParent()).generation()).isNotEqualTo(g1);
    }

    @ParameterizedTest(name = "{0}")
    @CsvSource({
            "lucene/artifacts/undeclared.dat,x,snapshot.integrity_failed",
            "unexpected.txt,x,snapshot.integrity_failed",
            "lucene//artifacts/other,x,snapshot.unsafe_entry",
            "C:/index-manifest.json,x,snapshot.unsafe_entry",
            "/graph-snapshot.json,x,snapshot.unsafe_entry",
            "lucene/../extra,x,snapshot.unsafe_entry",
            "lucene/artifacts/,x,snapshot.unsafe_entry",
            "unrelated/,'',snapshot.unsafe_entry",
            "INDEX-MANIFEST.JSON,x,snapshot.unsafe_entry",
            "lucene\\artifacts\\foreign,x,snapshot.unsafe_entry"
    })
    void memberIdentityAndCompatibility(String name, String content, String diagnostic) throws Exception {
        var entries = readZip(bundle);
        entries.put(name, content.getBytes(StandardCharsets.UTF_8));
        Path candidate = root.resolve("modified.zip");
        writeZip(candidate, entries);
        assertRefused(candidate, diagnostic);
    }

    @Test
    void collidingLuceneNamesCannotReachCaseInsensitiveFilesystem() throws Exception {
        var entries = readZip(bundle);
        String member = entries.keySet().stream().filter(name -> name.startsWith("lucene/artifacts/_"))
                .findFirst().orElseThrow();
        int lastDot = member.lastIndexOf('.');
        String alias = member.substring(0, lastDot + 1) + member.substring(lastDot + 1).toUpperCase(java.util.Locale.ROOT);
        assertThat(alias).isNotEqualTo(member);
        entries.put(alias, entries.get(member));
        Path candidate = root.resolve("case-collision.zip");
        writeZip(candidate, entries);
        assertRefused(candidate, "snapshot.unsafe_entry");
    }

    @Test
    void duplicateRawManifestEvenWithIdenticalBytesIsUnsafe() throws Exception {
        var entries = readZip(bundle);
        String equalLengthName = "x" + MANIFEST.substring(1);
        entries.put(equalLengthName, entries.get(MANIFEST));
        Path candidate = root.resolve("duplicate.zip");
        writeZip(candidate, entries);
        byte[] bytes = Files.readAllBytes(candidate);
        rewriteName(bytes, equalLengthName, MANIFEST, true);
        rewriteName(bytes, equalLengthName, MANIFEST, false);
        Files.write(candidate, bytes);
        assertRefused(candidate, "snapshot.unsafe_entry");
    }

    @Test
    void duplicateDeclarationIsRejectedEvenWithDigestForThatList() throws Exception {
        var entries = readZip(bundle);
        BundleManifest original = bundleManifest(entries);
        var names = new java.util.ArrayList<>(original.members());
        names.add(names.getFirst());
        entries.put(BUNDLE, JSON.writeValueAsBytes(new BundleManifest(original.envelopeVersion(),
                original.generationId(), original.profileHash(), original.sha256(), names)));
        redigest(entries);
        Path candidate = root.resolve("duplicate-declaration.zip");
        writeZip(candidate, entries);
        assertRefused(candidate, "snapshot.integrity_failed");
    }

    @Test
    void centralDirectoryAndLocalNamesMustAgree() throws Exception {
        byte[] bytes = Files.readAllBytes(bundle);
        rewriteName(bytes, MANIFEST, "x" + MANIFEST.substring(1), false);
        Path candidate = Files.write(root.resolve("central-mismatch.zip"), bytes);
        assertRefused(candidate, "snapshot.bundle_incomplete");
    }

    @ParameterizedTest
    @ValueSource(ints = {0010000, 0020000, 0060000, 0120000, 0140000})
    void archiveFileTypeMustBeRegularEvenWhenTheNameIsDeclared(int unixType) throws Exception {
        byte[] bytes = Files.readAllBytes(bundle);
        ByteBuffer view = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
        int central = view.getInt(bytes.length - 6);
        assertThat(view.getInt(central)).isEqualTo(0x02014b50);
        view.put(central + 5, (byte) 3);
        view.putInt(central + 38, (unixType | 0644) << 16);
        assertRefused(Files.write(root.resolve("special.zip"), bytes), "snapshot.unsafe_entry");
    }

    @Test
    void unicodeEquivalentLuceneNamesAreRejectedBeforeFilesystemResolution() throws Exception {
        var entries = readZip(bundle);
        String original = "lucene/artifacts/caf\u00e9.idx";
        String alias = "lucene/artifacts/cafe\u0301.idx";
        entries.put(original, new byte[]{1});
        entries.put(alias, new byte[]{2});
        Path candidate = root.resolve("unicode-collision.zip");
        writeZip(candidate, entries);
        assertRefused(candidate, "snapshot.unsafe_entry");
    }

    @Test
    void centralLocalOffsetCannotBeBorrowedFromAnotherEntry() throws Exception {
        byte[] bytes = Files.readAllBytes(bundle);
        ByteBuffer view = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
        int central = view.getInt(bytes.length - 6);
        int next = central + 46 + Short.toUnsignedInt(view.getShort(central + 28))
                + Short.toUnsignedInt(view.getShort(central + 30))
                + Short.toUnsignedInt(view.getShort(central + 32));
        assertThat(view.getInt(next)).isEqualTo(0x02014b50);
        assertThat(view.getInt(next + 42)).isNotEqualTo(view.getInt(central + 42));
        view.putInt(next + 42, view.getInt(central + 42));
        assertRefused(Files.write(root.resolve("aliased-offset.zip"), bytes), "snapshot.bundle_incomplete");
    }

    @Test
    void missingZipFooterCannotBeAcceptedFromLocalRecordsAlone() throws Exception {
        byte[] bytes = Files.readAllBytes(bundle);
        int footer = bytes.length - 22;
        assertThat(ByteBuffer.wrap(bytes, footer, 4).order(ByteOrder.LITTLE_ENDIAN).getInt()).isEqualTo(0x06054b50);
        Path candidate = Files.write(root.resolve("truncated-footer.zip"), Arrays.copyOf(bytes, footer));
        assertRefused(candidate, "snapshot.bundle_incomplete");
    }

    @Test
    void storedMembersAndZip64CentralEntrySizesAreCompatible() throws Exception {
        Path candidate = Files.write(root.resolve("stored-zip64.zip"), zip64CentralEntry().bytes());
        var store = new SnapshotBundleStore();
        assertThat(store.verify(candidate)).isEmpty();
        assertThat(store.importInto(candidate, target, true)).isEmpty();
        assertThat(inventory(target).get(MANIFEST)).isEqualTo(
                BundleDigest.sha256Hex(new java.io.ByteArrayInputStream(readZip(bundle).get(MANIFEST))));
    }

    @ParameterizedTest
    @ValueSource(strings = {"truncated extra", "missing extra", "negative size", "offset past payload"})
    void invalidZip64CentralEntryCannotReachStaging(String defect) throws Exception {
        var entry = zip64CentralEntry();
        var bytes = ByteBuffer.wrap(entry.bytes()).order(ByteOrder.LITTLE_ENDIAN);
        switch (defect) {
            case "truncated extra" -> bytes.putShort(entry.extra() + 2, (short) 25);
            case "missing extra" -> bytes.putShort(entry.extra(), (short) 9);
            case "negative size" -> bytes.putLong(entry.extra() + 4, -1);
            case "offset past payload" -> bytes.putLong(entry.extra() + 20, entry.central());
            default -> throw new AssertionError(defect);
        }
        assertRefused(Files.write(root.resolve("invalid-zip64-entry.zip"), entry.bytes()),
                "snapshot.bundle_incomplete");
    }

    @ParameterizedTest
    @ValueSource(ints = {4, 6, 8})
    void splitDirectoryOrConflictingCountIsRefused(int footerField) throws Exception {
        byte[] bytes = Files.readAllBytes(bundle);
        int footer = bytes.length - 22;
        ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).putShort(footer + footerField, (short) 1);
        assertRefused(Files.write(root.resolve("split.zip"), bytes), "snapshot.bundle_incomplete");
    }

    private Zip64Entry zip64CentralEntry() throws Exception {
        var output = new java.io.ByteArrayOutputStream();
        try (var zip = new java.util.zip.ZipOutputStream(output)) {
            for (var member : readZip(bundle).entrySet()) {
                byte[] payload = member.getValue();
                var entry = new java.util.zip.ZipEntry(member.getKey());
                var crc = new java.util.zip.CRC32();
                crc.update(payload);
                entry.setMethod(java.util.zip.ZipEntry.STORED);
                entry.setSize(payload.length);
                entry.setCrc(crc.getValue());
                zip.putNextEntry(entry);
                zip.write(payload);
                zip.closeEntry();
            }
        }
        byte[] ordinary = output.toByteArray();
        ByteBuffer source = ByteBuffer.wrap(ordinary).order(ByteOrder.LITTLE_ENDIAN);
        int footer = ordinary.length - 22;
        int central = source.getInt(footer + 16);
        int nameLength = Short.toUnsignedInt(source.getShort(central + 28));
        int extraLength = Short.toUnsignedInt(source.getShort(central + 30));
        int extra = central + 46 + nameLength + extraLength;
        var zip64 = ByteBuffer.allocate(ordinary.length + 28).order(ByteOrder.LITTLE_ENDIAN);
        zip64.put(ordinary, 0, extra);
        zip64.putShort((short) 1).putShort((short) 24)
                .putLong(Integer.toUnsignedLong(source.getInt(central + 24)))
                .putLong(Integer.toUnsignedLong(source.getInt(central + 20)))
                .putLong(Integer.toUnsignedLong(source.getInt(central + 42)));
        zip64.put(ordinary, extra, ordinary.length - extra);
        zip64.putShort(central + 6, (short) 45);
        zip64.putInt(central + 20, -1);
        zip64.putInt(central + 24, -1);
        zip64.putShort(central + 30, (short) (extraLength + 28));
        zip64.putInt(central + 42, -1);
        zip64.putInt(footer + 28 + 12, source.getInt(footer + 12) + 28);
        return new Zip64Entry(zip64.array(), extra, central);
    }

    private record Zip64Entry(byte[] bytes, int extra, int central) {}

    @Test
    void declaredAliasCannotInstallTheReservedForeignLock() throws Exception {
        var entries = readZip(bundle);
        String alias = "lucene/artifacts/Write.Lock";
        entries.put(alias, new byte[] {1, 2, 3});
        var manifest = bundleManifest(entries);
        var declared = new java.util.ArrayList<>(manifest.members());
        declared.add(alias);
        entries.put(BUNDLE, JSON.writeValueAsBytes(new BundleManifest(manifest.envelopeVersion(),
                manifest.generationId(), manifest.profileHash(), manifest.sha256(), declared)));
        redigest(entries);
        Path candidate = root.resolve("declared-lock-alias.zip");
        writeZip(candidate, entries);
        assertRefused(candidate, "snapshot.unsafe_entry");
    }

    @Test
    void emptyParentMarkersAndForeignLockAreIgnoredInAnyOrder() throws Exception {
        var entries = readZip(bundle);
        var reordered = new java.util.LinkedHashMap<String, byte[]>();
        reordered.put("lucene/", new byte[0]);
        reordered.put(BUNDLE, entries.remove(BUNDLE));
        reordered.put("lucene/artifacts/", new byte[0]);
        reordered.put("lucene/artifacts/write.lock", new byte[]{1, 2, 3});
        reordered.putAll(entries);
        Path candidate = root.resolve("compatible.zip");
        writeZip(candidate, reordered);
        var store = new SnapshotBundleStore();
        assertThat(store.verify(candidate)).isEmpty();
        assertThat(store.importInto(candidate, target, true)).isEmpty();
        assertThat(inventory(target).keySet()).doesNotContain("lucene/artifacts/write.lock", BUNDLE);
        assertThat(JSON.readTree(target.resolve(MANIFEST).toFile()).path("generationId").asText())
                .isEqualTo(bundleManifest(reordered).generationId());
    }

    private void assertRefused(Path candidate, String expected) throws Exception {
        var store = new SnapshotBundleStore();
        var before = inventory(target);
        var verified = codes(store.verify(candidate));
        var imported = codes(store.importInto(candidate, target, true));
        var after = inventory(target);
        assertAll(
                () -> assertThat(verified).as("verify %s", candidate.getFileName()).containsExactly(expected),
                () -> assertThat(imported).as("import %s", candidate.getFileName()).containsExactly(expected),
                () -> assertThat(after).as("live files and receipt").isEqualTo(before));
    }

    private static void rewriteName(byte[] bytes, String from, String to, boolean local) {
        byte[] original = from.getBytes(StandardCharsets.UTF_8);
        byte[] replacement = to.getBytes(StandardCharsets.UTF_8);
        assertThat(replacement).hasSameSizeAs(original);
        ByteBuffer view = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
        int signature = local ? 0x04034b50 : 0x02014b50;
        int nameOffset = local ? 30 : 46;
        for (int offset = 0; offset <= bytes.length - nameOffset - original.length; offset++) {
            if (view.getInt(offset) == signature && Arrays.equals(bytes, offset + nameOffset,
                    offset + nameOffset + original.length, original, 0, original.length)) {
                System.arraycopy(replacement, 0, bytes, offset + nameOffset, replacement.length);
                return;
            }
        }
        throw new AssertionError("ZIP member header not found: " + from);
    }
}
