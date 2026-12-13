package io.effective.retrieval.core.runtime.index;

import io.effective.retrieval.core.runtime.index.FileFactCache.CacheContents;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.zip.GZIPOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 356 (SC-002 / FR-003): the cross-version compatibility gate for removing the persisted
 * {@code referrerIndex} field WITHOUT bumping {@code CACHE_SCHEMA_VERSION}.
 *
 * <p><strong>The fixture is LITERAL JSON on purpose.</strong> A fixture built by calling
 * {@code new CacheContents(...)} would be rewritten by the very change under test and would then
 * prove only that the new code can read its own output. Written as text, it keeps describing a cache
 * that a PRE-REMOVAL build actually wrote, which is the artefact an operator has on disk.
 *
 * <p>The two directions are not symmetric and both matter:
 *
 * <ul>
 *   <li><em>old cache → new code</em> ({@link #aCacheCarryingTheRemovedFieldStillLoads}) is what
 *       lets an existing project keep its cache across the upgrade instead of paying a full rebuild.
 *       The eager reader picks known keys off a parsed tree; the streaming reader absorbs the
 *       unknown field through its {@code default -> skipChildren()} arm.</li>
 *   <li><em>the field simply absent</em> ({@link #aCacheWithoutTheFieldStillLoads}) — both readers
 *       default it to empty and every other field still arrives. <strong>This case is NOT the
 *       rollback direction</strong> and must not be cited as it: it loads post-removal JSON with
 *       post-removal code, so it cannot say anything about a pre-removal build. The actual rollback
 *       demonstration is SC-007, which runs the pre-removal JAR over a cache written by the
 *       post-removal jar. Recorded because an earlier version of this javadoc did overclaim it.</li>
 * </ul>
 *
 * <p>This test is written to pass on BOTH sides of the removal: it names no removed symbol, and it
 * asserts on the fields that survive. If either case goes red, the no-bump decision is wrong and the
 * removal must re-price a {@code CACHE_SCHEMA_VERSION} bump (spec kill criterion 2).
 */
class FactCachePreRemovalFixtureTest {

    @TempDir
    Path workspace;

    /**
     * A cache exactly as a pre-removal build wrote it: every field the current writer emits, with
     * {@code referrerIndex} sitting in its historical position between {@code entries} and
     * {@code resolutionKeyIndex}. Position matters for the streaming reader, which walks fields in
     * document order.
     */
    private String preRemovalJson() {
        return """
                {
                  "header": {
                    "cacheSchemaVersion": "%s",
                    "indexSchemaVersion": "lucene-v1",
                    "activePluginIds": ["alpha"],
                    "profileInputHash": "sha256:profile"
                  },
                  "entries": {
                    "src/A.java": {
                      "contentHash": "sha256:aaa",
                      "producerPluginIds": ["alpha"],
                      "artifactIds": ["alpha.thing:A"],
                      "rawLinks": [],
                      "materializedArtifacts": []
                    }
                  },
                  "referrerIndex": {
                    "alpha.thing:A": ["src/A.java"],
                    "alpha.thing:B": ["src/A.java", "src/Z.java"]
                  },
                  "resolutionKeyIndex": { "type:com.acme.T": ["src/A.java"] },
                  "boundedLinkTypes": ["references"],
                  "unsafePluginSnapshots": {},
                  "committedContentFingerprints": { "alpha.thing:A": "sha256:fp" },
                  "committedSnapshotSignature": "sha256:snap",
                  "clusteringProjectionSignature": ""
                }
                """.formatted(FileFactCache.CACHE_SCHEMA_VERSION);
    }

    /** The same cache with the field simply absent — what a post-removal build writes. */
    private String postRemovalJson() {
        return preRemovalJson().replaceAll(
                "(?s)\"referrerIndex\"\\s*:\\s*\\{.*?\\},\\s*", "");
    }

    private void writeRaw(String json) throws Exception {
        Files.createDirectories(workspace);
        try (OutputStream out = Files.newOutputStream(FileFactCache.cachePath(workspace));
                GZIPOutputStream gz = new GZIPOutputStream(out)) {
            gz.write(json.getBytes(StandardCharsets.UTF_8));
        }
    }

    /** Everything the cache carries APART from the field under removal, asserted field by field. */
    private void assertSurvivingFieldsIntact(CacheContents contents) {
        assertThat(contents.header().cacheSchemaVersion()).isEqualTo(FileFactCache.CACHE_SCHEMA_VERSION);
        assertThat(contents.header().indexSchemaVersion()).isEqualTo("lucene-v1");
        assertThat(contents.header().activePluginIds()).containsExactly("alpha");
        assertThat(contents.header().profileInputHash()).isEqualTo("sha256:profile");
        assertThat(contents.entries()).containsOnlyKeys("src/A.java");
        assertThat(contents.entries().get("src/A.java").contentHash()).isEqualTo("sha256:aaa");
        assertThat(contents.entries().get("src/A.java").artifactIds()).containsExactly("alpha.thing:A");
        assertThat(contents.resolutionKeyIndex()).containsEntry("type:com.acme.T", List.of("src/A.java"));
        assertThat(contents.boundedLinkTypes()).containsExactly("references");
        assertThat(contents.committedContentFingerprints()).containsEntry("alpha.thing:A", "sha256:fp");
        assertThat(contents.committedSnapshotSignature()).isEqualTo("sha256:snap");
        assertThat(contents.clusteringProjectionSignature()).isEmpty();
    }

    @Test
    void aCacheCarryingTheRemovedFieldStillLoads() throws Exception {
        writeRaw(preRemovalJson());

        Optional<CacheContents> eager = FileFactCache.load(workspace);
        assertThat(eager).isPresent();
        assertSurvivingFieldsIntact(eager.get());

        FileFactCache.LoadSeam seam = new FileFactCache.LoadSeam();
        Optional<CacheContents> streamed =
                FileFactCache.loadStreaming(workspace, Set.of("alpha"), Set.of(), seam);
        assertThat(streamed).isPresent();
        assertSurvivingFieldsIntact(streamed.get());
        // The streaming reader must have STREAMED it, not silently fallen back to the eager path —
        // a fallback would read the unknown field through a different code path and prove nothing
        // about `default -> skipChildren()`, which is the mechanism the no-bump decision rests on.
        assertThat(seam.streamingLoadUsed).isTrue();
    }

    @Test
    void aCacheWithoutTheFieldStillLoads() throws Exception {
        String json = postRemovalJson();
        assertThat(json).doesNotContain("referrerIndex"); // the fixture edit actually removed it
        writeRaw(json);

        Optional<CacheContents> eager = FileFactCache.load(workspace);
        assertThat(eager).isPresent();
        assertSurvivingFieldsIntact(eager.get());

        FileFactCache.LoadSeam seam = new FileFactCache.LoadSeam();
        Optional<CacheContents> streamed =
                FileFactCache.loadStreaming(workspace, Set.of("alpha"), Set.of(), seam);
        assertThat(streamed).isPresent();
        assertSurvivingFieldsIntact(streamed.get());
        assertThat(seam.streamingLoadUsed).isTrue();
    }
}
