package io.effective.retrieval.core.runtime.index;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.runtime.index.FileFactCache.CacheContents;
import io.effective.retrieval.core.runtime.index.FileFactCache.CacheHeader;
import io.effective.retrieval.core.runtime.index.IncrementalIndexingPlan.Decision;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/**
 * Feature 174 (T027a, C1/SC-003): {@link IncrementalIndexingPlan#decide} with {@code force=true} returns a
 * FULL_REBUILD (reason {@code forced_recovery}) over an OTHERWISE-VALID cache header — proving the missing
 * link that a forced recovery CANNOT skip re-extraction even when the cache header is valid on
 * {@code CACHE_SCHEMA_VERSION} + {@code indexSchemaVersion} (the Lucene-only-incompatibility dimension the
 * header does NOT track). {@code force=false} over the SAME valid header still chooses incremental/noop.
 */
class IncrementalForcedRebuildTest {

    private static final String PROFILE_HASH = "profile-hash-x";
    private static final List<String> PLUGIN_IDS = List.of("java-source");

    @Test
    void forceTrueReturnsForcedRecoveryFullRebuildOverValidCacheHeader() {
        // A cache header that is VALID on every dimension decide checks today (so force=false would NOT
        // full-rebuild for header reasons). The single-file MODIFY + safe-owned makes force=false → INCREMENTAL.
        Optional<CacheContents> validCache = validCache();
        ChangeDetector.ChangeSet singleModify = new ChangeDetector.ChangeSet(
                java.util.Set.of(), java.util.Set.of("a/B.java"), java.util.Set.of(),
                java.util.Set.of("a/C.java"));

        IncrementalIndexingPlan forced = IncrementalIndexingPlan.decide(validCache, PROFILE_HASH, PLUGIN_IDS,
                LuceneArtifactSearchSchema.indexSchemaVersion(), singleModify, true, true, true, true);

        assertThat(forced.decision()).isEqualTo(Decision.FULL_REBUILD);
        assertThat(forced.fallbackReason()).isEqualTo("forced_recovery");
    }

    @Test
    void forceFalseOverSameValidHeaderStillChoosesIncremental() {
        Optional<CacheContents> validCache = validCache();
        ChangeDetector.ChangeSet singleModify = new ChangeDetector.ChangeSet(
                java.util.Set.of(), java.util.Set.of("a/B.java"), java.util.Set.of(),
                java.util.Set.of("a/C.java"));

        IncrementalIndexingPlan notForced = IncrementalIndexingPlan.decide(validCache, PROFILE_HASH, PLUGIN_IDS,
                LuceneArtifactSearchSchema.indexSchemaVersion(), singleModify, true, true, true, false);

        assertThat(notForced.decision())
                .as("a non-forced single-file safe-owned MODIFY over a valid header takes the incremental path")
                .isEqualTo(Decision.INCREMENTAL);
    }

    @Test
    void forceTrueShortCircuitsBeforeNoOpOnAnUnchangedTree() {
        // Even a NO-CHANGE tree (which force=false would treat as NOOP) becomes a forced full rebuild — the
        // short-circuit is at the very top of decide, before any cache-header or no-op check.
        Optional<CacheContents> validCache = validCache();
        ChangeDetector.ChangeSet noChange = new ChangeDetector.ChangeSet(
                java.util.Set.of(), java.util.Set.of(), java.util.Set.of(), java.util.Set.of("a/C.java"));

        IncrementalIndexingPlan forced = IncrementalIndexingPlan.decide(validCache, PROFILE_HASH, PLUGIN_IDS,
                LuceneArtifactSearchSchema.indexSchemaVersion(), noChange, true, true, true, true);
        IncrementalIndexingPlan notForced = IncrementalIndexingPlan.decide(validCache, PROFILE_HASH, PLUGIN_IDS,
                LuceneArtifactSearchSchema.indexSchemaVersion(), noChange, true, true, true, false);

        assertThat(forced.decision()).isEqualTo(Decision.FULL_REBUILD);
        assertThat(forced.fallbackReason()).isEqualTo("forced_recovery");
        assertThat(notForced.decision()).isEqualTo(Decision.NOOP);
    }

    private Optional<CacheContents> validCache() {
        CacheHeader header = new CacheHeader(FileFactCache.CACHE_SCHEMA_VERSION,
                LuceneArtifactSearchSchema.indexSchemaVersion(), PLUGIN_IDS, PROFILE_HASH);
        // One prior entry for the modified file, owned by a per-file-safe plugin, so changedFileSafeOwned can
        // be true and force=false yields INCREMENTAL.
        FileFactCache.FileFactEntry entry = new FileFactCache.FileFactEntry(
                "sha256:old", List.of(), List.of(), List.of("java-source"), List.of());
        return Optional.of(new CacheContents(header, Map.of("a/B.java", entry), Map.of(), List.of()));
    }

    /** Tiny indirection so the test reads the live index-schema-version constant the plan compares. */
    private static final class LuceneArtifactSearchSchema {
        static String indexSchemaVersion() {
            return io.effective.retrieval.index.lucene.LuceneArtifactSearch.INDEX_SCHEMA_VERSION;
        }
    }
}
