package io.effective.retrieval.core.runtime.index;

import io.effective.retrieval.core.runtime.index.FileFactCache.CacheContents;
import io.effective.retrieval.core.runtime.index.FileFactCache.CacheHeader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.zip.GZIPOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 251 (T001 / User Story 3 / FR-011): first-class, directly-unit-testable contract for the
 * new header-only peek accessor {@link FileFactCache#peekProfileInputHash(Path)}. These cover each
 * FR-011 unhappy path DIRECTLY (no coordinator/export wiring), with exact {@code Optional} / verbatim
 * assertions. The bounded-read cases (e/f) use a POISON {@code entries} payload that WOULD throw if
 * materialized — returning the header value proves {@code entries} was never deserialized.
 */
class FileFactCacheHeaderPeekTest {

    @TempDir
    Path workspace;

    /** (d) valid header → exact value, verbatim (sha256:-prefixed). */
    @Test
    void validHeaderReturnsExactValueVerbatim() {
        String hash = "sha256:DEADBEEFCAFEBABE0123456789ABCDEF0123456789ABCDEF0123456789ABCDEF01";
        saveCacheWithHash(hash);
        assertThat(FileFactCache.peekProfileInputHash(workspace)).isEqualTo(Optional.of(hash));
    }

    /** (d') non-blank, malformed (no sha256: prefix) → returned VERBATIM, not mapped to empty (FR-010). */
    @Test
    void nonBlankMalformedHeaderReturnedVerbatim() {
        String legacy = "legacy-hash-123";
        saveCacheWithHash(legacy);
        assertThat(FileFactCache.peekProfileInputHash(workspace)).isEqualTo(Optional.of(legacy));
    }

    /** (a) absent cache file → Optional.empty(). */
    @Test
    void absentCacheEmpty() {
        assertThat(FileFactCache.peekProfileInputHash(workspace)).isEmpty();
    }

    /** (c) header present but profileInputHash null → Optional.empty(). */
    @Test
    void nullHeaderHashEmpty() {
        saveCacheWithHash(null);
        assertThat(FileFactCache.peekProfileInputHash(workspace)).isEmpty();
    }

    /** (c) header present but profileInputHash blank → Optional.empty(). */
    @Test
    void blankHeaderHashEmpty() {
        saveCacheWithHash("   ");
        assertThat(FileFactCache.peekProfileInputHash(workspace)).isEmpty();
    }

    /** (b) corrupt/truncated gzip → Optional.empty() and NEVER throws. */
    @Test
    void corruptGzipEmptyNoThrow() throws Exception {
        Files.createDirectories(workspace);
        Files.write(FileFactCache.cachePath(workspace),
                "this-is-not-gzip-or-json".getBytes(StandardCharsets.UTF_8));
        assertThat(FileFactCache.peekProfileInputHash(workspace)).isEmpty();
    }

    /** (b) valid gzip but truncated/garbage JSON inside → Optional.empty(), no throw. */
    @Test
    void truncatedJsonEmptyNoThrow() throws Exception {
        Files.createDirectories(workspace);
        try (OutputStream out = new GZIPOutputStream(
                Files.newOutputStream(FileFactCache.cachePath(workspace)))) {
            out.write("{\"header\": {\"profileInputHash\": ".getBytes(StandardCharsets.UTF_8));
        }
        assertThat(FileFactCache.peekProfileInputHash(workspace)).isEmpty();
    }

    /**
     * (e) BOUNDED READ — poison entries non-materialization (FR-004): a VALID header followed by an
     * {@code entries} payload whose entry's {@code materializedArtifacts} is a SCALAR string (structurally
     * invalid for {@code List<Artifact>} — would throw if deserialized). The peek STILL returns the header
     * hash → {@code entries} was provably never materialized (a full read would have thrown).
     */
    @Test
    void poisonEntriesBoundedReadReturnsHeader() throws Exception {
        String hash = "sha256:AAAA111122223333444455556666777788889999AAAABBBBCCCCDDDDEEEEFFFF0000";
        // header BEFORE poison entries
        writeRawGzipCache(workspace,
                "{\"header\":" + headerJson(hash) + ",\"entries\":" + poisonEntriesJson() + "}");
        // Soundness: the full eager load() of the SAME bytes materializes entries and so trips on the
        // poison payload (caught → empty). The header-only peek, by contrast, returns the hash — proving
        // it never deserialized entries.
        assertThat(FileFactCache.load(workspace)).isEmpty();
        assertThat(FileFactCache.peekProfileInputHash(workspace)).isEqualTo(Optional.of(hash));
    }

    /**
     * (f) ADVERSARIAL field order (FR-004 / US3 #6): the SAME poison {@code entries} placed BEFORE
     * {@code header}. Returning the header hash proves BOTH order-agnosticism AND that {@code entries}
     * (the poison value) was never materialized.
     */
    @Test
    void poisonEntriesBeforeHeaderStillReadsHash() throws Exception {
        String hash = "sha256:1234567890ABCDEF1234567890ABCDEF1234567890ABCDEF1234567890ABCDEF12";
        writeRawGzipCache(workspace,
                "{\"entries\":" + poisonEntriesJson() + ",\"header\":" + headerJson(hash) + "}");
        // The peek locates header AFTER skipping the poison entries (order-agnostic) without
        // materializing them; the full load() of the same bytes trips on the poison (caught → empty).
        assertThat(FileFactCache.load(workspace)).isEmpty();
        assertThat(FileFactCache.peekProfileInputHash(workspace)).isEqualTo(Optional.of(hash));
    }

    // --- helpers ---

    /** Saves a real fact-cache via FileFactCache.save with the given header hash (null allowed). */
    private void saveCacheWithHash(String hash) {
        CacheHeader header = new CacheHeader(
                FileFactCache.CACHE_SCHEMA_VERSION, "schema-1", List.of("plugin-x"), hash);
        CacheContents contents = new CacheContents(header, Map.of(), Map.of(), List.of());
        FileFactCache.save(workspace, contents);
    }

    /** JSON for a CacheHeader carrying the given hash (manually built so field order is controlled). */
    private static String headerJson(String hash) {
        return "{\"cacheSchemaVersion\":\"" + FileFactCache.CACHE_SCHEMA_VERSION + "\","
                + "\"indexSchemaVersion\":\"schema-1\","
                + "\"activePluginIds\":[\"plugin-x\"],"
                + "\"profileInputHash\":\"" + hash + "\"}";
    }

    /**
     * A structurally-INVALID entries payload: one relpath whose entry's materializedArtifacts is a
     * scalar string. Deserializing as {@code Map<String, FileFactEntry>} (materializedArtifacts =
     * {@code List<Artifact>}) would throw MismatchedInputException. The peek must never touch it.
     */
    private static String poisonEntriesJson() {
        return "{\"src/Poison.java\":{\"contentHash\":\"sha256:x\","
                + "\"producerPluginIds\":[\"p\"],\"artifactIds\":[\"a\"],\"rawLinks\":[],"
                + "\"materializedArtifacts\":\"THIS-IS-A-STRING-NOT-AN-ARRAY-WOULD-THROW\"}}";
    }

    private static void writeRawGzipCache(Path workspace, String json) throws Exception {
        Files.createDirectories(workspace);
        try (OutputStream out = new GZIPOutputStream(
                Files.newOutputStream(FileFactCache.cachePath(workspace)))) {
            out.write(json.getBytes(StandardCharsets.UTF_8));
        }
    }
}
