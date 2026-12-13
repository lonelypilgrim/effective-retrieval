package io.effective.retrieval.core.runtime.index;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.runtime.index.GenerationShrinkGuard.ShrinkAssessment;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * Feature 337 (T026, FR-005) — the node-loss accounting matrix.
 *
 * <p>Pure unit cells over the assessment. The durable-state identity oracle (SC-002/SC-003/SC-011)
 * deliberately lives in a separate coordinator-level test: "the prior generation is still on disk" is a
 * claim about files, and asserting it against a {@link ShrinkAssessment} would prove only that the
 * arithmetic said "refuse", not that anything actually refrained from writing.
 */
class GenerationShrinkGuardTest {

    private static final GenerationShrinkGuard GUARD = new GenerationShrinkGuard();

    private static IndexingManifest prior(int artifactCount, List<PluginStatus> statuses) {
        return new IndexingManifest("gen-prior", artifactCount, Map.of(), statuses, List.of(), List.of(),
                "2026-08-14T00:00:00Z", Map.of(), Map.of(), 0, Map.of(), List.of(), 0L);
    }

    private static PluginStatus plugin(String id, PluginRunStatus status, int artifactCount) {
        return new PluginStatus(id, "1.0.0", status, artifactCount, 0, List.of());
    }

    private static ChangeDetector.ChangeSet changed(Set<String> modified, Set<String> deleted) {
        return new ChangeDetector.ChangeSet(Set.of(), modified, deleted, Set.of());
    }

    private static Map<String, FileFactCache.FileFactEntry> cache(Map<String, Integer> countsByPath) {
        java.util.LinkedHashMap<String, FileFactCache.FileFactEntry> entries = new java.util.LinkedHashMap<>();
        countsByPath.forEach((path, count) -> {
            List<String> ids = new java.util.ArrayList<>();
            for (int i = 0; i < count; i++) {
                ids.add(path + "#a" + i);
            }
            entries.put(path, new FileFactCache.FileFactEntry("hash", List.of(), List.of(), List.of(), ids));
        });
        return entries;
    }

    @Test
    void countsAWithdrawnDerivedArtifactOnlyOnce() {
        IndexingManifest prior = prior(10, List.of());
        ChangeDetector.ChangeSet changes = changed(Set.of("changed.java"), Set.of());
        Map<String, FileFactCache.FileFactEntry> cached = cache(Map.of("changed.java", 1, "unchanged.java", 9));

        ShrinkAssessment valid = GUARD.assess(prior, 8, changes, cached, List.of(), false, false,
                Set.of("changed.java#a0", "unchanged.java#a0"));
        ShrinkAssessment unrelatedLoss = GUARD.assess(prior, 7, changes, cached, List.of(), false, false,
                Set.of("changed.java#a0", "unchanged.java#a0"));

        assertThat(valid.refuse()).isFalse();
        assertThat(valid.accountedCeiling()).isEqualTo(2);
        assertThat(unrelatedLoss.refuse()).isTrue();
        assertThat(unrelatedLoss.unaccounted()).isEqualTo(1);
    }

    @Test
    void noPriorManifestNeverRefuses() {
        // US1 AS4: a first publish has nothing to have lost.
        ShrinkAssessment assessment = GUARD.assess(null, 0, changed(Set.of(), Set.of()), Map.of(),
                List.of(), false, false);

        assertThat(assessment.refuse()).isFalse();
        assertThat(assessment.loss()).isZero();
    }

    @Test
    void noNodeLossNeverRefuses() {
        // FR-005 case 1. Note this is also the cell that documents the guard's blind spot: the 332 wipe
        // destroyed every calls edge at an artifactCount delta of ZERO and would land here. The
        // implausibility verdict is the net for that shape, not this guard.
        ShrinkAssessment assessment = GUARD.assess(prior(5000, List.of()), 5000,
                changed(Set.of("a.java"), Set.of()), cache(Map.of("a.java", 3)), List.of(), false, false);

        assertThat(assessment.refuse()).isFalse();
        assertThat(assessment.loss()).isZero();
    }

    @Test
    void lossCoveredByTheChangeSetCeilingIsAccounted() {
        // US1 AS2: 40 artifacts vanished, and the modified/deleted files held 50 in the prior
        // generation. Every lost node is explained by work this run actually did.
        ShrinkAssessment assessment = GUARD.assess(
                prior(1000, List.of(plugin("java", PluginRunStatus.COMPLETED, 900))), 960,
                changed(Set.of("a.java"), Set.of("b.java")),
                cache(Map.of("a.java", 20, "b.java", 30)),
                List.of(plugin("java", PluginRunStatus.COMPLETED, 860)), false, false);

        assertThat(assessment.loss()).isEqualTo(40);
        assertThat(assessment.accountedCeiling()).isEqualTo(50);
        assertThat(assessment.unaccounted()).isZero();
        assertThat(assessment.refuse()).isFalse();
    }

    @Test
    void lossBeyondTheCeilingIsRefused() {
        // The core cell: 200 artifacts vanished but the changed files only ever held 50.
        ShrinkAssessment assessment = GUARD.assess(
                prior(1000, List.of(plugin("java", PluginRunStatus.COMPLETED, 900))), 800,
                changed(Set.of("a.java"), Set.of("b.java")),
                cache(Map.of("a.java", 20, "b.java", 30)),
                List.of(plugin("java", PluginRunStatus.COMPLETED, 700)), false, false);

        assertThat(assessment.loss()).isEqualTo(200);
        assertThat(assessment.accountedCeiling()).isEqualTo(50);
        assertThat(assessment.unaccounted()).isEqualTo(150);
        assertThat(assessment.refuse()).isTrue();
    }

    @Test
    void aFailedPriorContributorRefusesEvenWhenTheCeilingWouldCoverTheLoss() {
        // SC-010 — the PRECEDENCE cell, and the reason the FAILED test runs before the ceiling. On a
        // full rebuild the change set is the whole tree, so the ceiling covers essentially any loss; if
        // the ceiling were checked first, a failed extractor could always be laundered by a big enough
        // change set. Here the ceiling (500) exceeds the loss (100) and it STILL refuses.
        ShrinkAssessment assessment = GUARD.assess(
                prior(1000, List.of(plugin("java", PluginRunStatus.COMPLETED, 900))), 900,
                changed(Set.of("a.java"), Set.of()),
                cache(Map.of("a.java", 500)),
                List.of(plugin("java", PluginRunStatus.FAILED, 0)), false, false);

        assertThat(assessment.loss()).isEqualTo(100);
        assertThat(assessment.unaccounted()).isEqualTo(100);
        assertThat(assessment.refuse()).isTrue();
        assertThat(assessment.failedPriorContributors()).containsExactly("java");
    }

    @Test
    void aPluginMissingFromThisRunCountsAsFailed() {
        // It produced nothing and did not report completion — indistinguishable from failure for
        // attribution. A silently absent plugin is exactly how a whole extractor's facts disappear.
        ShrinkAssessment assessment = GUARD.assess(
                prior(1000, List.of(plugin("java", PluginRunStatus.COMPLETED, 900))), 900,
                changed(Set.of("a.java"), Set.of()), cache(Map.of("a.java", 500)),
                List.of(), false, false);

        assertThat(assessment.refuse()).isTrue();
        assertThat(assessment.failedPriorContributors()).containsExactly("java");
    }

    @Test
    void aFailedNonContributorDoesNotByItselfRefuse() {
        // US1 AS6 / FR-005.4. A plugin that contributed NOTHING to the prior generation cannot explain
        // a node loss it never produced. Refusing on it would make every unrelated extractor failure
        // block indexing.
        ShrinkAssessment assessment = GUARD.assess(
                prior(1000, List.of(plugin("java", PluginRunStatus.COMPLETED, 1000),
                        plugin("idle", PluginRunStatus.COMPLETED, 0))), 990,
                changed(Set.of("a.java"), Set.of()), cache(Map.of("a.java", 50)),
                List.of(plugin("java", PluginRunStatus.COMPLETED, 990),
                        plugin("idle", PluginRunStatus.FAILED, 0)), false, false);

        assertThat(assessment.failedPriorContributors()).isEmpty();
        assertThat(assessment.refuse()).isFalse();
    }

    @Test
    void aPartialPriorContributorFallsThroughToTheCeilingAndIsAccountedWhenCovered() {
        // FR-005.4a. PluginRunStatus.PARTIAL is NOT auto-unaccounted the way FAILED is: a partial run
        // is a legitimate outcome. Treating it as FAILED would false-refuse legitimate runs.
        ShrinkAssessment assessment = GUARD.assess(
                prior(1000, List.of(plugin("java", PluginRunStatus.COMPLETED, 900))), 960,
                changed(Set.of("a.java"), Set.of()), cache(Map.of("a.java", 100)),
                List.of(plugin("java", PluginRunStatus.PARTIAL, 860)), false, false);

        assertThat(assessment.failedPriorContributors()).isEmpty();
        assertThat(assessment.unaccounted()).isZero();
        assertThat(assessment.refuse()).isFalse();
    }

    @Test
    void aPartialPriorContributorStillRefusesWhenTheCeilingIsInsufficient() {
        // The other half of FR-005.4a: falling through to the ceiling is not a free pass. Skipping the
        // ceiling for PARTIAL would false-green a real loss.
        ShrinkAssessment assessment = GUARD.assess(
                prior(1000, List.of(plugin("java", PluginRunStatus.COMPLETED, 900))), 700,
                changed(Set.of("a.java"), Set.of()), cache(Map.of("a.java", 10)),
                List.of(plugin("java", PluginRunStatus.PARTIAL, 690)), false, false);

        assertThat(assessment.unaccounted()).isEqualTo(290);
        assertThat(assessment.refuse()).isTrue();
    }

    @Test
    void anEmptyChangeSetWithLossIsFullyUnaccounted() {
        // Nothing was re-extracted or deleted, so nothing can explain the loss. Ceiling 0 is an
        // attribution whose answer is "none of it", not an inability to attribute.
        ShrinkAssessment assessment = GUARD.assess(
                prior(1000, List.of(plugin("java", PluginRunStatus.COMPLETED, 900))), 900,
                changed(Set.of(), Set.of()), cache(Map.of()),
                List.of(plugin("java", PluginRunStatus.COMPLETED, 900)), false, false);

        assertThat(assessment.accountedCeiling()).isZero();
        assertThat(assessment.unaccounted()).isEqualTo(100);
        assertThat(assessment.refuse()).isTrue();
    }

    @Test
    void missingPerPathCountsMakeTheLossUnaccounted() {
        // FR-005.6 — silence is not permission. Files changed, but the run holds no record of what they
        // used to contain, so it CANNOT attribute the loss. Without this cell the matrix false-greens
        // on the ceiling and FAILED paths alone.
        ShrinkAssessment assessment = GUARD.assess(
                prior(1000, List.of(plugin("java", PluginRunStatus.COMPLETED, 900))), 800,
                changed(Set.of("a.java"), Set.of()), Map.of(),
                List.of(plugin("java", PluginRunStatus.COMPLETED, 800)), false, false);

        assertThat(assessment.unaccounted()).isEqualTo(200);
        assertThat(assessment.refuse()).isTrue();
    }

    @Test
    void aProfileInputChangeIsAlwaysAccounted() {
        // FR-005 case 2a. Found by the full suite, not by design: narrowing a profile's selector drops
        // artifacts from files that still exist and are byte-identical, so they appear in NEITHER
        // `modified` NOR `deleted` — the change set tracks content, not scope. Ceiling 0, loss large,
        // and every such re-index would be refused. IndexingCoordinatorProfileLoadTest's broad-to-narrow
        // case is the end-to-end proof; this is the unit statement of the rule.
        //
        // The stated cost: a wipe that coincides with a profile edit is not caught. That is the right
        // trade — the operator explicitly changed what gets indexed, so a changed count is the POINT of
        // the operation rather than a signal of loss. A guard that blocks ordinary work gets disabled.
        ShrinkAssessment assessment = GUARD.assess(
                prior(1000, List.of(plugin("java", PluginRunStatus.COMPLETED, 900))), 1,
                changed(Set.of(), Set.of()), cache(Map.of()),
                List.of(plugin("java", PluginRunStatus.COMPLETED, 1)), false, true);

        assertThat(assessment.loss()).isEqualTo(999);
        assertThat(assessment.unaccounted()).isZero();
        assertThat(assessment.refuse()).isFalse();
    }

    @Test
    void aProfileInputChangeOutranksEvenAFailedContributor() {
        // The ordering matters: case 2a is evaluated before the FAILED test, because on a profile change
        // the file-based attribution is meaningless regardless of plugin outcomes.
        ShrinkAssessment assessment = GUARD.assess(
                prior(1000, List.of(plugin("java", PluginRunStatus.COMPLETED, 900))), 1,
                changed(Set.of(), Set.of()), cache(Map.of()),
                List.of(plugin("java", PluginRunStatus.FAILED, 0)), false, true);

        assertThat(assessment.refuse()).isFalse();
    }

    @Test
    void forceNeverRefusesButRecordsTheOverride() {
        // SC-003 + the override-precision rule.
        ShrinkAssessment assessment = GUARD.assess(
                prior(1000, List.of(plugin("java", PluginRunStatus.COMPLETED, 900))), 800,
                changed(Set.of(), Set.of()), cache(Map.of()),
                List.of(plugin("java", PluginRunStatus.COMPLETED, 800)), true, false);

        assertThat(assessment.refuse()).isFalse();
        assertThat(assessment.unaccounted()).isEqualTo(200);
        assertThat(assessment.overridden()).isTrue();
    }

    @Test
    void forceWithNoUnaccountedLossReportsNoOverride() {
        // A banner that always fires teaches agents to ignore it, so the override is emitted ONLY when
        // it actually suppressed a refusal.
        ShrinkAssessment assessment = GUARD.assess(
                prior(1000, List.of(plugin("java", PluginRunStatus.COMPLETED, 900))), 1000,
                changed(Set.of(), Set.of()), cache(Map.of()),
                List.of(plugin("java", PluginRunStatus.COMPLETED, 1000)), true, false);

        assertThat(assessment.unaccounted()).isZero();
        assertThat(assessment.overridden()).isFalse();
        assertThat(assessment.refuse()).isFalse();
    }

    @Test
    void addedPathsCannotExplainLoss() {
        // `added` is excluded from the ceiling by construction: a new file had no prior artifacts, so it
        // can explain growth but never shrinkage. Including it would inflate the ceiling with counts
        // that never existed and quietly excuse real losses.
        ChangeDetector.ChangeSet manyAdds = new ChangeDetector.ChangeSet(
                Set.of("new1.java", "new2.java"), Set.of(), Set.of(), Set.of());

        ShrinkAssessment assessment = GUARD.assess(
                prior(1000, List.of(plugin("java", PluginRunStatus.COMPLETED, 900))), 900,
                manyAdds, cache(Map.of("new1.java", 500, "new2.java", 500)),
                List.of(plugin("java", PluginRunStatus.COMPLETED, 900)), false, false);

        assertThat(assessment.accountedCeiling()).isZero();
        assertThat(assessment.refuse()).isTrue();
    }
}
