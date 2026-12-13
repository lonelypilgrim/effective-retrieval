package io.effective.retrieval.core.runtime.index;

import io.effective.retrieval.core.api.plugin.sdk.FileSelector;
import java.util.List;

/**
 * Feature 157 (FR-003/FR-010/FR-012/FR-020, D10) + Feature 162 (FR-009/FR-010, D2/D3): the incremental
 * re-index decision (the "fallback router"). Given a loaded fact cache, the current profile-input hash,
 * the active plugin-id set, the detected {@link ChangeDetector.ChangeSet}, and the two
 * per-plugin-partial signals ({@code anySafePlugin}, {@code changedFileSafeOwned}), it decides between:
 *
 * <ul>
 *   <li>{@link Decision#NOOP} — no file change AND unchanged profile-input hash AND every active producer
 *       per-file-safe (FR-020/D11, 157 FR-011);</li>
 *   <li>{@link Decision#INCREMENTAL} — a single-file MODIFY of a file owned by ≥1 per-file-safe plugin,
 *       with ≥1 active per-file-safe plugin whose re-extraction can be skipped (162 FR-009);</li>
 *   <li>{@link Decision#FULL_REBUILD} — every other case, each with a NAMED reason (FR-010).</li>
 * </ul>
 *
 * <p>Feature 162 (D2/D3) rewrote the tail of {@code decide}: the {@code clustering_enabled} gate is
 * REMOVED (clustering runs unconditionally on both paths over the freshly-built snapshot and its
 * {@code previousSnapshot} input feeds only lineage, so membership is provably unaffected — option c),
 * and the all-or-nothing {@code allMatch(PER_FILE_SAFE)} gate is replaced with the per-plugin-partial
 * branch: {@code !anySafePlugin} → {@code no_skip_benefit}; a single-file MODIFY of a file owned ONLY
 * by unsafe plugins → {@code unsafe_owned_file_modified}; else INCREMENTAL; else
 * {@code unsupported_edit_class}. Feature 448 (IDX-15) adds, directly after the NOOP check, an unchanged
 * tree with a cross-file producer active → {@code unchanged_tree_cross_file_producer} (still a full
 * rebuild; it previously fell through to {@code unsupported_edit_class} although nothing was edited).
 *
 * <p>Correctness over speed: any condition that could yield a stale/partial incremental result routes
 * to a FULL rebuild. The decision is computed BEFORE extraction so the changed-file selector can gate
 * artifact extraction (D3) only on the incremental path.
 */
public final class IncrementalIndexingPlan {

    public enum Decision { NOOP, INCREMENTAL, FULL_REBUILD }

    private final Decision decision;
    private final String fallbackReason;
    private final ChangeDetector.ChangeSet changeSet;
    private final FileSelector changedFileSelector;

    private IncrementalIndexingPlan(Decision decision, String fallbackReason,
            ChangeDetector.ChangeSet changeSet, FileSelector changedFileSelector) {
        this.decision = decision;
        this.fallbackReason = fallbackReason;
        this.changeSet = changeSet;
        this.changedFileSelector = changedFileSelector;
    }

    public Decision decision() {
        return decision;
    }

    /** The stable reason code for a FULL_REBUILD decision (null otherwise). */
    public String fallbackReason() {
        return fallbackReason;
    }

    public ChangeDetector.ChangeSet changeSet() {
        return changeSet;
    }

    /** The changed-file selector for the INCREMENTAL path (accepts exactly added∪modified). */
    public FileSelector changedFileSelector() {
        return changedFileSelector;
    }

    static IncrementalIndexingPlan fullRebuild(String reason, ChangeDetector.ChangeSet changeSet) {
        return new IncrementalIndexingPlan(Decision.FULL_REBUILD, reason, changeSet, null);
    }

    /**
     * Non-forced overload (the pre-174 call shape) — delegates with {@code force=false}. Kept so existing
     * call sites and tests that do not thread a recovery force flag compile unchanged.
     */
    public static IncrementalIndexingPlan decide(
            java.util.Optional<FileFactCache.CacheContents> cache,
            String currentProfileInputHash,
            List<String> currentPluginIds,
            String currentIndexSchemaVersion,
            ChangeDetector.ChangeSet changeSet,
            boolean anySafePlugin,
            boolean allProducersPerFileSafe,
            boolean changedFileSafeOwned) {
        return decide(cache, currentProfileInputHash, currentPluginIds, currentIndexSchemaVersion, changeSet,
                anySafePlugin, allProducersPerFileSafe, changedFileSafeOwned, false);
    }

    /**
     * Decides the path. {@code cache} is the loaded cache (null/empty Optional if absent or corrupt —
     * the caller signals the reason). {@code currentProfileInputHash} and {@code currentPluginIds} are
     * this run's values to compare against the cached header. {@code force} (Feature 174 C1) short-circuits
     * to a forced full rebuild BEFORE any cache-header check.
     */
    public static IncrementalIndexingPlan decide(
            java.util.Optional<FileFactCache.CacheContents> cache,
            String currentProfileInputHash,
            List<String> currentPluginIds,
            String currentIndexSchemaVersion,
            ChangeDetector.ChangeSet changeSet,
            boolean anySafePlugin,
            boolean allProducersPerFileSafe,
            boolean changedFileSafeOwned,
            boolean force) {
        // Feature 174 (C1/FR-006/SC-003): a FORCED recovery re-index (after an INCOMPATIBLE verdict) MUST
        // take the full-rebuild branch BEFORE any cache-header check, so re-extraction is never skipped even
        // when the incompatibility is in a dimension the cache header does NOT track (the Lucene major/minor
        // dimension — the header only tracks CACHE_SCHEMA_VERSION + indexSchemaVersion). Without this, a
        // forced recovery over a Lucene-only incompatibility would take INCREMENTAL/NOOP and reproduce stale
        // facts. The forced full rebuild discards the fact cache and rebuilds the cluster snapshot from
        // source.
        if (force) {
            return fullRebuild("forced_recovery", changeSet);
        }
        // Feature 162 (D3, option c): the clustering_enabled gate is REMOVED. Clustering already runs
        // unconditionally over the freshly-built snapshot on BOTH paths, and previousSnapshot feeds only
        // lineage (membership/ids are provably independent), so the incremental cluster snapshot's
        // membership equals a full rebuild's — clustering-on no longer forces a full rebuild.
        if (cache.isEmpty()) {
            // Absent OR corrupt cache (load() returns empty for both) → establish a fresh cache via a
            // full rebuild. A post-094 bundle import lands here too (no matching cache).
            return fullRebuild("no_cache", changeSet);
        }
        FileFactCache.CacheHeader header = cache.get().header();
        if (header == null) {
            return fullRebuild("corrupt_cache", changeSet);
        }
        if (!FileFactCache.CACHE_SCHEMA_VERSION.equals(header.cacheSchemaVersion())) {
            return fullRebuild("cache_schema_mismatch", changeSet);
        }
        if (!java.util.Objects.equals(currentIndexSchemaVersion, header.indexSchemaVersion())) {
            return fullRebuild("index_schema_mismatch", changeSet);
        }
        // Check the plugin set BEFORE the profile-input hash so the MORE-SPECIFIC named reason wins (the
        // active plugin-id set is also folded into the hash per FR-009, so a plugin-set change would
        // otherwise surface as the generic profile_input_changed).
        if (!normalized(currentPluginIds).equals(normalized(header.activePluginIds()))) {
            return fullRebuild("plugin_set_changed", changeSet);
        }
        if (!java.util.Objects.equals(currentProfileInputHash, header.profileInputHash())) {
            return fullRebuild("profile_input_changed", changeSet);
        }
        // Feature 162 (D2): per-plugin-partial branch (replaces the 157 all-or-nothing
        // allMatch(PER_FILE_SAFE) gate). Core never names a plugin id — anySafePlugin and
        // changedFileSafeOwned are derived generically by the coordinator from the plugins' declared
        // PER_FILE_SAFE capability + the prior cache entry's producers.
        //
        // No per-file-safe plugin is active → there is NOTHING to skip on the incremental path; the
        // reload machinery would be pure overhead for zero gain (the only-unsafe edge case). Checked
        // BEFORE the no-op contract so an only-unsafe project always takes the full-rebuild path (mirrors
        // 157's non_per_file_safe_producer precedence — a no-skip-benefit project never short-circuits).
        if (!anySafePlugin) {
            return fullRebuild("no_skip_benefit", changeSet);
        }
        // The no-op contract (FR-020/FR-011): an unchanged tree with a matching profile-input hash is a
        // FRESH no-op — but ONLY when EVERY active producer is per-file-safe (the 157 NOOP precedence,
        // preserved byte-for-byte). When an intrinsically-cross-file producer (maven/liquibase/spring-*)
        // is active, a no-change run still takes the full-rebuild path (157 behavior) rather than trust a
        // NOOP short-circuit — conservative, and it keeps the served index a true rebuild for those
        // producers. (162's incremental fast path is the single-file-MODIFY branch below, not the NOOP.)
        if (allProducersPerFileSafe && changeSet.isNoOp()) {
            return new IncrementalIndexingPlan(Decision.NOOP, null, changeSet, null);
        }
        // Feature 448 (IDX-15): nothing changed, but a cross-file producer is active, so the 157 FR-011
        // conservative full rebuild still runs. Name THAT, not unsupported_edit_class (there was no edit).
        if (changeSet.isNoOp()) {
            return fullRebuild("unchanged_tree_cross_file_producer", changeSet);
        }
        // v1 fast path: a single-file MODIFY (incl. in-file id churn via deleteById eviction). Any
        // add/delete/rename (rename = delete+add) falls back (broad incremental edits are 096).
        if (changeSet.isSingleFileModify()) {
            // The modified file must be owned by ≥1 per-file-safe plugin (prior cache entry's
            // producerPluginIds ∩ safeProducers; absent entry → false → fallback). A file owned ONLY by
            // unsafe plugins has no safe re-extraction to skip AND its unsafe producers re-extract fully
            // anyway, so there is no incremental benefit and a partial reload could be stale.
            if (!changedFileSafeOwned) {
                return fullRebuild("unsafe_owned_file_modified", changeSet);
            }
            FileSelector selector = ChangeDetector.changedFileSelector(changeSet.changedFiles());
            return new IncrementalIndexingPlan(Decision.INCREMENTAL, null, changeSet, selector);
        }
        return fullRebuild("unsupported_edit_class", changeSet);
    }

    private static java.util.Set<String> normalized(List<String> ids) {
        return ids == null ? java.util.Set.of() : new java.util.TreeSet<>(ids);
    }
}
