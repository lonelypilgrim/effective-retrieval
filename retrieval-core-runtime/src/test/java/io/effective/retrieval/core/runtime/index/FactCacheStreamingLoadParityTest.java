package io.effective.retrieval.core.runtime.index;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.runtime.index.FileFactCache.CacheContents;
import io.effective.retrieval.core.runtime.index.FileFactCache.CacheHeader;
import io.effective.retrieval.core.runtime.index.FileFactCache.FileFactEntry;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 173 (lever b, Tests 4/9 + parity/fallback): the streaming token loader skips
 * {@code materializedArtifacts} for UNCHANGED no-safe-producer entries (FR-B1) yet stays
 * observationally equivalent to the eager load (FR-B2); always materializes changed-file entries
 * (C2 / FR-X5); and falls back to the eager load on any ambiguity (FR-B5).
 */
class FactCacheStreamingLoadParityTest {

    @TempDir
    Path tempDir;

    private static Evidence ev(String producer) {
        return new Evidence(producer, "src/X.java", 1, 2, "snip", "reason", Confidence.EXACT);
    }

    private static Artifact artifact(String id, String producer) {
        String kind = id.substring(0, id.indexOf(':'));
        return new Artifact(id, kind, "root", "n", "n", "summary", "txt", "src/X.java", Map.of(),
                producer, "gen-1", List.of(ev(producer)));
    }

    private static FileFactEntry entry(String producer, Artifact... artifacts) {
        return new FileFactEntry("sha256:hash-" + producer, List.of(artifacts), List.of(),
                List.of(producer), List.of(artifacts).stream().map(Artifact::id).toList());
    }

    private CacheContents writeCache(Map<String, FileFactEntry> entries) {
        CacheHeader header = new CacheHeader(FileFactCache.CACHE_SCHEMA_VERSION, "lucene-v1",
                List.of("java"), "profile-hash");
        CacheContents contents = new CacheContents(header, entries, Map.of(), List.of());
        FileFactCache.save(tempDir, contents);
        return contents;
    }

    @Test
    void unchangedNoSafeProducerEntryIsSkippedAndUnionMatchesEagerLoad() {
        Map<String, FileFactEntry> entries = new LinkedHashMap<>();
        entries.put("src/Java.java", entry("java", artifact("java.class:A", "java")));
        // An entry owned ONLY by an unsafe producer (e.g. liquibase) — sourced from 164 snapshots,
        // never re-added from the per-file cache.
        entries.put("src/db.xml", entry("liquibase", artifact("liquibase.changeset:c1", "liquibase")));
        writeCache(entries);

        FileFactCache.LoadSeam seam = new FileFactCache.LoadSeam();
        Optional<CacheContents> streamed = FileFactCache.loadStreaming(tempDir, Set.of("java"),
                Set.of(), seam);
        Optional<CacheContents> eager = FileFactCache.load(tempDir);

        assertThat(streamed).isPresent();
        assertThat(seam.treeBuildAvoided).isTrue();
        assertThat(seam.skippedEntryCount).as("the liquibase (no-safe-producer) entry was skipped")
                .isEqualTo(1);
        assertThat(seam.materializedEntryCount).as("the java (safe) entry was materialized").isEqualTo(1);

        // The safe entry's artifacts materialize identically to the eager load.
        assertThat(streamed.get().entries().get("src/Java.java").materializedArtifacts())
                .isEqualTo(eager.get().entries().get("src/Java.java").materializedArtifacts());
        // The skipped entry's materializedArtifacts are EMPTY — but it is owned only by an unsafe
        // producer, whose artifacts the reload loop filters out anyway (observationally equivalent).
        assertThat(streamed.get().entries().get("src/db.xml").materializedArtifacts()).isEmpty();
        // contentHash + producerPluginIds for the skipped entry are still loaded (change detection needs them).
        assertThat(streamed.get().entries().get("src/db.xml").contentHash())
                .isEqualTo(eager.get().entries().get("src/db.xml").contentHash());
        assertThat(streamed.get().entries().get("src/db.xml").producerPluginIds())
                .containsExactly("liquibase");
    }

    @Test
    void changedFileWithNoSafeProducerIsStillMaterialized() {
        // T021a / C2: a CHANGED file whose entry has NO safe producer is materialized UNCONDITIONALLY
        // (the loader's force set), so 163's bounded-relink closure is not starved.
        Map<String, FileFactEntry> entries = new LinkedHashMap<>();
        entries.put("src/db.xml", entry("liquibase", artifact("liquibase.changeset:c1", "liquibase")));
        writeCache(entries);

        FileFactCache.LoadSeam seam = new FileFactCache.LoadSeam();
        Optional<CacheContents> streamed = FileFactCache.loadStreaming(tempDir, Set.of("java"),
                Set.of("src/db.xml"), seam);
        Optional<CacheContents> eager = FileFactCache.load(tempDir);

        assertThat(seam.skippedEntryCount).as("changed-file entry is NOT skipped despite no safe producer")
                .isEqualTo(0);
        assertThat(seam.materializedEntryCount).isEqualTo(1);
        assertThat(streamed.get().entries().get("src/db.xml").materializedArtifacts())
                .as("byte-identical to the eager load for the changed-file closure")
                .isEqualTo(eager.get().entries().get("src/db.xml").materializedArtifacts());
    }

    @Test
    void safeProducerEntryAlwaysMaterializedEvenWhenUnchanged() {
        Map<String, FileFactEntry> entries = new LinkedHashMap<>();
        entries.put("src/Java.java", entry("java", artifact("java.class:A", "java")));
        writeCache(entries);

        FileFactCache.LoadSeam seam = new FileFactCache.LoadSeam();
        Optional<CacheContents> streamed = FileFactCache.loadStreaming(tempDir, Set.of("java"),
                Set.of(), seam);
        assertThat(seam.skippedEntryCount).isEqualTo(0);
        assertThat(streamed.get().entries().get("src/Java.java").materializedArtifacts()).hasSize(1);
    }

    @Test
    void missingCacheReturnsEmpty() {
        FileFactCache.LoadSeam seam = new FileFactCache.LoadSeam();
        assertThat(FileFactCache.loadStreaming(tempDir, Set.of("java"), Set.of(), seam)).isEmpty();
    }

    @Test
    void headerAndAuxiliaryStructuresMaterializedIdenticallyToEagerLoad() {
        // FR-B1: header, fingerprints, 164 snapshots, the 163 index and boundedLinkTypes still loaded.
        CacheHeader header = new CacheHeader(FileFactCache.CACHE_SCHEMA_VERSION, "lucene-v1",
                List.of("java", "liquibase"), "profile-hash");
        Map<String, FileFactEntry> entries = new LinkedHashMap<>();
        entries.put("src/Java.java", entry("java", artifact("java.class:A", "java")));
        Map<String, List<String>> resKeys = Map.of("key1", List.of("src/Java.java"));
        Map<String, String> fingerprints = Map.of("java.class:A", "sha256:fp");
        CacheContents contents = new CacheContents(header, entries, resKeys,
                List.of("calls"), Map.of(), fingerprints);
        FileFactCache.save(tempDir, contents);

        FileFactCache.LoadSeam seam = new FileFactCache.LoadSeam();
        CacheContents streamed = FileFactCache.loadStreaming(tempDir, Set.of("java"), Set.of(), seam)
                .orElseThrow();
        CacheContents eager = FileFactCache.load(tempDir).orElseThrow();
        assertThat(streamed.header()).isEqualTo(eager.header());
        assertThat(streamed.resolutionKeyIndex()).isEqualTo(eager.resolutionKeyIndex());
        assertThat(streamed.boundedLinkTypes()).isEqualTo(eager.boundedLinkTypes());
        assertThat(streamed.committedContentFingerprints()).isEqualTo(eager.committedContentFingerprints());
    }
}
