package io.effective.retrieval.cli;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.cli.commands.ReviewContextCommand;
import io.effective.retrieval.core.api.contract.GenerationInfo;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GenerationFreshnessState;
import io.effective.retrieval.core.api.model.review.Candidate;
import io.effective.retrieval.core.api.model.review.CoverageRef;
import io.effective.retrieval.core.api.model.review.CoverageSection;
import io.effective.retrieval.core.api.model.review.DeterministicZone;
import io.effective.retrieval.core.api.model.review.ImpactRef;
import io.effective.retrieval.core.api.model.review.ImpactSection;
import io.effective.retrieval.core.api.model.review.MemberRef;
import io.effective.retrieval.core.api.model.review.Neighbor;
import io.effective.retrieval.core.api.model.review.NeighborList;
import io.effective.retrieval.core.api.model.review.NeighborhoodSection;
import io.effective.retrieval.core.api.model.review.Resolution;
import io.effective.retrieval.core.api.model.review.ResolvedTarget;
import io.effective.retrieval.core.api.model.review.ReviewBounds;
import io.effective.retrieval.core.api.model.review.ReviewDiagnostic;
import io.effective.retrieval.core.api.model.review.ReviewMeta;
import io.effective.retrieval.core.api.model.review.ReviewPacket;
import io.effective.retrieval.core.api.model.review.ReviewTarget;
import io.effective.retrieval.core.api.model.review.SmellsSection;
import io.effective.retrieval.core.api.model.review.StructureRef;
import io.effective.retrieval.core.api.model.review.ArchitectureSection;
import io.effective.retrieval.core.api.model.review.TargetKind;
import io.effective.retrieval.core.api.model.review.TargetReview;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Feature 212 (RC1a): the {@code review-context} CLI render of every packet branch — resolved /
 * unresolved / ambiguous targets, the per-target sections (structure, neighborhood, reverse-impact,
 * coverage, smells), truncation, diagnostics, and the honest empty/not-indexed envelope.
 */
class ReviewContextCommandTest {

    private static GenerationInfo generation() {
        return new GenerationInfo("art-1", "graph-1", "CURRENT", "phash", "pshash");
    }

    private static ReviewBounds bounds() {
        return new ReviewBounds(50, 25, 32768, 100);
    }

    private static Evidence evidence(String path, int line) {
        return new Evidence("producer", path, line, line, "snip", "reason", Confidence.EXACT);
    }

    private static ReviewMeta meta(
            List<ResolvedTarget> resolved,
            List<ResolvedTarget> unresolved,
            boolean truncated,
            String cursor,
            List<ReviewDiagnostic> diagnostics) {
        return new ReviewMeta(
                ReviewMeta.TOOL, "code-reviewer", generation(), GenerationFreshnessState.CURRENT,
                resolved, unresolved, bounds(), truncated, cursor, Confidence.EXACT, diagnostics);
    }

    private static ReviewPacket packet(ReviewMeta meta, List<TargetReview> targets) {
        return new ReviewPacket(meta, new DeterministicZone("deterministic", "gen-1", targets, List.of()));
    }

    @Test
    void usageLineMentionsCommandRoleAndContract() {
        String usage = ReviewContextCommand.usageLine();
        assertThat(usage)
                .contains("review-context")
                .contains("--role")
                .contains("code-reviewer")
                .contains("file:line evidence");
    }

    @Test
    void rendersHeaderWithRoleFreshnessAndConfidence() {
        ReviewPacket p = packet(meta(List.of(), List.of(), false, null, List.of()), List.of());
        String out = new ReviewContextCommand().render(p);
        assertThat(out).contains("review-context [role=code-reviewer, freshness=CURRENT, confidence=EXACT]");
    }

    @Test
    void rendersResolvedTargetWithArtifactId() {
        ReviewTarget in = new ReviewTarget("io.Foo", TargetKind.NAME);
        ResolvedTarget rt = ResolvedTarget.resolved(in, "java.class:io.Foo", Resolution.EXACT);
        ReviewPacket p = packet(meta(List.of(rt), List.of(), false, null, List.of()), List.of());

        String out = new ReviewContextCommand().render(p);
        assertThat(out)
                .contains("  resolved:")
                .contains("io.Foo (name) -> EXACT = java.class:io.Foo");
    }

    @Test
    void rendersAmbiguousUnresolvedTargetWithCandidatesAndOmittedCount() {
        ReviewTarget in = new ReviewTarget("Foo", TargetKind.NAME);
        ResolvedTarget rt = new ResolvedTarget(
                in, null, Resolution.AMBIGUOUS,
                List.of(new Candidate("java.class:a.Foo", "java.class", "a.Foo", "a/Foo.java", 1)),
                3, 4);
        ReviewPacket p = packet(meta(List.of(), List.of(rt), false, null, List.of()), List.of());

        String out = new ReviewContextCommand().render(p);
        assertThat(out)
                .contains("  unresolved:")
                .contains("Foo (name) -> AMBIGUOUS")
                .doesNotContain("AMBIGUOUS =") // null artifactId not rendered with '='
                .contains("candidate: java.class:a.Foo [a.Foo]")
                .contains("(3 more of 4)");
    }

    @Test
    void rendersStructureSectionWithMembersAndTruncation() {
        StructureRef structure = new StructureRef(
                "java.class:io.Foo", "java.class", "io.Foo", "src/Foo.java", 12,
                List.of(new MemberRef("java.method:io.Foo#m()", "m", "java.method", 14)),
                true, 5);
        TargetReview review = new TargetReview("java.class:io.Foo", structure, null, null, null, null);
        ReviewPacket p = packet(meta(List.of(), List.of(), false, null, List.of()), List.of(review));

        String out = new ReviewContextCommand().render(p);
        assertThat(out)
                .contains("  target java.class:io.Foo:")
                .contains("structure: io.Foo [java.class] src/Foo.java:12")
                .contains("member: m [java.method] :14")
                .contains("(5 members omitted)");
    }

    @Test
    void rendersStructureWithoutSourceLineOrMemberLine() {
        StructureRef structure = new StructureRef(
                "java.class:io.Foo", "java.class", "io.Foo", "src/Foo.java", null,
                List.of(new MemberRef("java.method:io.Foo#m()", "m", "java.method", null)),
                false, 0);
        TargetReview review = new TargetReview("java.class:io.Foo", structure, null, null, null, null);
        ReviewPacket p = packet(meta(List.of(), List.of(), false, null, List.of()), List.of(review));

        String out = new ReviewContextCommand().render(p);
        assertThat(out)
                .contains("structure: io.Foo [java.class] src/Foo.java\n")
                .contains("member: m [java.method]\n")
                .doesNotContain("members omitted");
    }

    @Test
    void rendersNeighborhoodCallersAndCalleesWithEvidenceAndTruncation() {
        NeighborList callers = new NeighborList(
                List.of(new Neighbor("java.method:a.A#c()", "java.method", "c", Confidence.EXACT,
                        List.of(evidence("a/A.java", 5)))),
                true, 2, "callers@after=java.method:a.A#c()");
        NeighborList callees = new NeighborList(
                List.of(new Neighbor("java.method:b.B#d()", "java.method", "d", Confidence.INFERRED,
                        List.of())),
                false, 0, "");
        NeighborhoodSection ns = new NeighborhoodSection(callers, callees, List.of());
        TargetReview review = new TargetReview("java.class:io.Foo", null, ns, null, null, null);
        ReviewPacket p = packet(meta(List.of(), List.of(), false, null, List.of()), List.of(review));

        String out = new ReviewContextCommand().render(p);
        assertThat(out)
                .contains("    callers:")
                .contains("java.method:a.A#c() [EXACT] a/A.java:5")
                .contains("(2 omitted; callers@after=java.method:a.A#c())")
                .contains("    callees:")
                .contains("java.method:b.B#d() [INFERRED] (no evidence)");
    }

    @Test
    void rendersReverseImpactWithEvidenceAndTruncation() {
        ImpactSection impact = new ImpactSection(
                List.of(new ImpactRef("java.class:dep.D", "java.class", 2,
                        List.of(evidence("dep/D.java", 9)))),
                true, 7, "impact@after=java.class:dep.D");
        TargetReview review = new TargetReview("java.class:io.Foo", null, null, impact, null, null);
        ReviewPacket p = packet(meta(List.of(), List.of(), false, null, List.of()), List.of(review));

        String out = new ReviewContextCommand().render(p);
        assertThat(out)
                .contains("    reverseImpact:")
                .contains("java.class:dep.D (hops=2) dep/D.java:9")
                .contains("(7 omitted; impact@after=java.class:dep.D)");
    }

    @Test
    void rendersCoverageWithGapMarkerAndCoveringTests() {
        CoverageSection coverage = new CoverageSection(
                "OK", "covered_by",
                List.of(new CoverageRef("test.junit.method:FooTest#t", "test.junit.method",
                        CoverageRef.NAMING_ONLY, Confidence.HEURISTIC,
                        List.of(evidence("FooTest.java", 20)))),
                List.of(), 0, 1, true, false, 0, "get_test_coverage");
        TargetReview review = new TargetReview("java.class:io.Foo", null, null, null, coverage, null);
        ReviewPacket p = packet(meta(List.of(), List.of(), false, null, List.of()), List.of(review));

        String out = new ReviewContextCommand().render(p);
        // 334: the header carries the view's split (so it stays truthful under trimming) and each entry
        // states HOW it covers — a GAP with one name match must not read as "covered".
        assertThat(out)
                .contains("    coverage [covered_by, callEvidenceCount=0, namingOnlyCount=1, GAP]:")
                .contains("test.junit.method:FooTest#t [naming-only, HEURISTIC] FooTest.java:20");
    }

    @Test
    void rendersCoverageWithoutGapMarker() {
        CoverageSection coverage = new CoverageSection(
                "OK", "covered_by", List.of(), List.of(), 0, 0, false, false, 0, "");
        TargetReview review = new TargetReview("java.class:io.Foo", null, null, null, coverage, null);
        ReviewPacket p = packet(meta(List.of(), List.of(), false, null, List.of()), List.of(review));

        String out = new ReviewContextCommand().render(p);
        assertThat(out).contains("    coverage [covered_by, callEvidenceCount=0, namingOnlyCount=0]:")
                .doesNotContain("GAP");
    }

    @Test
    void rendersSmellsDetectorUnavailable() {
        TargetReview review = new TargetReview(
                "java.class:io.Foo", null, null, null, null, SmellsSection.unavailable());
        ReviewPacket p = packet(meta(List.of(), List.of(), false, null, List.of()), List.of(review));

        String out = new ReviewContextCommand().render(p);
        assertThat(out).contains("    smells: (detector unavailable)");
    }

    @Test
    void rendersArchitectureFactsWithCycleHubAndInstability() {
        ArchitectureSection arch = new ArchitectureSection("modA",
                new ArchitectureSection.InstabilityFact(0.333, 1, 2), true,
                List.of("modA", "modB", "modA"), false,
                new ArchitectureSection.HubFact(2, 1, true), "role.service");
        TargetReview review = new TargetReview("java.class:io.Foo", null, null, null, null, null, arch);
        ReviewPacket p = packet(meta(List.of(), List.of(), false, null, List.of()), List.of(review));

        String out = new ReviewContextCommand().render(p);
        assertThat(out)
                .contains("architecture: module=modA")
                .contains("instability=0.333 (Ce=1, Ca=2)")
                .contains("cyclic=true")
                .contains("path=modA->modB->modA")
                .contains("hub=true (aff=2, eff=1)")
                .contains("role=role.service");
    }

    @Test
    void rendersAdvisoryZoneWithGroundingAndVerifierReport() {
        var comment = new io.effective.retrieval.core.api.model.review.AdvisoryComment("correctness", "warning",
                "check null", List.of("java.method:X#m"),
                io.effective.retrieval.core.api.model.review.GroundingStatus.VERIFIED, List.of());
        var advisory = new io.effective.retrieval.core.api.model.review.AdvisoryZone("llm-advisory",
                "model=m;deterministic=false", List.of(comment),
                new io.effective.retrieval.core.api.model.review.VerifierReport(1, 1, 0, 0,
                        "annotate-and-downgrade"), "non-authoritative", false, 0);
        ReviewPacket p = new ReviewPacket(meta(List.of(), List.of(), false, null, List.of()),
                new io.effective.retrieval.core.api.model.review.DeterministicZone("deterministic", "g",
                        List.of(), List.of()),
                advisory);
        String out = new ReviewContextCommand().render(p);
        assertThat(out)
                .contains("advisory [llm-advisory] (non-authoritative):")
                .contains("[VERIFIED] correctness/warning: check null {cites java.method:X#m}")
                .contains("verifier: 1/1 grounded, 0 flagged, 0 rejected [annotate-and-downgrade]");
    }

    @Test
    void doesNotRenderAdvisoryWhenAbsent() {
        ReviewPacket p = packet(meta(List.of(), List.of(), false, null, List.of()),
                List.of(new TargetReview("java.class:io.Foo", null, null, null, null, null)));
        assertThat(new ReviewContextCommand().render(p)).doesNotContain("advisory [");
    }

    @Test
    void doesNotRenderClaimChecksHeaderWhenEmpty() {
        TargetReview review = new TargetReview("java.class:io.Foo", null, null, null, null, null);
        ReviewPacket p = packet(meta(List.of(), List.of(), false, null, List.of()), List.of(review));
        assertThat(new ReviewContextCommand().render(p)).doesNotContain("claimChecks:");
    }

    @Test
    void rendersClaimChecksWithVerdictsAndReasons() {
        var checks = List.of(
                new io.effective.retrieval.core.api.model.review.ClaimCheck("no-cycle", "java.class:A", "",
                        io.effective.retrieval.core.api.model.review.ClaimVerdict.REFUTED,
                        List.of("modA", "modB", "modA"), "module 'modA' is in a dependency cycle"),
                new io.effective.retrieval.core.api.model.review.ClaimCheck("lives-in-layer", "java.class:A",
                        "service", io.effective.retrieval.core.api.model.review.ClaimVerdict.CONFIRMED,
                        List.of("service"), "matched module 'service'"));
        ReviewPacket p = new ReviewPacket(meta(List.of(), List.of(), false, null, List.of()),
                new io.effective.retrieval.core.api.model.review.DeterministicZone("deterministic", "g",
                        List.of(), List.of(), checks));
        String out = new ReviewContextCommand().render(p);
        assertThat(out)
                .contains("  claimChecks:")
                .contains("[REFUTED] no-cycle java.class:A — module 'modA' is in a dependency cycle")
                .contains("[CONFIRMED] lives-in-layer java.class:A (service) — matched module 'service'");
    }

    @Test
    void rendersArchitectureInstabilityNotAvailableForUnknownModule() {
        ArchitectureSection arch = new ArchitectureSection("root", null, false, List.of(), false,
                new ArchitectureSection.HubFact(0, 0, false), "");
        TargetReview review = new TargetReview("java.class:io.Foo", null, null, null, null, null, arch);
        ReviewPacket p = packet(meta(List.of(), List.of(), false, null, List.of()), List.of(review));

        String out = new ReviewContextCommand().render(p);
        assertThat(out).contains("instability=n/a").contains("cyclic=false").contains("hub=false");
    }

    @Test
    void rendersSmellsFindingCountWhenDetectorAvailable() {
        SmellsSection smells = new SmellsSection(List.of(java.util.Map.of("rule", "x")), true);
        TargetReview review = new TargetReview("java.class:io.Foo", null, null, null, null, smells);
        ReviewPacket p = packet(meta(List.of(), List.of(), false, null, List.of()), List.of(review));

        String out = new ReviewContextCommand().render(p);
        assertThat(out).contains("    smells: 1 findings");
    }

    @Test
    void rendersTruncationLineWithCursor() {
        ReviewPacket p = packet(meta(List.of(), List.of(), true, "cursor-xyz", List.of()), List.of());
        String out = new ReviewContextCommand().render(p);
        assertThat(out).contains("  truncated: true (cursor=cursor-xyz)");
    }

    @Test
    void rendersDiagnosticsBlock() {
        ReviewPacket p = packet(
                meta(List.of(), List.of(), false, null,
                        List.of(ReviewDiagnostic.info("smells.detector_unavailable", "no detector"),
                                ReviewDiagnostic.warning("freshness.stale", "rebuild"))),
                List.of());
        String out = new ReviewContextCommand().render(p);
        assertThat(out)
                .contains("  diagnostics:")
                .contains("[info] smells.detector_unavailable: no detector")
                .contains("[warning] freshness.stale: rebuild");
    }

    @Test
    void emptyEnvelopeRendersHeaderOnlyWithNoSectionsOrDiagnostics() {
        ReviewPacket p = packet(meta(List.of(), List.of(), false, null, List.of()), List.of());
        String out = new ReviewContextCommand().render(p);
        assertThat(out)
                .doesNotContain("resolved:")
                .doesNotContain("unresolved:")
                .doesNotContain("truncated:")
                .doesNotContain("diagnostics:")
                .doesNotContain("target ");
    }

    @Test
    void evidenceLabelHandlesNullPathAndMissingLine() {
        // Neighbor evidence with a null sourcePath and null lineStart exercises the empty-prefix branch.
        Evidence noPath = new Evidence("producer", null, null, null, "snip", "reason", Confidence.HEURISTIC);
        NeighborList callers = new NeighborList(
                List.of(new Neighbor("a", "java.method", "n", Confidence.HEURISTIC, List.of(noPath))),
                false, 0, "");
        NeighborhoodSection ns = new NeighborhoodSection(callers, NeighborList.empty(), List.of());
        TargetReview review = new TargetReview("a", null, ns, null, null, null);
        ReviewPacket p = packet(meta(List.of(), List.of(), false, null, List.of()), List.of(review));

        String out = new ReviewContextCommand().render(p);
        // null path -> empty prefix, null line -> no ':line'; the line ends right after "[HEURISTIC] ".
        assertThat(out).contains("a [HEURISTIC] \n");
    }

    // ===================================================================================================
    // Feature 212 (RC1a) coverage uplift: render branches the per-section tests above never combine —
    // the MULTI-target loop body, a SINGLE target carrying ALL sections (composite order), a resolved
    // verdict with a NULL artifactId (the '=' suppression in the resolved zone), the candidatesOmitted==0
    // branch (no 'more of' tail) and multi-candidate rendering, and the full-envelope composite render.
    // ===================================================================================================

    @Test
    void rendersTwoTargetBodiesEachWithItsOwnArtifactIdHeaderInOrder() {
        StructureRef sa = new StructureRef("java.class:a.A", "java.class", "a.A", "a/A.java", 1,
                List.of(), false, 0);
        StructureRef sb = new StructureRef("java.class:b.B", "java.class", "b.B", "b/B.java", 2,
                List.of(), false, 0);
        TargetReview ra = new TargetReview("java.class:a.A", sa, null, null, null, null);
        TargetReview rb = new TargetReview("java.class:b.B", sb, null, null, null, null);
        ReviewPacket p = packet(meta(List.of(), List.of(), false, null, List.of()), List.of(ra, rb));

        String out = new ReviewContextCommand().render(p);
        assertThat(out)
                .contains("  target java.class:a.A:")
                .contains("structure: a.A [java.class] a/A.java:1")
                .contains("  target java.class:b.B:")
                .contains("structure: b.B [java.class] b/B.java:2");
        // Order is preserved: A's header precedes B's header.
        assertThat(out.indexOf("target java.class:a.A:"))
                .isLessThan(out.indexOf("target java.class:b.B:"));
    }

    @Test
    void rendersOneTargetCarryingAllSectionsInCanonicalSectionOrder() {
        StructureRef structure = new StructureRef("java.class:io.Foo", "java.class", "io.Foo", "src/Foo.java",
                12, List.of(new MemberRef("java.method:io.Foo#m()", "m", "java.method", 14)), false, 0);
        NeighborList callers = new NeighborList(
                List.of(new Neighbor("java.method:c", "java.method", "c", Confidence.EXACT,
                        List.of(evidence("C.java", 3)))), false, 0, "");
        NeighborhoodSection ns = new NeighborhoodSection(callers, NeighborList.empty(), List.of());
        ImpactSection impact = new ImpactSection(
                List.of(new ImpactRef("java.class:dep.D", "java.class", 1, List.of(evidence("D.java", 4)))),
                false, 0, "");
        CoverageSection coverage = new CoverageSection("OK", "covered_by",
                List.of(new CoverageRef("test.junit.method:T#t", "test.junit.method",
                        CoverageRef.CALL_EVIDENCE, Confidence.EXACT, List.of(evidence("T.java", 9)))),
                List.of(), 1, 0, false, false, 0, "");
        TargetReview review = new TargetReview("java.class:io.Foo", structure, ns, impact, coverage,
                SmellsSection.unavailable());
        ReviewPacket p = packet(meta(List.of(), List.of(), false, null, List.of()), List.of(review));

        String out = new ReviewContextCommand().render(p);
        // Sections render in the fixed order: structure, callers/callees, reverseImpact, coverage, smells.
        int structureAt = out.indexOf("structure: io.Foo");
        int callersAt = out.indexOf("    callers:");
        int impactAt = out.indexOf("    reverseImpact:");
        int coverageAt = out.indexOf("    coverage [");
        int smellsAt = out.indexOf("    smells:");
        assertThat(structureAt).isPositive();
        assertThat(structureAt).isLessThan(callersAt);
        assertThat(callersAt).isLessThan(impactAt);
        assertThat(impactAt).isLessThan(coverageAt);
        assertThat(coverageAt).isLessThan(smellsAt);
    }

    @Test
    void rendersResolvedVerdictWithNullArtifactIdWithoutEqualsSuffix() {
        // A resolved-zone verdict whose artifactId is null must NOT render the " = <id>" suffix.
        ReviewTarget in = new ReviewTarget("io.Foo", TargetKind.NAME);
        ResolvedTarget rt = new ResolvedTarget(in, null, Resolution.INFERRED, List.of(), 0, 0);
        ReviewPacket p = packet(meta(List.of(rt), List.of(), false, null, List.of()), List.of());

        String out = new ReviewContextCommand().render(p);
        assertThat(out)
                .contains("  resolved:")
                .contains("io.Foo (name) -> INFERRED")
                .doesNotContain("INFERRED =");
    }

    @Test
    void rendersMultipleCandidatesWithNoOmittedTailWhenOmittedIsZero() {
        ReviewTarget in = new ReviewTarget("Foo", TargetKind.NAME);
        ResolvedTarget rt = new ResolvedTarget(in, null, Resolution.AMBIGUOUS,
                List.of(new Candidate("java.class:a.Foo", "java.class", "a.Foo", "a/Foo.java", 1),
                        new Candidate("java.class:b.Foo", "java.class", "b.Foo", "b/Foo.java", 2)),
                0, 2);
        ReviewPacket p = packet(meta(List.of(), List.of(rt), false, null, List.of()), List.of());

        String out = new ReviewContextCommand().render(p);
        assertThat(out)
                .contains("candidate: java.class:a.Foo [a.Foo]")
                .contains("candidate: java.class:b.Foo [b.Foo]")
                .doesNotContain("more of"); // omitted == 0 → no tail line
    }

    @Test
    void rendersResolvedAndUnresolvedZonesTogetherInThatOrder() {
        ReviewTarget okIn = new ReviewTarget("io.Foo", TargetKind.NAME);
        ResolvedTarget ok = ResolvedTarget.resolved(okIn, "java.class:io.Foo", Resolution.EXACT);
        ReviewTarget missIn = new ReviewTarget("java.method:ghost", TargetKind.ARTIFACT_ID);
        ResolvedTarget miss = new ResolvedTarget(missIn, null, Resolution.UNRESOLVED, List.of(), 0, 0);
        ReviewPacket p = packet(meta(List.of(ok), List.of(miss), false, null, List.of()), List.of());

        String out = new ReviewContextCommand().render(p);
        assertThat(out)
                .contains("  resolved:")
                .contains("io.Foo (name) -> EXACT = java.class:io.Foo")
                .contains("  unresolved:")
                .contains("java.method:ghost (artifactId) -> UNRESOLVED");
        assertThat(out.indexOf("  resolved:")).isLessThan(out.indexOf("  unresolved:"));
    }

    @Test
    void rendersMultipleSmellsFindingCountWhenDetectorAvailable() {
        SmellsSection smells = new SmellsSection(
                List.of(java.util.Map.of("rule", "a"), java.util.Map.of("rule", "b"),
                        java.util.Map.of("rule", "c")),
                true);
        TargetReview review = new TargetReview("java.class:io.Foo", null, null, null, null, smells);
        ReviewPacket p = packet(meta(List.of(), List.of(), false, null, List.of()), List.of(review));
        String out = new ReviewContextCommand().render(p);
        assertThat(out).contains("    smells: 3 findings");
    }

    @Test
    void rendersMultipleCoveringTestsInListOrder() {
        CoverageSection coverage = new CoverageSection("OK", "covered_by",
                List.of(new CoverageRef("test.junit.method:A#t", "test.junit.method",
                                CoverageRef.CALL_EVIDENCE, Confidence.EXACT,
                                List.of(evidence("A.java", 1))),
                        new CoverageRef("test.junit.method:B#t", "test.junit.method",
                                CoverageRef.CALL_EVIDENCE, Confidence.INFERRED,
                                List.of(evidence("B.java", 2)))),
                List.of(), 2, 0, false, false, 0, "");
        TargetReview review = new TargetReview("java.class:io.Foo", null, null, null, coverage, null);
        ReviewPacket p = packet(meta(List.of(), List.of(), false, null, List.of()), List.of(review));
        String out = new ReviewContextCommand().render(p);
        assertThat(out)
                .contains("test.junit.method:A#t [call-evidence, EXACT] A.java:1")
                .contains("test.junit.method:B#t [call-evidence, INFERRED] B.java:2");
        assertThat(out.indexOf("test.junit.method:A#t"))
                .isLessThan(out.indexOf("test.junit.method:B#t"));
    }

    @Test
    void rendersMultipleCallersAndCalleesInListOrder() {
        NeighborList callers = new NeighborList(
                List.of(new Neighbor("java.method:c1", "java.method", "c1", Confidence.EXACT,
                                List.of(evidence("C1.java", 1))),
                        new Neighbor("java.method:c2", "java.method", "c2", Confidence.EXACT,
                                List.of(evidence("C2.java", 2)))),
                false, 0, "");
        NeighborList callees = new NeighborList(
                List.of(new Neighbor("java.method:d1", "java.method", "d1", Confidence.INFERRED,
                        List.of(evidence("D1.java", 3)))),
                false, 0, "");
        NeighborhoodSection ns = new NeighborhoodSection(callers, callees, List.of());
        TargetReview review = new TargetReview("java.class:io.Foo", null, ns, null, null, null);
        ReviewPacket p = packet(meta(List.of(), List.of(), false, null, List.of()), List.of(review));
        String out = new ReviewContextCommand().render(p);
        assertThat(out)
                .contains("java.method:c1 [EXACT] C1.java:1")
                .contains("java.method:c2 [EXACT] C2.java:2")
                .contains("java.method:d1 [INFERRED] D1.java:3");
        // Both callers render before the callee, and c1 before c2.
        assertThat(out.indexOf("java.method:c1"))
                .isLessThan(out.indexOf("java.method:c2"));
        assertThat(out.indexOf("java.method:c2"))
                .isLessThan(out.indexOf("java.method:d1"));
    }

    @Test
    void rendersCandidateListOnAResolvedZoneVerdictToo() {
        // The resolved zone also iterates candidates (the renderer is zone-agnostic): a resolved verdict
        // that carries a residual candidate + omitted count renders both the candidate and the tail.
        ReviewTarget in = new ReviewTarget("Foo", TargetKind.NAME);
        ResolvedTarget rt = new ResolvedTarget(in, "java.class:io.Foo", Resolution.INFERRED,
                List.of(new Candidate("java.class:alt.Foo", "java.class", "alt.Foo", "alt/Foo.java", 9)),
                2, 3);
        ReviewPacket p = packet(meta(List.of(rt), List.of(), false, null, List.of()), List.of());
        String out = new ReviewContextCommand().render(p);
        assertThat(out)
                .contains("Foo (name) -> INFERRED = java.class:io.Foo")
                .contains("candidate: java.class:alt.Foo [alt.Foo]")
                .contains("(2 more of 3)");
    }

    @Test
    void rendersTheFullEnvelopeWithResolvedTargetTruncationAndDiagnosticsInOrder() {
        ReviewTarget in = new ReviewTarget("io.Foo", TargetKind.NAME);
        ResolvedTarget rt = ResolvedTarget.resolved(in, "java.class:io.Foo", Resolution.EXACT);
        StructureRef structure = new StructureRef("java.class:io.Foo", "java.class", "io.Foo", "src/Foo.java",
                12, List.of(), false, 0);
        TargetReview review = new TargetReview("java.class:io.Foo", structure, null, null, null, null);
        ReviewPacket p = packet(
                meta(List.of(rt), List.of(), true, "review:truncated",
                        List.of(ReviewDiagnostic.warning("freshness.stale", "rebuild"))),
                List.of(review));
        String out = new ReviewContextCommand().render(p);
        // header → resolved → target body → truncated → diagnostics, in that exact order.
        int headerAt = out.indexOf("review-context [role=");
        int resolvedAt = out.indexOf("  resolved:");
        int targetAt = out.indexOf("  target java.class:io.Foo:");
        int truncatedAt = out.indexOf("  truncated: true (cursor=review:truncated)");
        int diagAt = out.indexOf("  diagnostics:");
        assertThat(headerAt).isZero();
        assertThat(headerAt).isLessThan(resolvedAt);
        assertThat(resolvedAt).isLessThan(targetAt);
        assertThat(targetAt).isLessThan(truncatedAt);
        assertThat(truncatedAt).isLessThan(diagAt);
        assertThat(out).contains("[warning] freshness.stale: rebuild");
    }
}
