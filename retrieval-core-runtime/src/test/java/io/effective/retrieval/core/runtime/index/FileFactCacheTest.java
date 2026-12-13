package io.effective.retrieval.core.runtime.index;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.Link;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 157 (T006): the fact-cache round-trip (save→load equal), header field exactness, the
 * persisted resolution-key index, and corrupt/missing-cache handling (empty Optional → drives fallback).
 */
class FileFactCacheTest {

    private Artifact artifact(String id, String relpath) {
        Evidence ev = new Evidence("java-source", relpath, 10, 12, "snippet", "declared", Confidence.EXACT);
        return new Artifact(id, "java.class", "root", "Foo", "com.acme.Foo", "summary", "search text",
                relpath, Map.of("k", "v"), "java-source", "gen-1", List.of(ev));
    }

    private Link link(String id, String from, String to, String relpath) {
        Evidence ev = new Evidence("java-source", relpath, 5, 5, "call", "calls", Confidence.EXACT);
        return new Link(id, from, to, "java.calls", Confidence.EXACT, "calls", Map.of(),
                "java-source", "gen-1", List.of(ev));
    }

    private FileFactCache.CacheContents sampleCache() {
        FileFactCache.CacheHeader header = new FileFactCache.CacheHeader("157.1", "1",
                List.of("java-source", "tests-junit"), "sha256:abc");
        Map<String, FileFactCache.FileFactEntry> entries = new LinkedHashMap<>();
        Artifact a = artifact("java.class:com.acme.Foo", "src/Foo.java");
        entries.put("src/Foo.java", new FileFactCache.FileFactEntry("sha256:deadbeef",
                List.of(a), List.of(link("l1", "java.class:com.acme.Foo", "java.class:com.acme.Bar", "src/Foo.java")),
                List.of("java-source"), List.of("java.class:com.acme.Foo")));
        // Feature 163: the persisted resolution-key reverse index round-trips with the entries.
        Map<String, List<String>> resolutionKeys = new LinkedHashMap<>();
        resolutionKeys.put("type:com.acme.Bar", List.of("src/Foo.java"));
        resolutionKeys.put("method:com.acme.Bar#run#0", List.of("src/Foo.java"));
        return new FileFactCache.CacheContents(header, entries, resolutionKeys, List.of("calls"));
    }

    @Test
    void roundTripPreservesHeaderEntriesAndTheResolutionKeyIndex(@TempDir Path workspace) {
        FileFactCache.CacheContents original = sampleCache();
        FileFactCache.save(workspace, original);

        Optional<FileFactCache.CacheContents> loaded = FileFactCache.load(workspace);
        assertThat(loaded).isPresent();
        FileFactCache.CacheContents contents = loaded.get();

        assertThat(contents.header().cacheSchemaVersion()).isEqualTo("157.1");
        assertThat(contents.header().indexSchemaVersion()).isEqualTo("1");
        assertThat(contents.header().activePluginIds()).containsExactly("java-source", "tests-junit");
        assertThat(contents.header().profileInputHash()).isEqualTo("sha256:abc");

        assertThat(contents.entries()).containsKey("src/Foo.java");
        FileFactCache.FileFactEntry entry = contents.entries().get("src/Foo.java");
        assertThat(entry.contentHash()).isEqualTo("sha256:deadbeef");
        assertThat(entry.artifactIds()).containsExactly("java.class:com.acme.Foo");
        assertThat(entry.producerPluginIds()).containsExactly("java-source");
        assertThat(entry.materializedArtifacts()).hasSize(1);
        Artifact restored = entry.materializedArtifacts().get(0);
        assertThat(restored.id()).isEqualTo("java.class:com.acme.Foo");
        assertThat(restored.qualifiedName()).isEqualTo("com.acme.Foo");
        assertThat(restored.fields()).containsEntry("k", "v");
        assertThat(restored.evidence()).hasSize(1);
        assertThat(restored.evidence().get(0).sourcePath()).isEqualTo("src/Foo.java");
        assertThat(entry.rawLinks()).hasSize(1);
        assertThat(entry.rawLinks().get(0).targetId()).isEqualTo("java.class:com.acme.Bar");

        // Feature 163: the resolution-key reverse index survives save→reload byte-for-byte (FR-005).
        assertThat(contents.resolutionKeyIndex())
                .containsEntry("type:com.acme.Bar", List.of("src/Foo.java"))
                .containsEntry("method:com.acme.Bar#run#0", List.of("src/Foo.java"));
    }

    @Test
    void unsafePluginSnapshotsRoundTripIncludingDiagnostics(@TempDir Path workspace) {
        // Feature 164 (T003): the per-plugin complete-artifact snapshot (artifacts + diagnostics) must
        // survive save→reload byte-for-byte — it is the reuse source on a no-type-domain-change skip.
        FileFactCache.CacheHeader header = new FileFactCache.CacheHeader(FileFactCache.CACHE_SCHEMA_VERSION,
                "1", List.of("liquibase"), "sha256:abc");
        io.effective.retrieval.core.api.model.Diagnostic diag = new io.effective.retrieval.core.api.model.Diagnostic(
                "liquibase.defaults_displaced",
                io.effective.retrieval.core.api.model.DiagnosticSeverity.INFO, "displaced", List.of(),
                "db/master.xml", List.of(), "review", "gen-1", "liquibase", Map.of("n", 1));
        Artifact logical = artifact("java.class:com.acme.Logical", "changesets/tables.xml");
        Map<String, FileFactCache.PluginExtractionSnapshot> snapshots = new LinkedHashMap<>();
        snapshots.put("liquibase", new FileFactCache.PluginExtractionSnapshot(List.of(logical), List.of(diag)));
        FileFactCache.CacheContents original = new FileFactCache.CacheContents(header, Map.of(),
                Map.of(), List.of(), snapshots);

        FileFactCache.save(workspace, original);
        FileFactCache.CacheContents loaded = FileFactCache.load(workspace).orElseThrow();

        assertThat(loaded.unsafePluginSnapshots()).containsOnlyKeys("liquibase");
        FileFactCache.PluginExtractionSnapshot reloaded = loaded.unsafePluginSnapshots().get("liquibase");
        assertThat(reloaded.artifacts()).hasSize(1);
        assertThat(reloaded.artifacts().get(0).id()).isEqualTo("java.class:com.acme.Logical");
        assertThat(reloaded.diagnostics()).hasSize(1);
        assertThat(reloaded.diagnostics().get(0).code()).isEqualTo("liquibase.defaults_displaced");
        assertThat(reloaded.diagnostics().get(0).details()).containsEntry("n", 1);
        assertThat(reloaded.diagnostics().get(0).generationId()).isEqualTo("gen-1");
    }

    @Test
    void preFeature164CacheLoadsWithEmptySnapshots(@TempDir Path workspace) {
        // A cache written via the shortest (pre-164) constructor has no snapshots → an empty map on reload
        // (every unsafe plugin re-extracts; no skip). Belt-and-braces vs the bumped CACHE_SCHEMA_VERSION.
        FileFactCache.CacheHeader header = new FileFactCache.CacheHeader(FileFactCache.CACHE_SCHEMA_VERSION,
                "1", List.of("java-source"), "sha256:abc");
        FileFactCache.save(workspace, new FileFactCache.CacheContents(header, Map.of(), Map.of(),
                List.of()));
        assertThat(FileFactCache.load(workspace).orElseThrow().unsafePluginSnapshots()).isEmpty();
    }

    @Test
    void missingCacheLoadsEmpty(@TempDir Path workspace) {
        assertThat(FileFactCache.load(workspace)).isEmpty();
    }

    @Test
    void corruptCacheLoadsEmpty(@TempDir Path workspace) throws Exception {
        Files.createDirectories(workspace);
        // A non-gzip, non-JSON blob at the cache path → corrupt → empty Optional (drives fallback).
        Files.write(FileFactCache.cachePath(workspace), new byte[] {1, 2, 3, 4, 5});
        assertThat(FileFactCache.load(workspace)).isEmpty();
    }

    @Test
    void headerRoundTripsExactlyAcrossSaveAndReload(@TempDir Path workspace) {
        // The header carries the FOUR fields the fallback router compares (cacheSchemaVersion,
        // indexSchemaVersion, activePluginIds, profileInputHash). Each must survive save→reload byte-
        // for-byte so a real mismatch on the NEXT run is detectable (drives plugin_set/profile/schema
        // fallback reasons). A just-written-vs-arbitrary-literal check proves nothing; this proves the
        // persisted header equals the written header.
        FileFactCache.CacheHeader written = new FileFactCache.CacheHeader("157.1", "lucene-7",
                List.of("java-source", "tests-junit", "spring-data-jpa"), "sha256:cafef00d");
        Map<String, FileFactCache.FileFactEntry> entries = new LinkedHashMap<>();
        entries.put("src/Foo.java", new FileFactCache.FileFactEntry("sha256:deadbeef",
                List.of(artifact("java.class:com.acme.Foo", "src/Foo.java")), List.of(),
                List.of("java-source"), List.of("java.class:com.acme.Foo")));
        FileFactCache.save(workspace, new FileFactCache.CacheContents(written, entries, Map.of(),
                List.of()));

        FileFactCache.CacheHeader reloaded = FileFactCache.load(workspace).orElseThrow().header();
        assertThat(reloaded.cacheSchemaVersion()).isEqualTo("157.1");
        assertThat(reloaded.indexSchemaVersion()).isEqualTo("lucene-7");
        assertThat(reloaded.activePluginIds())
                .containsExactly("java-source", "tests-junit", "spring-data-jpa");
        assertThat(reloaded.profileInputHash()).isEqualTo("sha256:cafef00d");
        assertThat(reloaded).isEqualTo(written); // record equality over all four fields
    }

    @Test
    void truncatedGzipIsDetectedAsUnreadable(@TempDir Path workspace) throws Exception {
        // Write a valid cache, then TRUNCATE the gzip stream mid-stream. A corrupt/truncated gzip must be
        // reported unreadable (empty Optional) so the router falls back to a full rebuild (no_cache /
        // corrupt_cache), never serving a half-parsed cache.
        FileFactCache.save(workspace, sampleCache());
        Path cacheFile = FileFactCache.cachePath(workspace);
        byte[] full = Files.readAllBytes(cacheFile);
        assertThat(full.length).isGreaterThan(8); // ensure there is something to truncate past the header
        Files.write(cacheFile, java.util.Arrays.copyOf(full, full.length / 2)); // chop the deflate body
        assertThat(FileFactCache.load(workspace)).isEmpty();
    }

    @Test
    void contentHashIsDeterministicAndPrefixed() {
        String a = FileFactCache.contentHash("hello".getBytes());
        String b = FileFactCache.contentHash("hello".getBytes());
        String c = FileFactCache.contentHash("world".getBytes());
        assertThat(a).startsWith("sha256:").hasSize("sha256:".length() + 64);
        assertThat(a).isEqualTo(b);
        assertThat(a).isNotEqualTo(c);
    }

    @Test
    void committedContentFingerprintsRoundTrip(@TempDir Path workspace) {
        // Feature 165 (T003): the persisted id → fingerprint map round-trips save→load exactly.
        FileFactCache.CacheHeader header = new FileFactCache.CacheHeader(FileFactCache.CACHE_SCHEMA_VERSION,
                "1", List.of("java-source"), "sha256:abc");
        Map<String, String> fingerprints = new LinkedHashMap<>();
        fingerprints.put("java.class:com.acme.Foo", "sha256:1111");
        fingerprints.put("java.class:com.acme.Bar", "sha256:2222");
        FileFactCache.CacheContents original = new FileFactCache.CacheContents(header, Map.of(),
                Map.of(), List.of(), Map.of(), fingerprints);
        FileFactCache.save(workspace, original);

        Optional<FileFactCache.CacheContents> loaded = FileFactCache.load(workspace);
        assertThat(loaded).isPresent();
        assertThat(loaded.get().committedContentFingerprints()).isEqualTo(fingerprints);
    }

    @Test
    void absentFingerprintsFieldLoadsAsEmptyMap(@TempDir Path workspace) throws Exception {
        // Feature 165 (T003/FR-007): a cache JSON with NO committedContentFingerprints key (pre-165 shape)
        // loads the field as an empty map → the next incremental run takes the conservative full-union
        // fallback rather than NPEing or treating every artifact as changed against a missing map.
        FileFactCache.CacheHeader header = new FileFactCache.CacheHeader(FileFactCache.CACHE_SCHEMA_VERSION,
                "1", List.of("java-source"), "sha256:abc");
        FileFactCache.CacheContents withFp = new FileFactCache.CacheContents(header, Map.of(),
                Map.of(), List.of(), Map.of(),
                Map.of("java.class:com.acme.Foo", "sha256:1111"));
        FileFactCache.save(workspace, withFp);
        // STRIP the committedContentFingerprints key from the persisted gzip JSON to simulate a pre-165 cache.
        Path cacheFile = FileFactCache.cachePath(workspace);
        com.fasterxml.jackson.databind.ObjectMapper mapper = new com.fasterxml.jackson.databind.ObjectMapper();
        com.fasterxml.jackson.databind.JsonNode root;
        try (java.io.InputStream raw = Files.newInputStream(cacheFile);
                java.io.InputStream in = new java.util.zip.GZIPInputStream(raw)) {
            root = mapper.readTree(in);
        }
        ((com.fasterxml.jackson.databind.node.ObjectNode) root).remove("committedContentFingerprints");
        assertThat(root.has("committedContentFingerprints")).isFalse();
        try (java.io.OutputStream out = new java.util.zip.GZIPOutputStream(Files.newOutputStream(cacheFile))) {
            out.write(mapper.writeValueAsBytes(root));
        }

        Optional<FileFactCache.CacheContents> loaded = FileFactCache.load(workspace);
        assertThat(loaded).isPresent();
        assertThat(loaded.get().committedContentFingerprints()).isEmpty();
    }

    @Test
    void saveIsAtomicViaTempThenRename(@TempDir Path workspace) {
        FileFactCache.save(workspace, sampleCache());
        // After save, the cache file exists and NO leftover .tmp sibling remains.
        Path cacheFile = FileFactCache.cachePath(workspace);
        assertThat(Files.exists(cacheFile)).isTrue();
        try (var stream = Files.list(workspace)) {
            assertThat(stream.noneMatch(p -> p.getFileName().toString().contains(".tmp."))).isTrue();
        } catch (Exception ex) {
            throw new AssertionError(ex);
        }
    }
}
