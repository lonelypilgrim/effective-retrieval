package io.effective.retrieval.core.runtime.index;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Feature 337 (FR-004/FR-005) — refuses to publish a generation that lost artifacts the run cannot
 * account for.
 *
 * <h2>Why this exists</h2>
 *
 * Features 332 and 333 each closed a MECHANISM by which a re-index silently destroyed facts — an
 * incremental run that discarded every {@code calls} edge, and a throwing link extractor that deleted
 * every cached link its producer owned. Neither added anything that refuses the RESULT. So the next
 * unknown mechanism produces the same outcome: a generation is published, the fact cache is rebuilt
 * from the lossy emission, and the loss becomes permanent. {@code alfresco-community-repo} sat at
 * 119,176 links with zero {@code calls} for a day, and a feature's baselines were captured against it.
 *
 * <p>This guard is mechanism-agnostic. It does not care WHY nodes vanished; it asks only whether the
 * run can attribute the loss to something it actually did.
 *
 * <h2>Where it runs, and why that is the only correct place</h2>
 *
 * Immediately BEFORE {@code commitToLucene} in {@code IndexingCoordinator.doIndex}. Feature 174
 * deliberately writes the manifest LAST — after the Lucene commit, the snapshot save, and
 * {@code persistRunState} — so that a current fingerprint never sits over a half-written index. A
 * refusal at the manifest-write site would therefore be far too late: the served Lucene directory and
 * graph snapshot would already be the new generation, and the fact cache would already have been
 * rebuilt from the lossy emission (332's permanence mechanism). At the pre-commit point nothing durable
 * has been written yet, and both {@code artifacts} and {@code links} are already in hand.
 *
 * <h2>What it cannot see</h2>
 *
 * <strong>Node loss only.</strong> The 332 wipe destroyed every {@code calls} edge at an
 * {@code artifactCount} delta of ZERO, so this guard would have passed it. That is not an oversight
 * being papered over — it is why the feature also ships the serve-time implausibility verdict
 * ({@link StructuralPlausibilityRegistry}), which is the net for exactly that shape. Extending this
 * guard to link types would require per-type attribution the run does not hold.
 */
// Deliberately not final: ShrinkGuardNonInvocationTest subclasses this to count invocations, which is
// the only oracle that can distinguish "not invoked" from "invoked and found nothing" on the excluded
// paths (where the loss is zero either way).
public class GenerationShrinkGuard {

    /**
     * Assess whether this run's node loss is accounted for.
     *
     * @param prior the previous on-disk manifest, or {@code null} on a first publish
     * @param currentArtifactCount the artifact count this run is about to publish
     * @param changeSet this run's added / modified / deleted paths
     * @param cachedEntries the fact cache loaded at run start, keyed by project-root-relative path
     * @param currentPluginStatuses the per-plugin outcomes of this run
     * @param force whether the caller passed {@code --force}
     */
    public ShrinkAssessment assess(IndexingManifest prior, int currentArtifactCount,
            ChangeDetector.ChangeSet changeSet,
            Map<String, FileFactCache.FileFactEntry> cachedEntries,
            List<PluginStatus> currentPluginStatuses,
            boolean force,
            boolean profileInputsChanged) {
        return assess(prior, currentArtifactCount, changeSet, cachedEntries, currentPluginStatuses,
                force, profileInputsChanged, Set.of());
    }

    ShrinkAssessment assess(IndexingManifest prior, int currentArtifactCount,
            ChangeDetector.ChangeSet changeSet, Map<String, FileFactCache.FileFactEntry> cachedEntries,
            List<PluginStatus> currentPluginStatuses, boolean force, boolean profileInputsChanged,
            Set<String> verifiedWithdrawals) {
        // FR-005 case 2: no prior generation, so there is nothing to have lost.
        if (prior == null) {
            return ShrinkAssessment.accounted(0, 0);
        }

        // FR-005 case 2a — the profile changed, so loss is EXPECTED and unattributable by file.
        //
        // Found by the full suite, not by design: narrowing a profile's include/exclude selector
        // legitimately drops artifacts from files that still exist on disk and are byte-identical.
        // They appear in NEITHER `modified` NOR `deleted` — the change set tracks file content, not
        // scope — so the ceiling is 0 and every such re-index would be refused. That is a false
        // refusal on a completely ordinary operation (IndexingCoordinatorProfileLoadTest's
        // broad-to-narrow case caught it), and a guard that blocks legitimate work gets disabled,
        // which is worse than not having it.
        //
        // The cost is a real, stated hole: a wipe that coincides with a profile edit is not caught.
        // That is the correct trade — the operator explicitly changed what gets indexed, so a changed
        // artifact count is the point of the operation rather than a signal of loss.
        if (profileInputsChanged) {
            return ShrinkAssessment.accounted(
                    Math.max(0, prior.artifactCount() - currentArtifactCount), 0);
        }

        int loss = Math.max(0, prior.artifactCount() - currentArtifactCount);
        // FR-005 case 1: no node loss. Link-type disappearance is the implausibility verdict's job.
        if (loss == 0) {
            return ShrinkAssessment.accounted(0, 0);
        }

        // FR-005 case 4 — evaluated BEFORE the ceiling, and that ordering is the requirement.
        // A plugin that contributed nodes to the prior generation and FAILED (or vanished) this run is
        // the single most likely explanation for a loss, and it is never a legitimate one. Checking the
        // ceiling first would let a large change set launder a failed extractor: on a full rebuild the
        // change set is the whole tree, so the ceiling covers essentially any loss.
        List<String> failedPriorContributors =
                failedPriorContributors(prior.pluginStatuses(), currentPluginStatuses);
        if (!failedPriorContributors.isEmpty()) {
            return new ShrinkAssessment(loss, 0, loss, failedPriorContributors, !force);
        }

        // FR-005 case 5: the accounted ceiling is the number of artifacts the modified and deleted paths
        // held in the PRIOR generation. Those files were re-extracted or removed, so their facts
        // legitimately went away. `added` is excluded: an added path had no prior artifacts, so it can
        // explain growth but never loss.
        Integer ceiling = accountedCeiling(changeSet, cachedEntries, verifiedWithdrawals);

        // FR-005 case 6: the run does not hold per-path prior counts, so it cannot attribute anything.
        // Silence is not permission — an unattributable loss is by definition unaccounted.
        if (ceiling == null) {
            return new ShrinkAssessment(loss, 0, loss, List.of(), !force);
        }

        int unaccounted = Math.max(0, loss - ceiling);
        // FR-005 case 3: force still computes the assessment (so the override can be reported with real
        // numbers) but never refuses.
        return new ShrinkAssessment(loss, ceiling, unaccounted, List.of(), unaccounted > 0 && !force);
    }

    /**
     * Plugins that contributed artifacts to the PRIOR generation and are not reporting success now.
     *
     * <p>A plugin absent from this run's statuses counts as failed: it produced nothing and did not
     * report completion, which is indistinguishable from failure for attribution purposes.
     *
     * <p>{@code PluginRunStatus.PARTIAL} is deliberately NOT treated as failure — a partial run is a
     * legitimate outcome whose loss the ceiling can still account for. Treating it as FAILED would
     * false-refuse legitimate runs; skipping the ceiling for it would false-green a real loss. It falls
     * through to case 5 exactly as COMPLETED does.
     */
    private List<String> failedPriorContributors(List<PluginStatus> prior, List<PluginStatus> current) {
        Map<String, PluginRunStatus> currentById = new java.util.LinkedHashMap<>();
        for (PluginStatus status : current == null ? List.<PluginStatus>of() : current) {
            currentById.put(status.pluginId(), status.runStatus());
        }
        List<String> failed = new ArrayList<>();
        for (PluginStatus priorStatus : prior == null ? List.<PluginStatus>of() : prior) {
            if (priorStatus.artifactCount() <= 0) {
                // Contributed nothing before, so it cannot explain a loss it never produced.
                continue;
            }
            PluginRunStatus now = currentById.get(priorStatus.pluginId());
            if (now == null || now == PluginRunStatus.FAILED) {
                failed.add(priorStatus.pluginId());
            }
        }
        return List.copyOf(failed);
    }

    /**
     * Σ over {@code modified ∪ deleted} of that path's prior artifact count, or {@code null} when the
     * run holds no per-path counts at all and the change set is non-empty — the "cannot attribute"
     * case.
     */
    private Integer accountedCeiling(ChangeDetector.ChangeSet changeSet,
            Map<String, FileFactCache.FileFactEntry> cachedEntries, Set<String> verifiedWithdrawals) {
        if (changeSet == null) {
            return null;
        }
        Set<String> reExtracted = new java.util.TreeSet<>(changeSet.modified());
        reExtracted.addAll(changeSet.deleted());
        if (reExtracted.isEmpty()) {
            return verifiedWithdrawals.size();
        }
        if (cachedEntries == null || cachedEntries.isEmpty()) {
            // Paths changed but the run has no record of what they used to hold. Unattributable.
            return null;
        }
        int ceiling = 0;
        Set<String> notYetCounted = new java.util.HashSet<>(verifiedWithdrawals);
        for (String path : reExtracted) {
            FileFactCache.FileFactEntry entry = cachedEntries.get(path);
            if (entry != null) {
                ceiling += entry.artifactIds().size();
                notYetCounted.removeAll(entry.artifactIds());
            }
        }
        return ceiling + notYetCounted.size();
    }

    /**
     * The outcome of the assessment.
     *
     * @param loss artifacts lost relative to the prior generation
     * @param accountedCeiling how many of them the change set can explain
     * @param unaccounted the remainder nothing explains
     * @param failedPriorContributors prior contributors that failed or vanished this run
     * @param refuse whether the publish must be refused (false under {@code --force})
     */
    public record ShrinkAssessment(int loss, int accountedCeiling, int unaccounted,
            List<String> failedPriorContributors, boolean refuse) {

        public ShrinkAssessment {
            failedPriorContributors = List.copyOf(
                    failedPriorContributors == null ? List.of() : failedPriorContributors);
        }

        static ShrinkAssessment accounted(int loss, int ceiling) {
            return new ShrinkAssessment(loss, ceiling, 0, List.of(), false);
        }

        /**
         * True when the guard WOULD have refused but {@code --force} was passed. This is the only
         * condition under which the override banner is emitted: a forced run with no unaccounted loss
         * says nothing, because a banner that always fires teaches agents to ignore it.
         */
        public boolean overridden() {
            return unaccounted > 0 && !refuse;
        }
    }
}
