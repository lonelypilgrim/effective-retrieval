package io.effective.retrieval.core.runtime.linkcensus;

import io.effective.retrieval.core.api.model.LinkTypeTier;

import java.util.List;
import java.util.Set;

/**
 * Feature 371 — one row of the edge-utilization census: a link type, what was produced of it, and which
 * automatic operations will follow it.
 *
 * @param linkType        the edge type name
 * @param sources         where this type was OBSERVED — the census spans four sources and a row names the
 *                        ones it appeared in, so {@code producerInactive} is derived rather than asserted
 * @param producedCount   producer-emitted count at {@code generationId}, BEFORE dedup and prune; {@code -1}
 *                        when the bound generation's manifest does not mention the type at all, which is
 *                        NOT the same as zero
 * @param survivingCount  distinct edges surviving into the snapshot, or {@code -1} when
 *                        {@code survivingState} says the number was not obtained
 * @param survivingState  why {@code survivingCount} is what it is — see {@link SurvivingState}
 * @param tier            the plugin-declared semantic tier, or {@code null} when nothing declared one
 * @param declaringPlugin which plugin's declaration is in force, or {@code null}
 * @param followedBy      the scope consumers that follow this type under the control state the census ran
 *                        at — the EMPTY SET is meaningful and is never elided
 *
 * <p><b>Two time bases, and the row does not hide it.</b> {@code producedCount} and
 * {@code survivingCount} are generation-bound; {@code tier}, {@code declaringPlugin} and
 * {@code followedBy} are LIVE at census time. The report header states this, because a per-row
 * "not declared at this generation" state has no producer — nothing in the manifest records what was
 * declared when it was written, and inventing a manifest stamp for it would make an observe-only census
 * write durable state.
 */
public record LinkTypeUtilizationRow(
        String linkType,
        Set<Source> sources,
        int producedCount,
        int survivingCount,
        SurvivingState survivingState,
        LinkTypeTier tier,
        String declaringPlugin,
        List<String> followedBy) {

    /** Where a link type was observed. A row carries every source it appeared in. */
    public enum Source {
        /** Declared by a loaded plugin's descriptor (the live {@code EdgeTypeRegistry}). */
        REGISTRY,
        /** Present as a key of the bound generation's {@code IndexingManifest.linkTypeCounts}. */
        MANIFEST,
        /** Declared by a plugin present in the build but INACTIVE in the resolved profile. */
        INACTIVE_PLUGIN,
        /** Observed on an edge in the snapshot with no declaration behind it. */
        SNAPSHOT_ONLY
    }

    /** Why a surviving count is, or is not, a number. */
    public enum SurvivingState {
        /** A real count. */
        COUNTED,
        /** The bounded whole-graph aggregation hit its budget; the number would be a floor, not a total. */
        TRUNCATED,
        /** {@code lexical.*}, which the unrestricted aggregation deliberately excludes. */
        EXCLUDED_BY_RULE,
        /** No snapshot was available to count against. */
        NOT_COUNTED
    }

    /** Declared somewhere but produced zero edges on this corpus. */
    public boolean declaredButUnproduced() {
        return tier != null && producedCount == 0;
    }

    /** Produced but entirely pruned before the snapshot — the state a single count cannot express. */
    public boolean producedButNotSurviving() {
        return producedCount > 0 && survivingState == SurvivingState.COUNTED && survivingCount == 0;
    }

    /** Owned by a plugin that is present in the build but switched off for this project. */
    public boolean producerInactive() {
        return sources.contains(Source.INACTIVE_PLUGIN) && !sources.contains(Source.REGISTRY);
    }

    /**
     * Observed on an edge that no plugin claims AT ALL.
     *
     * <p>Deliberately excludes {@link #producerInactive()}. An inactive plugin's type carries no live
     * tier — the plugin is not loaded, so the projection cannot see it — which made these two states
     * collapse in the first draft: both looked like "no declaration". They are different facts with
     * different remedies (switch the plugin on, versus find out who is minting this edge), and FR-018
     * requires them to be distinguishable. A test caught the collapse.
     */
    public boolean undeclared() {
        return tier == null
                && !sources.contains(Source.REGISTRY)
                && !sources.contains(Source.INACTIVE_PLUGIN);
    }

    /** The headline population: extracted, and reachable by no automatic expansion. */
    public boolean orphaned() {
        return followedBy.isEmpty();
    }
}
