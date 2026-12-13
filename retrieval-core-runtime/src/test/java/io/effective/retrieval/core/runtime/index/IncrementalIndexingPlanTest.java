package io.effective.retrieval.core.runtime.index;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 157 (T018) + Feature 162 (T006/T-missing-1): direct unit coverage of the fallback ROUTER
 * decision logic, MIGRATED to the 162 {@code decide} signature. The trailing two booleans are now
 * {@code anySafePlugin} (is ≥1 active plugin per-file-safe — anything to skip?) and
 * {@code changedFileSafeOwned} (for a single-file MODIFY, is the modified file owned by ≥1 safe
 * plugin?), replacing 157's {@code clusteringEnabled} + {@code allProducersPerFileSafe}.
 *
 * <p>The 157 header-precedence branches (no_cache / cache_schema_mismatch / index_schema_mismatch /
 * plugin_set_changed / profile_input_changed) are UNCHANGED and re-pinned. The four 162 tail branches
 * are covered exhaustively: {@code no_skip_benefit} / {@code unsafe_owned_file_modified} / INCREMENTAL /
 * {@code unsupported_edit_class}, plus feature 448's {@code unchanged_tree_cross_file_producer}. The removed gates (clustering_enabled, non_per_file_safe_producer) no
 * longer exist.
 */
class IncrementalIndexingPlanTest {

    private static final String HASH = "sha256:hash";
    private static final List<String> PLUGINS = List.of("java-source", "tests-junit");
    private static final String SCHEMA = "1";

    private FileFactCache.CacheContents cache(String cacheSchema, String indexSchema,
            List<String> plugins, String profileHash) {
        return new FileFactCache.CacheContents(
                new FileFactCache.CacheHeader(cacheSchema, indexSchema, plugins, profileHash),
                Map.of(), Map.of(), List.of());
    }

    private ChangeDetector.ChangeSet modify(String file) {
        return new ChangeDetector.ChangeSet(Set.of(), Set.of(file), Set.of(), Set.of("other"));
    }

    /** A single-file MODIFY whose changed file IS safe-owned (the happy-path INCREMENTAL case). The
     * single-file-modify branch is independent of {@code allProducersPerFileSafe} (which only gates the
     * NOOP short-circuit), so these helpers pass {@code allProducersPerFileSafe == anySafePlugin}. */
    private IncrementalIndexingPlan decideModify(Optional<FileFactCache.CacheContents> cache,
            boolean anySafePlugin, boolean changedFileSafeOwned) {
        return IncrementalIndexingPlan.decide(cache, HASH, PLUGINS, SCHEMA, modify("b.node"),
                anySafePlugin, anySafePlugin, changedFileSafeOwned);
    }

    // ---- 157 header-precedence branches (unchanged; re-pinned against the 162 signature) ----

    @Test
    void missingCacheFallsBackWithNoCacheReason() {
        IncrementalIndexingPlan plan = decideModify(Optional.empty(), true, true);
        assertThat(plan.fallbackReason()).isEqualTo("no_cache");
    }

    @Test
    void cacheSchemaMismatchFallsBack() {
        IncrementalIndexingPlan plan = decideModify(
                Optional.of(cache("OLD", SCHEMA, PLUGINS, HASH)), true, true);
        assertThat(plan.fallbackReason()).isEqualTo("cache_schema_mismatch");
    }

    @Test
    void indexSchemaMismatchFallsBack() {
        IncrementalIndexingPlan plan = decideModify(
                Optional.of(cache(FileFactCache.CACHE_SCHEMA_VERSION, "99", PLUGINS, HASH)), true, true);
        assertThat(plan.fallbackReason()).isEqualTo("index_schema_mismatch");
    }

    @Test
    void pluginSetChangeWinsOverProfileHashChange() {
        IncrementalIndexingPlan plan = decideModify(
                Optional.of(cache(FileFactCache.CACHE_SCHEMA_VERSION, SCHEMA, List.of("java-source"), "other")),
                true, true);
        assertThat(plan.fallbackReason()).isEqualTo("plugin_set_changed");
    }

    @Test
    void profileInputHashMismatchFallsBackWhenPluginSetMatches() {
        IncrementalIndexingPlan plan = decideModify(
                Optional.of(cache(FileFactCache.CACHE_SCHEMA_VERSION, SCHEMA, PLUGINS, "stale-hash")),
                true, true);
        assertThat(plan.fallbackReason()).isEqualTo("profile_input_changed");
    }

    // ---- 162 tail branches (exhaustive: the four decide outcomes after the header checks) ----

    @Test
    void noSafePluginFallsBackWithNoSkipBenefit() {
        // 162 branch 1: only-unsafe-active — nothing to skip, so the reload machinery is pure overhead.
        IncrementalIndexingPlan plan = decideModify(
                Optional.of(cache(FileFactCache.CACHE_SCHEMA_VERSION, SCHEMA, PLUGINS, HASH)),
                /* anySafePlugin */ false, /* changedFileSafeOwned */ false);
        assertThat(plan.decision()).isEqualTo(IncrementalIndexingPlan.Decision.FULL_REBUILD);
        assertThat(plan.fallbackReason()).isEqualTo("no_skip_benefit");
    }

    @Test
    void noSafePluginFallsBackEvenWhenTheModifiedFileWouldBeSafeOwned() {
        // !anySafePlugin is checked BEFORE the single-file-modify ownership branch (no_skip_benefit wins).
        IncrementalIndexingPlan plan = decideModify(
                Optional.of(cache(FileFactCache.CACHE_SCHEMA_VERSION, SCHEMA, PLUGINS, HASH)),
                /* anySafePlugin */ false, /* changedFileSafeOwned */ true);
        assertThat(plan.fallbackReason()).isEqualTo("no_skip_benefit");
    }

    @Test
    void singleFileModifyOfAnUnsafeOwnedFileFallsBack() {
        // 162 branch 2: a single-file MODIFY whose file is owned ONLY by unsafe plugins.
        IncrementalIndexingPlan plan = decideModify(
                Optional.of(cache(FileFactCache.CACHE_SCHEMA_VERSION, SCHEMA, PLUGINS, HASH)),
                /* anySafePlugin */ true, /* changedFileSafeOwned */ false);
        assertThat(plan.decision()).isEqualTo(IncrementalIndexingPlan.Decision.FULL_REBUILD);
        assertThat(plan.fallbackReason()).isEqualTo("unsafe_owned_file_modified");
    }

    @Test
    void singleFileModifyOfASafeOwnedFileEngagesIncremental() {
        // 162 branch 3: the happy path — ≥1 safe plugin active AND the modified file is safe-owned.
        IncrementalIndexingPlan plan = decideModify(
                Optional.of(cache(FileFactCache.CACHE_SCHEMA_VERSION, SCHEMA, PLUGINS, HASH)),
                /* anySafePlugin */ true, /* changedFileSafeOwned */ true);
        assertThat(plan.decision()).isEqualTo(IncrementalIndexingPlan.Decision.INCREMENTAL);
        assertThat(plan.fallbackReason()).isNull();
        assertThat(plan.changedFileSelector().accepts("b.node")).isTrue();
        assertThat(plan.changedFileSelector().accepts("other")).isFalse();
    }

    @Test
    void noFileChangeWithMatchingCacheIsNoOp() {
        ChangeDetector.ChangeSet noChange = new ChangeDetector.ChangeSet(
                Set.of(), Set.of(), Set.of(), Set.of("a", "b"));
        IncrementalIndexingPlan plan = IncrementalIndexingPlan.decide(
                Optional.of(cache(FileFactCache.CACHE_SCHEMA_VERSION, SCHEMA, PLUGINS, HASH)),
                HASH, PLUGINS, SCHEMA, noChange, /* anySafePlugin */ true,
                /* allProducersPerFileSafe */ true, /* changedFileSafeOwned */ false);
        assertThat(plan.decision()).isEqualTo(IncrementalIndexingPlan.Decision.NOOP);
    }

    @Test
    void noChangeWithAnUnsafeProducerActiveFullyRebuildsNotNoOp() {
        // FR-011: the NOOP short-circuit requires ALL producers per-file-safe. With an unsafe producer
        // active, a no-change run takes the full-rebuild path (157 precedence). Feature 448 (IDX-15): the
        // reason names the unchanged tree, not an "unsupported edit" that never happened.
        ChangeDetector.ChangeSet noChange = new ChangeDetector.ChangeSet(
                Set.of(), Set.of(), Set.of(), Set.of("a", "b"));
        IncrementalIndexingPlan plan = IncrementalIndexingPlan.decide(
                Optional.of(cache(FileFactCache.CACHE_SCHEMA_VERSION, SCHEMA, PLUGINS, HASH)),
                HASH, PLUGINS, SCHEMA, noChange, /* anySafePlugin */ true,
                /* allProducersPerFileSafe */ false, /* changedFileSafeOwned */ false);
        assertThat(plan.decision()).isEqualTo(IncrementalIndexingPlan.Decision.FULL_REBUILD);
        assertThat(plan.fallbackReason()).isEqualTo(UNCHANGED_MIXED);
    }

    // ---- Feature 448 (IDX-15): the unchanged mixed tree has its own reason; precedence unchanged ----

    private static final String UNCHANGED_MIXED = "unchanged_tree_cross_file_producer";

    private IncrementalIndexingPlan decideMixed(ChangeDetector.ChangeSet changes, boolean changedFileSafeOwned) {
        return IncrementalIndexingPlan.decide(
                Optional.of(cache(FileFactCache.CACHE_SCHEMA_VERSION, SCHEMA, PLUGINS, HASH)),
                HASH, PLUGINS, SCHEMA, changes, /* anySafePlugin */ true,
                /* allProducersPerFileSafe */ false, changedFileSafeOwned);
    }

    @Test
    void emptyProjectWithMixedProducersNamesTheUnchangedTree() {
        ChangeDetector.ChangeSet empty = new ChangeDetector.ChangeSet(Set.of(), Set.of(), Set.of(), Set.of());
        assertThat(empty.isNoOp()).isTrue();

        IncrementalIndexingPlan plan = decideMixed(empty, false);

        assertThat(plan.decision()).isEqualTo(IncrementalIndexingPlan.Decision.FULL_REBUILD);
        assertThat(plan.fallbackReason()).isEqualTo(UNCHANGED_MIXED);
    }

    @Test
    void unchangedTreePrecedenceIsPreserved() {
        ChangeDetector.ChangeSet noChange = new ChangeDetector.ChangeSet(
                Set.of(), Set.of(), Set.of(), Set.of("a", "b"));
        Optional<FileFactCache.CacheContents> good =
                Optional.of(cache(FileFactCache.CACHE_SCHEMA_VERSION, SCHEMA, PLUGINS, HASH));

        // Unsafe-only, unchanged: no_skip_benefit still wins.
        assertThat(IncrementalIndexingPlan.decide(good, HASH, PLUGINS, SCHEMA, noChange, false, false, false)
                .fallbackReason()).isEqualTo("no_skip_benefit");
        // All-safe, unchanged: still a NOOP.
        assertThat(IncrementalIndexingPlan.decide(good, HASH, PLUGINS, SCHEMA, noChange, true, true, false)
                .decision()).isEqualTo(IncrementalIndexingPlan.Decision.NOOP);
        // Forced recovery and a profile mismatch still win over the unchanged-tree reason.
        assertThat(IncrementalIndexingPlan.decide(good, HASH, PLUGINS, SCHEMA, noChange, true, false, false, true)
                .fallbackReason()).isEqualTo("forced_recovery");
        assertThat(IncrementalIndexingPlan.decide(good, "sha256:other", PLUGINS, SCHEMA, noChange, true, false,
                false).fallbackReason()).isEqualTo("profile_input_changed");
        // Mixed producers with a real edit keep their HEAD reasons.
        assertThat(decideMixed(new ChangeDetector.ChangeSet(Set.of("n.node"), Set.of(), Set.of(), Set.of("a")),
                true).fallbackReason()).isEqualTo("unsupported_edit_class");
        assertThat(decideMixed(new ChangeDetector.ChangeSet(Set.of(), Set.of(), Set.of("a"), Set.of("b")),
                true).fallbackReason()).isEqualTo("unsupported_edit_class");
        assertThat(decideMixed(new ChangeDetector.ChangeSet(Set.of(), Set.of("a", "b"), Set.of(), Set.of()),
                true).fallbackReason()).isEqualTo("unsupported_edit_class");
        assertThat(decideMixed(modify("x.agg"), false).fallbackReason()).isEqualTo("unsafe_owned_file_modified");
        assertThat(decideMixed(modify("b.node"), true).decision())
                .isEqualTo(IncrementalIndexingPlan.Decision.INCREMENTAL);
    }

    @Test
    void addOrDeleteIsUnsupportedEditClass() {
        // 162 branch 4: a multi-file / add / delete edit class (not a single-file MODIFY) → 157 fallback.
        ChangeDetector.ChangeSet added = new ChangeDetector.ChangeSet(
                Set.of("new.node"), Set.of(), Set.of(), Set.of("a"));
        IncrementalIndexingPlan plan = IncrementalIndexingPlan.decide(
                Optional.of(cache(FileFactCache.CACHE_SCHEMA_VERSION, SCHEMA, PLUGINS, HASH)),
                HASH, PLUGINS, SCHEMA, added, /* anySafePlugin */ true,
                /* allProducersPerFileSafe */ true, /* changedFileSafeOwned */ true);
        assertThat(plan.fallbackReason()).isEqualTo("unsupported_edit_class");
    }
}
