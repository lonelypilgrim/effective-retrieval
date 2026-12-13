package io.effective.retrieval.core.runtime.linkcensus;

import java.util.List;

/**
 * Feature 371 — the census result.
 *
 * @param schema              versioned id; a field's REDEFINITION requires a bump, so a reader diffing two
 *                            censuses cannot mistake a redefinition for a measurement
 * @param generationId        the generation the produced/surviving counts were read at
 * @param semanticGroupExpand the control state the consumed column was computed under
 * @param rows                one row per link type, sorted by name
 */
public record LinkTypeUtilizationReport(
        String schema,
        String generationId,
        boolean semanticGroupExpand,
        boolean snapshotRead,
        boolean inactivePluginsResolved,
        List<LinkTypeUtilizationRow> rows) {

    public LinkTypeUtilizationReport {
        rows = List.copyOf(rows);
    }

    /**
     * Whether {@link #producedButNotSurvivingCount()} was MEASURED, as opposed to structurally zero.
     *
     * <p>Without snapshot counts every row is {@code NOT_COUNTED}, so the predicate can never be true
     * and the count is {@code 0} for a reason that has nothing to do with the corpus. Publishing that
     * {@code 0} unqualified would be an assertion of absence — "no link type is fully pruned" — which
     * this census is explicitly forbidden from making (feature 321's register-wide finding), and which
     * this feature's own evidence contradicts: 110,010 → 74,798 producer-emitted to surviving on
     * openmrs-core.
     */
    public boolean producedButNotSurvivingMeasured() {
        return snapshotRead;
    }

    /**
     * Whether {@link #producerInactiveCount()} was MEASURED.
     *
     * <p>Without the inactive-plugin set the {@code INACTIVE_PLUGIN} source is unreachable, so FR-018's
     * whole state is unobservable and the count is structurally zero.
     */
    public boolean producerInactiveMeasured() {
        return inactivePluginsResolved;
    }

    /**
     * The headline: link types no automatic expansion follows.
     *
     * <p>Published <b>with</b> {@link #rows} size as its population, and with
     * {@link #semanticGroupExpand} as its posture — an ON reading and an OFF reading are different
     * numbers about different configurations, and a bare count would conflate them.
     */
    public long orphanCount() {
        return rows.stream().filter(LinkTypeUtilizationRow::orphaned).count();
    }

    /** Orphans excluding {@code lexical.*}, which a shipped rule excludes on purpose. */
    public long unintentionalOrphanCount() {
        return rows.stream()
                .filter(LinkTypeUtilizationRow::orphaned)
                .filter(r -> !r.linkType().startsWith("lexical."))
                .count();
    }

    /** Types produced at scale but entirely pruned before the snapshot. */
    public long producedButNotSurvivingCount() {
        return rows.stream().filter(LinkTypeUtilizationRow::producedButNotSurviving).count();
    }

    /** Types observed on an edge that no loaded plugin declares. */
    public long undeclaredCount() {
        return rows.stream().filter(LinkTypeUtilizationRow::undeclared).count();
    }

    /** Types whose owning plugin is present in the build but inactive for this project. */
    public long producerInactiveCount() {
        return rows.stream().filter(LinkTypeUtilizationRow::producerInactive).count();
    }

    /** Types carrying a plugin-declared tier — the population criterion SC-001 grades. */
    public long declaredTierCount() {
        return rows.stream().filter(r -> r.tier() != null).count();
    }
}
