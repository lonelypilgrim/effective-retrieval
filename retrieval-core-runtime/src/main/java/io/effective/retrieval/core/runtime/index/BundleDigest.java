package io.effective.retrieval.core.runtime.index;

import java.io.IOException;
import java.io.InputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * SHA-256 digest helpers for snapshot bundle integrity (FR-015).
 *
 * <p>The digest is computed over the archive byte-stream in a DEFINED member order:
 * lexicographically-sorted Lucene member paths first, then {@code graph-snapshot.json},
 * then {@code index-manifest.json}. The bundle manifest carries the digest and is excluded
 * from it. Bundle verification hashes the exact staged files eligible for publication.
 *
 * @since 094
 */
public final class BundleDigest {

    static final String GRAPH_SNAPSHOT_ENTRY = "graph-snapshot.json";
    static final String INDEX_MANIFEST_ENTRY = "index-manifest.json";
    static final String BUNDLE_MANIFEST_ENTRY = BundleManifest.ENTRY_NAME;

    private BundleDigest() {
        throw new UnsupportedOperationException("utility class");
    }

    /**
     * Computes the SHA-256 hex digest of the raw bytes from {@code in}.
     *
     * @param in input stream (consumed, not closed)
     * @return lowercase hex SHA-256 string
     */
    public static String sha256Hex(InputStream in) throws IOException {
        MessageDigest md = newDigest();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) != -1) {
            md.update(buf, 0, n);
        }
        return HexFormat.of().formatHex(md.digest());
    }

    /**
     * Computes the SHA-256 hex digest over the archive byte-stream in FR-015 member order.
     *
     * <p>Order: {@code luceneMembers} (sorted lexicographically, subset of archive entries whose
     * names start with {@code lucene/}) first, then {@code graph-snapshot.json}, then
     * {@code index-manifest.json}, then the optional {@code coverage-receipts.json.gz} (feature 533);
     * {@code bundle-manifest.json} is EXCLUDED regardless.
     *
     * <p>All archive entries are read from the stream at most once; entries not in the digest
     * set are skipped (their content is not fed into the digest).
     *
     * @param archiveStream ZIP archive stream (consumed, not closed by this method)
     * @param luceneMembers sorted list of Lucene archive entry names to include in the digest
     * @return lowercase hex SHA-256 string
     */
    public static String digestArchive(InputStream archiveStream, List<String> luceneMembers)
            throws IOException {
        // Read all relevant entries from the archive into memory, then apply them in order.
        // The archive may present entries in any order.
        Map<String, byte[]> entryContents = new HashMap<>();

        try (ZipInputStream zis = new ZipInputStream(archiveStream)) {
            ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) {
                String name = entry.getName();
                if (!BUNDLE_MANIFEST_ENTRY.equals(name)) {
                    entryContents.put(name, zis.readAllBytes());
                }
                zis.closeEntry();
            }
        }

        return digestEntries(entryContents, luceneMembers);
    }

    /**
     * Computes the SHA-256 hex digest over pre-loaded entry bytes in FR-015 member order.
     *
     * @param entries       map of entry name → raw bytes (bundle-manifest excluded or present — ignored)
     * @param luceneMembers sorted list of Lucene archive entry names to include in the digest
     * @return lowercase hex SHA-256 string
     */
    static String digestEntries(Map<String, byte[]> entries, List<String> luceneMembers) {
        MessageDigest md = newDigest();

        // 1. Sorted Lucene member paths
        List<String> sortedLucene = new ArrayList<>(luceneMembers);
        Collections.sort(sortedLucene);
        for (String name : sortedLucene) {
            byte[] content = entries.get(name);
            if (content != null) {
                md.update(content);
            }
        }

        // 2. graph-snapshot.json
        byte[] graphContent = entries.get(GRAPH_SNAPSHOT_ENTRY);
        if (graphContent != null) {
            md.update(graphContent);
        }

        // 3. index-manifest.json
        byte[] manifestContent = entries.get(INDEX_MANIFEST_ENTRY);
        if (manifestContent != null) {
            md.update(manifestContent);
        }

        // 4. Feature 533 (D11): the optional receipts sidecar, last when present.
        byte[] receiptsContent = entries.get(BundleArchive.RECEIPTS);
        if (receiptsContent != null) {
            md.update(receiptsContent);
        }

        return HexFormat.of().formatHex(md.digest());
    }

    static String digestStaged(java.nio.file.Path payload, List<String> orderedMembers) throws IOException {
        MessageDigest digest = newDigest();
        byte[] buffer = new byte[8192];
        for (String member : orderedMembers) {
            try (var in = java.nio.file.Files.newInputStream(payload.resolve(member))) {
                for (int count; (count = in.read(buffer)) != -1;) {
                    digest.update(buffer, 0, count);
                }
            }
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    static MessageDigest newDigest() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException ex) {
            // SHA-256 is guaranteed by the JDK spec
            throw new IllegalStateException("SHA-256 not available", ex);
        }
    }
}
