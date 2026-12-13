package io.effective.retrieval.core.runtime.smells;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.smell.DetectSmellsResult;
import io.effective.retrieval.core.api.model.smell.SmellFinding;
import io.effective.retrieval.core.runtime.coverage.TestCoverageReadModel;
import io.effective.retrieval.core.runtime.coverage.TestCoverageView;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * Feature 334 US1 (FR-001..FR-007) — {@code coverage.untested-impact} is gated on CALL-EVIDENCE coverage,
 * not on the raw covering-entry count, and every finding reports both counts.
 *
 * <p>The defect this pins: {@code GraphSmellService.coveringTestCount} returned
 * {@code view.entries().size()}, so a single naming-only {@code tests} edge — a {@code FooTest → Foo} name
 * match that need not execute a line of the subject — silenced the finding on a node with ≥25 transitive
 * dependents. Measured firing on 153 artifacts across four real corpora before this feature was specified
 * ({@code docs/analysis/2026-08-13-coverage-tier-blind-incidence.md}); the same view object already carried
 * {@code notes().callEvidenceCount()} / {@code namingOnlyCount()}, and four other consumers already read it.
 *
 * <p>T006/T007/T012 were observed RED against the unmodified tree before the production edit.
 */
class UntestedImpactTierTest {

    private static final int MIN = GraphSmellService.UNTESTED_IMPACT_MIN_COUNT;
    private final GraphSmellService service = new GraphSmellService();

    // ===== T006/T007: the silenced shapes the incidence run found =====

    /**
     * T006 — the openmrs shape: a high-impact {@code java.class} whose ONLY coverage is a naming-only class
     * {@code tests} edge (no declared member has call evidence, so feature 207's member-union falls back to
     * the naming tier). Pre-334 this produced ZERO findings.
     */
    @Test
    void highImpactClassCoveredOnlyByNameMatchIsFlaggedWithBothCounts() {
        GraphSnapshot g = classWithNamingOnlyTests(MIN, 3);

        SmellFinding f = findingFor(g, "java.class:Target");
        assertThat(f.subjects()).containsExactly("java.class:Target");
        assertThat(f.metrics()).containsEntry("impactCount", MIN)
                .containsEntry("callEvidenceTests", 0)
                .containsEntry("namingOnlyTests", 3)
                .containsEntry("coveringTests", 3)
                .containsEntry("threshold", MIN);
        assertThat(f.severityBand()).isEqualTo("warning");
    }

    /**
     * T007 — the alfresco/ofbiz shape: the same silencing at {@code java.method} granularity. The roadmap
     * row described exactly this case, yet on OpenMRS — the corpus the row named — ZERO silenced artifacts
     * were methods; the method shape is real on alfresco (112) and ofbiz (1). Both granularities are pinned
     * so neither can regress on the strength of the other.
     */
    @Test
    void highImpactMethodCoveredOnlyByNameMatchIsFlaggedWithBothCounts() {
        GraphSnapshot g = methodWithNamingOnlyTests(MIN, 1);

        SmellFinding f = findingFor(g, "java.method:target");
        assertThat(f.subjects()).containsExactly("java.method:target");
        assertThat(f.metrics()).containsEntry("impactCount", MIN)
                .containsEntry("callEvidenceTests", 0)
                .containsEntry("namingOnlyTests", 1)
                .containsEntry("coveringTests", 1)
                .containsEntry("threshold", MIN);
    }

    // ===== T008/T009/T010/T011: the negatives and the unchanged flavour =====

    /** T008 (FR-006) — one test that actually CALLS the subject still silences the finding. */
    @Test
    void highImpactMethodReachedByCallEvidenceIsNotFlagged() {
        List<Artifact> arts = new ArrayList<>();
        List<Link> links = new ArrayList<>();
        arts.add(Smell268Fixtures.javaMethod("java.method:target", "target", "root"));
        addDistinctCallers(arts, links, "java.method:target", MIN);
        arts.add(Smell268Fixtures.testMethod("test.junit.method:TargetTest#t", "t"));
        links.add(Smell268Fixtures.calls("test.junit.method:TargetTest#t", "java.method:target"));

        assertNoFindingFor(build(arts, links), "java.method:target");
    }

    /**
     * T008b (FR-006) — call evidence wins even when naming-only entries OUTNUMBER it. The gate is the
     * call-evidence count, never a majority or a ratio.
     */
    @Test
    void oneCallEvidenceTestSilencesEvenWithManyNameMatches() {
        List<Artifact> arts = new ArrayList<>();
        List<Link> links = new ArrayList<>();
        arts.add(Smell268Fixtures.javaMethod("java.method:target", "target", "root"));
        addDistinctCallers(arts, links, "java.method:target", MIN);
        arts.add(Smell268Fixtures.testMethod("test.junit.method:CallTest#t", "t"));
        links.add(Smell268Fixtures.calls("test.junit.method:CallTest#t", "java.method:target"));
        for (int i = 0; i < 5; i++) {
            String id = "test.junit.method:NameTest" + i + "#t";
            arts.add(Smell268Fixtures.testMethod(id, "n" + i));
            links.add(Smell268Fixtures.tests(id, "java.method:target"));
        }

        assertNoFindingFor(build(arts, links), "java.method:target");
    }

    /** T009 (FR-002/FR-007) — the pre-334 flavour: zero coverage of any kind, now with the split emitted. */
    @Test
    void highImpactMethodWithNoCoverageAtAllIsStillFlaggedWithZeroForBothCounts() {
        List<Artifact> arts = new ArrayList<>();
        List<Link> links = new ArrayList<>();
        arts.add(Smell268Fixtures.javaMethod("java.method:target", "target", "root"));
        addDistinctCallers(arts, links, "java.method:target", MIN);

        SmellFinding f = findingFor(build(arts, links), "java.method:target");
        assertThat(f.metrics()).containsEntry("impactCount", MIN)
                .containsEntry("callEvidenceTests", 0)
                .containsEntry("namingOnlyTests", 0)
                .containsEntry("coveringTests", 0)
                .containsEntry("threshold", MIN);
        assertThat(f.smellId()).isEqualTo("coverage.untested-impact:java.method:target");
        assertThat(f.severityBand()).isEqualTo("warning");
        assertThat(f.confidence()).isEqualTo(Confidence.EXACT);
        assertThat(f.evidence()).hasSize(1);
        assertThat(f.evidence().get(0).path()).isEqualTo("target.java");
        assertThat(f.followUp()).containsExactly(
                "impact@artifactId=java.method:target",
                "assemble_fix_context@subject=java.method:target");
    }

    /** T010 (FR-002) — the threshold rule is untouched: one below the bar stays silent at any tier. */
    @Test
    void belowThresholdWithNamingOnlyCoverageIsNotFlagged() {
        assertNoFindingFor(methodWithNamingOnlyTests(MIN - 1, 1), "java.method:target");
    }

    /**
     * T011 (US1 scenario 6) — the detector's non-{@code ok}-view branch is DEFENSIVE ONLY and is
     * <strong>structurally unreachable from its own candidate domain</strong>. Established by reading
     * {@code TestCoverageReadModel.coverage} (`:92-107`): it returns a non-{@code ok} view only when the
     * snapshot is null, has zero artifacts, the subject id is null/blank, or the subject does not resolve —
     * and the detector's subjects come from {@code snapshot.artifacts()} of kind
     * {@code java.class}/{@code java.method}, so all four conditions are false by construction.
     *
     * <p>So there is no detector-level fixture to write, and inventing one would test the pre-filter, not
     * the branch. What IS assertable, and what makes the defensive branch correct should it ever become
     * reachable, is that a non-{@code ok} view carries a zero/zero split — never a null {@code notes()} the
     * gate would have to guess about. That is pinned here directly on the read model.
     */
    @Test
    void aNonOkCoverageViewCarriesAZeroSplitSoTheDefensiveBranchCannotMisread() {
        // Feature 345 (FR-024) narrowed the INPUT that produces a non-ok view: a BOUND generation with
        // zero artifacts is now `ok` (indexed), because the index-state surface calls that same
        // generation INVALID and the two must not disagree. The unbound snapshot is the input that still
        // reaches the branch this cell exists for, so the fixture moves rather than the assertion.
        TestCoverageView notIndexed =
                new TestCoverageReadModel().coverage(null, "java.method:absent");

        assertThat(notIndexed.status()).isEqualTo(TestCoverageView.STATUS_NOT_INDEXED);
        assertThat(notIndexed.notes().callEvidenceCount()).isZero();
        assertThat(notIndexed.notes().namingOnlyCount()).isZero();
        assertThat(notIndexed.entries()).isEmpty();
    }

    /**
     * Feature 345 (FR-024), added beside the cell above rather than replacing it: the OTHER shape the
     * defensive branch has to survive is now the bound-but-empty generation, which is {@code ok} and must
     * still carry a zero/zero split rather than a null {@code notes()}. Without this the narrowing above
     * would have silently deleted half the property the branch relies on.
     */
    @Test
    void aBoundButEmptyGenerationAlsoCarriesAZeroSplit() {
        TestCoverageView boundEmpty =
                new TestCoverageReadModel().coverage(build(List.of(), List.of()), "java.method:absent");

        assertThat(boundEmpty.status()).isEqualTo(TestCoverageView.STATUS_OK);
        assertThat(boundEmpty.notes()).isNotNull();
        assertThat(boundEmpty.notes().callEvidenceCount()).isZero();
        assertThat(boundEmpty.notes().namingOnlyCount()).isZero();
        assertThat(boundEmpty.entries()).isEmpty();
    }

    /**
     * FR-004 (folded from the final review) — the counts are counted over the coverage view's CAPPED entry
     * list, so on a subject with more covering entries than that cap they are LOWER BOUNDS. Reporting a
     * capped 99 as though it were the true 125 would be the same false statement this feature removes, so
     * the finding sets {@code coveringTestsTruncated} and the prose says "At least".
     *
     * <p>The GATE is unaffected and that is the whole point of the entry-order invariant
     * ({@code CoverageEntryOrderInvariantTest}): call-evidence entries sort ahead of the cap, so a zero
     * survives truncation.
     */
    @Test
    void countsBeyondTheCoverageEntryCapAreReportedAsLowerBoundsNotTotals() {
        int overflow = TestCoverageReadModel.MAX_COVERAGE_ENTRIES + 25;
        SmellFinding f = findingFor(methodWithNamingOnlyTests(overflow, overflow - 1), "java.method:target");

        assertThat(f.metrics()).containsEntry("callEvidenceTests", 0)
                .containsEntry("namingOnlyTests", TestCoverageReadModel.MAX_COVERAGE_ENTRIES)
                .containsEntry("coveringTests", TestCoverageReadModel.MAX_COVERAGE_ENTRIES)
                .containsEntry("coveringTestsTruncated", true);
        assertThat(f.explanation()).contains("At least " + TestCoverageReadModel.MAX_COVERAGE_ENTRIES
                + " covering test(s) match by name only");
    }

    /** The un-truncated case says the count plainly, with the flag false — no spurious hedging. */
    @Test
    void countsWithinTheCapAreReportedPlainlyWithTheTruncationFlagFalse() {
        SmellFinding f = findingFor(methodWithNamingOnlyTests(MIN, 3), "java.method:target");

        assertThat(f.metrics()).containsEntry("coveringTestsTruncated", false);
        assertThat(f.explanation()).contains("3 covering test(s) match by name only")
                .doesNotContain("At least");
    }

    // ===== T012: the explanation must stop asserting something false =====

    /**
     * T012 (FR-005) — the pre-334 sentence said "zero covering tests", which is FALSE of an artifact with
     * three name matches. The text must say what is true — no test reaches it by call evidence — and must
     * report the name matches so the agent can go and look at them.
     */
    @Test
    void explanationStatesNoCallEvidenceAndNamesTheNameMatchCount() {
        SmellFinding f = findingFor(classWithNamingOnlyTests(MIN, 3), "java.class:Target");

        assertThat(f.explanation()).isEqualTo(
                "Artifact 'java.class:Target' has a wide reverse-impact (" + MIN + " transitive dependents, "
                        + "threshold " + MIN + ") and NO test that reaches it by call evidence: a change here "
                        + "ripples widely and no test exercises it. 3 covering test(s) match by name only "
                        + "(naming-only), which is a lead, not verification.");
        assertThat(f.explanation()).doesNotContain("zero covering tests");
    }

    /** T012b (FR-005) — with no coverage at all there is no name-match clause to add. */
    @Test
    void explanationOmitsTheNameMatchClauseWhenThereAreNoNameMatches() {
        List<Artifact> arts = new ArrayList<>();
        List<Link> links = new ArrayList<>();
        arts.add(Smell268Fixtures.javaMethod("java.method:target", "target", "root"));
        addDistinctCallers(arts, links, "java.method:target", MIN);

        assertThat(findingFor(build(arts, links), "java.method:target").explanation())
                .isEqualTo("Artifact 'java.method:target' has a wide reverse-impact (" + MIN
                        + " transitive dependents, threshold " + MIN + ") and NO test that reaches it by call "
                        + "evidence: a change here ripples widely and no test exercises it.");
    }

    // ===== helpers =====

    private List<SmellFinding> untestedImpactFindings(GraphSnapshot g) {
        DetectSmellsResult r = service.detectSmells(g, "CURRENT",
                new DetectSmellsRequest(null, Set.of(GraphSmellService.KIND_UNTESTED_IMPACT), 50, null, null));
        return r.findings();
    }

    /**
     * The finding for exactly one subject. Selecting by subject rather than asserting a single global
     * finding is deliberate: a class fixture's declared member is itself impact-qualified (the reverse walk
     * reaches it through {@code declares}), so a whole-graph size assertion would pin an unrelated fact.
     */
    private SmellFinding findingFor(GraphSnapshot g, String subjectId) {
        List<SmellFinding> mine = untestedImpactFindings(g).stream()
                .filter(f -> f.subjects().contains(subjectId)).toList();
        assertThat(mine).hasSize(1);
        return mine.get(0);
    }

    private void assertNoFindingFor(GraphSnapshot g, String subjectId) {
        assertThat(untestedImpactFindings(g).stream().filter(f -> f.subjects().contains(subjectId)).toList())
                .isEmpty();
    }

    private static GraphSnapshot build(List<Artifact> arts, List<Link> links) {
        return new GraphSnapshotStore().build(Smell268Fixtures.GEN, Smell268Fixtures.GEN, arts, links);
    }

    private static void addDistinctCallers(List<Artifact> arts, List<Link> links, String subjectId, int count) {
        for (int i = 0; i < count; i++) {
            String caller = "java.method:caller" + i;
            arts.add(Smell268Fixtures.javaMethod(caller, "caller" + i, "root"));
            links.add(Smell268Fixtures.calls(caller, subjectId));
        }
    }

    /**
     * A {@code java.method} whose reverse-impact is EXACTLY {@code impact}, of which {@code nameMatches}
     * arrive as naming-only {@code tests} edges. The naming edges are inbound, so they count toward the
     * reverse-impact walk too — the caller count is derived, never assumed.
     */
    private static GraphSnapshot methodWithNamingOnlyTests(int impact, int nameMatches) {
        List<Artifact> arts = new ArrayList<>();
        List<Link> links = new ArrayList<>();
        arts.add(Smell268Fixtures.javaMethod("java.method:target", "target", "root"));
        addDistinctCallers(arts, links, "java.method:target", impact - nameMatches);
        addNamingOnlyTests(arts, links, "java.method:target", nameMatches);
        return build(arts, links);
    }

    /**
     * A {@code java.class} whose reverse-impact is EXACTLY {@code impact}, of which {@code nameMatches}
     * arrive as naming-only class {@code tests} edges. It declares one member with NO call evidence, so
     * feature 207's member-union produces nothing and the naming-only class tier is returned — the exact
     * 207 fallback that produced the eight class-shaped silences measured on OpenMRS.
     */
    private static GraphSnapshot classWithNamingOnlyTests(int impact, int nameMatches) {
        List<Artifact> arts = new ArrayList<>();
        List<Link> links = new ArrayList<>();
        arts.add(Smell268Fixtures.javaClass("java.class:Target", "Target", "root"));
        arts.add(Smell268Fixtures.javaMethod("java.method:Target#m", "m", "root"));
        links.add(Smell268Fixtures.declares("java.class:Target", "java.method:Target#m"));
        addDistinctCallers(arts, links, "java.class:Target", impact - nameMatches);
        addNamingOnlyTests(arts, links, "java.class:Target", nameMatches);
        return build(arts, links);
    }

    private static void addNamingOnlyTests(List<Artifact> arts, List<Link> links, String subjectId, int count) {
        for (int i = 0; i < count; i++) {
            String id = "test.junit.method:TargetTest" + i + "#t";
            arts.add(Smell268Fixtures.testMethod(id, "t" + i));
            links.add(Smell268Fixtures.tests(id, subjectId));
        }
    }
}
