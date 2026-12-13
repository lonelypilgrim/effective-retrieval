package io.effective.retrieval.core.runtime.service;

import io.effective.retrieval.core.runtime.index.FileFactCache;
import io.effective.retrieval.core.runtime.index.FileFactCache.CacheContents;
import io.effective.retrieval.core.runtime.index.FileFactCache.CacheHeader;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.SnapshotTestFixtures;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 251 (T002): direct unit tests of the package-private
 * {@link RetrievalService#resolveProfileHash(Path)} — the EXACT bug fix. Drives the real persisted
 * content hash, the two failure-case bugs (A: same-dir re-index under a different profile; B: same
 * profile / different dir), the unknown/corrupt/manifest sentinel paths, the stale-cache no-recompute
 * regression, and the resolver-level malformed-but-non-blank verbatim guard. Exact-value assertions.
 */
class RetrievalServiceProfileHashTest {

    @TempDir
    Path projectA;

    @TempDir
    Path projectB;

    /** SC-001 / FR-002: resolved value equals the persisted header hash, is sha256:-prefixed, and is NOT a dir-name hash. */
    @Test
    void resolvesRealPersistedHash() throws Exception {
        buildAndIndex(projectA, "pluginSettings:\n  alpha: one\n");
        RetrievalService svc = buildService(projectA);

        String resolved = svc.resolveProfileHash(projectA);
        String persisted = FileFactCache.peekProfileInputHash(
                IndexingCoordinator.workspacePath(projectA)).orElseThrow();

        assertThat(resolved).isEqualTo(persisted);
        assertThat(resolved).startsWith("sha256:");
        assertThat(resolved).isNotEqualTo("profile-" + projectA.getFileName().toString().hashCode());
    }

    /**
     * SC-002 / bug case A (the dirname-collision bug): the SAME physical dir D re-indexed under a
     * DIFFERENT profile yields a DIFFERENT hash, and NEITHER equals the old dir-name placeholder.
     */
    @Test
    void sameDirReindexDifferentProfileChangesHash() throws Exception {
        buildAndIndex(projectA, "pluginSettings:\n  alpha: one\n");
        String hX = buildService(projectA).resolveProfileHash(projectA);

        // Mutate the on-disk profile in the SAME dir D to a different ProfileInputHash input, re-index.
        writeProfile(projectA, "pluginSettings:\n  alpha: TWO\n");
        index(projectA);
        String hY = buildService(projectA).resolveProfileHash(projectA);

        String dirNamePlaceholder = "profile-" + projectA.getFileName().toString().hashCode();
        assertThat(hX).isNotEqualTo(hY);
        assertThat(hX).isNotEqualTo(dirNamePlaceholder);
        assertThat(hY).isNotEqualTo(dirNamePlaceholder);
    }

    /** SC-003 / bug case B: same profile content in two DIFFERENT dirs → EQUAL content-derived hashes. */
    @Test
    void sameProfileDifferentDirEqual() throws Exception {
        buildAndIndex(projectA, "pluginSettings:\n  shared: yes\n");
        buildAndIndex(projectB, "pluginSettings:\n  shared: yes\n");

        String hA = buildService(projectA).resolveProfileHash(projectA);
        String hB = buildService(projectB).resolveProfileHash(projectB);

        assertThat(hA).isEqualTo(hB);
    }

    /** SC-004 / FR-003: no fact-cache → exactly "profile-unknown", no throw. */
    @Test
    void noCacheReturnsUnknownSentinel() {
        // projectA never indexed: no .effective-retrieval/fact-cache.json.gz
        assertThat(buildService(projectA).resolveProfileHash(projectA)).isEqualTo("profile-unknown");
    }

    /** US2 #2 / FR-003: a corrupt fact-cache surfaces as the sentinel end-to-end through the resolver, no throw. */
    @Test
    void corruptCacheResolvesToUnknownSentinel() throws Exception {
        Path workspace = IndexingCoordinator.workspacePath(projectA);
        Files.createDirectories(workspace);
        Files.write(FileFactCache.cachePath(workspace),
                "garbage-not-gzip".getBytes(StandardCharsets.UTF_8));
        assertThat(buildService(projectA).resolveProfileHash(projectA)).isEqualTo("profile-unknown");
    }

    /**
     * US1 #6 / SC-009 / FR-008 (stale-cache, no read-path recompute): mutate the on-disk profile in D
     * WITHOUT re-indexing → resolver STILL returns the last-persisted header hash H1. Had the read path
     * recomputed, the mutated profile would produce a value != H1, so equality IS the no-recompute proof.
     */
    @Test
    void staleCacheReturnsPersistedHash() throws Exception {
        buildAndIndex(projectA, "pluginSettings:\n  alpha: one\n");
        String h1 = buildService(projectA).resolveProfileHash(projectA);

        // Mutate the profile file but do NOT re-index — the persisted header still carries H1.
        writeProfile(projectA, "pluginSettings:\n  alpha: MUTATED-WITHOUT-REINDEX\n");
        String afterMutation = buildService(projectA).resolveProfileHash(projectA);

        assertThat(afterMutation).isEqualTo(h1);
    }

    /**
     * FR-010 (resolver-level): a non-blank, non-sha256: persisted hash is returned VERBATIM, not the
     * sentinel. Distinct from the accessor-level verbatim test.
     */
    @Test
    void resolverReturnsMalformedNonBlankHashVerbatim() {
        Path workspace = IndexingCoordinator.workspacePath(projectA);
        CacheHeader header = new CacheHeader(
                FileFactCache.CACHE_SCHEMA_VERSION, "schema-1", List.of("p"), "legacy-hash-123");
        FileFactCache.save(workspace, new CacheContents(header, Map.of(), Map.of(), List.of()));

        assertThat(buildService(projectA).resolveProfileHash(projectA)).isEqualTo("legacy-hash-123");
    }

    /**
     * US2 #4 / FR-003 (anti-regression): a MANIFEST present but fact-cache ABSENT → exactly
     * "profile-unknown", NEVER the deleted dir-name placeholder.
     */
    @Test
    void manifestPresentCacheAbsentNeverResurrectsPlaceholder() throws Exception {
        buildAndIndex(projectA, "pluginSettings:\n  alpha: one\n");
        Path workspace = IndexingCoordinator.workspacePath(projectA);
        // Keep the manifest; delete ONLY the fact-cache.
        Files.delete(FileFactCache.cachePath(workspace));
        assertThat(Files.exists(IndexingCoordinator.manifestPath(projectA))).isTrue();

        String resolved = buildService(projectA).resolveProfileHash(projectA);
        assertThat(resolved).isEqualTo("profile-unknown");
        assertThat(resolved).isNotEqualTo("profile-" + projectA.getFileName().toString().hashCode());
    }

    // --- helpers ---

    private void buildAndIndex(Path project, String profileYaml) throws Exception {
        writeSource(project);
        writeProfile(project, profileYaml);
        index(project);
    }

    private void index(Path project) {
        RetrievalRuntimeFactory.withPlugins(List.of(new SnapshotTestFixtures.MinimalPlugin()))
                .create(project).indexProject(project);
    }

    private RetrievalService buildService(Path project) {
        return RetrievalRuntimeFactory.withPlugins(List.of(new SnapshotTestFixtures.MinimalPlugin()))
                .create(project);
    }

    private void writeSource(Path project) throws Exception {
        Files.writeString(project.resolve("pom.xml"),
                "<project><modelVersion>4.0.0</modelVersion><groupId>test</groupId>"
                        + "<artifactId>app</artifactId><version>1.0</version></project>");
    }

    private void writeProfile(Path project, String profileYaml) throws Exception {
        Files.writeString(project.resolve("retrieval-profile.yml"), profileYaml);
    }
}
