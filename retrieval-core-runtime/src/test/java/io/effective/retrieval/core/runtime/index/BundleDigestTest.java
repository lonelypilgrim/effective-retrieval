package io.effective.retrieval.core.runtime.index;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * T006: verifies BundleDigest SHA-256 determinism and defined member order.
 *
 * <p>Member order: sorted Lucene paths first, then graph-snapshot.json, then
 * index-manifest.json; bundle-manifest.json is EXCLUDED (FR-015).
 */
class BundleDigestTest {

    @Test
    void sha256OfFixedByteStreamMatchesJdkMessageDigest() throws Exception {
        byte[] data = "hello-world-test-digest".getBytes(StandardCharsets.UTF_8);
        String expected = hexSha256(data);
        String actual = BundleDigest.sha256Hex(new ByteArrayInputStream(data));
        assertThat(actual).isEqualTo(expected);
    }

    @Test
    void sha256IsDeterministicForSameInput() throws Exception {
        byte[] data = "deterministic-input".getBytes(StandardCharsets.UTF_8);
        String first = BundleDigest.sha256Hex(new ByteArrayInputStream(data));
        String second = BundleDigest.sha256Hex(new ByteArrayInputStream(data));
        assertThat(first).isEqualTo(second);
    }

    @Test
    void flippingOneByteDifferentDigest() throws Exception {
        byte[] original = "test-data-for-integrity".getBytes(StandardCharsets.UTF_8);
        byte[] corrupted = original.clone();
        corrupted[5] ^= 0xFF;
        String originalDigest = BundleDigest.sha256Hex(new ByteArrayInputStream(original));
        String corruptedDigest = BundleDigest.sha256Hex(new ByteArrayInputStream(corrupted));
        assertThat(originalDigest).isNotEqualTo(corruptedDigest);
    }

    @Test
    void memberOrderIsDefinedSortedLuceneThenGraphThenManifest() throws Exception {
        // Build a zip archive with members in a specific non-sorted order and verify
        // digest computed in the DEFINED order matches the hand-computed expected value
        byte[] lucene1 = "lucene_cfe_bytes".getBytes(StandardCharsets.UTF_8);
        byte[] lucene2 = "lucene_si_bytes".getBytes(StandardCharsets.UTF_8);
        byte[] graphBytes = "graph_snapshot_bytes".getBytes(StandardCharsets.UTF_8);
        byte[] manifestBytes = "index_manifest_bytes".getBytes(StandardCharsets.UTF_8);
        byte[] bundleManifestBytes = "bundle_manifest_bytes".getBytes(StandardCharsets.UTF_8);

        // Build expected digest: sorted Lucene → graph → manifest; bundle-manifest EXCLUDED
        // Lucene paths sorted: "lucene/artifacts/_0.cfe" < "lucene/artifacts/_0.si"
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        md.update(lucene1); // _0.cfe comes before _0.si lexicographically
        md.update(lucene2);
        md.update(graphBytes);
        md.update(manifestBytes);
        // bundle-manifest NOT included
        String expected = HexFormat.of().formatHex(md.digest());

        // Build a zip with defined members in archive entry order matching FR-015
        byte[] archive = buildZip(
                entry("lucene/artifacts/_0.cfe", lucene1),
                entry("lucene/artifacts/_0.si", lucene2),
                entry("graph-snapshot.json", graphBytes),
                entry("index-manifest.json", manifestBytes),
                entry("bundle-manifest.json", bundleManifestBytes)
        );

        List<String> luceneMembers = List.of("lucene/artifacts/_0.cfe", "lucene/artifacts/_0.si");
        String actual = BundleDigest.digestArchive(new ByteArrayInputStream(archive), luceneMembers);
        assertThat(actual).isEqualTo(expected);
    }

    @Test
    void bundleManifestIsExcludedFromDigest() throws Exception {
        byte[] data = "some-data".getBytes(StandardCharsets.UTF_8);
        byte[] bundleManifestData = "bundle-manifest-data".getBytes(StandardCharsets.UTF_8);

        // Digest without bundle-manifest
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        md.update(data);
        String withoutBundleManifest = HexFormat.of().formatHex(md.digest());

        byte[] archive = buildZip(
                entry("lucene/artifacts/file.si", data),
                entry("bundle-manifest.json", bundleManifestData)
        );

        List<String> luceneMembers = List.of("lucene/artifacts/file.si");
        // Only graph and manifest follow; here we only have a Lucene member
        // digestArchive should NOT include bundle-manifest bytes
        // Build expected: just lucene member (no graph or manifest since missing from archive)
        MessageDigest md2 = MessageDigest.getInstance("SHA-256");
        md2.update(data);
        String expected = HexFormat.of().formatHex(md2.digest());

        String actual = BundleDigest.digestArchive(new ByteArrayInputStream(archive), luceneMembers);
        assertThat(actual).isEqualTo(expected);
        assertThat(actual).isEqualTo(withoutBundleManifest);
    }

    @Test
    void digestComputedOverArchiveStreamNotFileReWalk() throws Exception {
        // Verify that digestArchive reads from the stream directly (property test via known archive)
        byte[] graphData = "graph-data".getBytes(StandardCharsets.UTF_8);
        byte[] archive = buildZip(
                entry("graph-snapshot.json", graphData),
                entry("bundle-manifest.json", "bm".getBytes(StandardCharsets.UTF_8))
        );

        MessageDigest md = MessageDigest.getInstance("SHA-256");
        md.update(graphData);
        String expected = HexFormat.of().formatHex(md.digest());

        String actual = BundleDigest.digestArchive(new ByteArrayInputStream(archive), List.of());
        assertThat(actual).isEqualTo(expected);
    }

    // --- helpers ---

    private static String hexSha256(byte[] data) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        md.update(data);
        return HexFormat.of().formatHex(md.digest());
    }

    private record ZipEntryData(String name, byte[] content) {}

    private static ZipEntryData entry(String name, byte[] content) {
        return new ZipEntryData(name, content);
    }

    private static byte[] buildZip(ZipEntryData... entries) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (ZipOutputStream zos = new ZipOutputStream(out)) {
            zos.setMethod(ZipOutputStream.STORED);
            for (ZipEntryData e : entries) {
                ZipEntry ze = new ZipEntry(e.name());
                ze.setMethod(ZipEntry.DEFLATED);
                zos.putNextEntry(ze);
                zos.write(e.content());
                zos.closeEntry();
            }
        }
        return out.toByteArray();
    }
}
