package io.effective.retrieval.core.runtime.review;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.review.AdvisoryComment;
import io.effective.retrieval.core.api.model.review.AdvisoryZone;
import io.effective.retrieval.core.api.model.review.GroundingStatus;
import io.effective.retrieval.core.api.model.review.VerifierReport;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Feature 216 (RC3): cited-ID verifier — verified/partial/unresolved stamping + policy + report. */
class CitedIdVerifierTest {

    private final CitedIdVerifier verifier = new CitedIdVerifier();

    // D8/AC7: the pre-223 cases run with an EMPTY fact index → byte-identical to pure artifact-id grounding.
    private static final PacketFactIndex EMPTY = PacketFactIndex.of((io.effective.retrieval.core.api.model.review
            .ReviewPacket) null);

    private static GraphSnapshot graph() {
        // CLASS_IN_A + CLASS_IN_C exist; "java.class:ghost" does not.
        return ReviewFixtures.architectureGraph();
    }

    private static AdvisoryZone raw(AdvisoryComment... comments) {
        return new AdvisoryZone(AdvisoryZone.PROVENANCE, "model=stub", List.of(comments), null,
                AdvisoryZone.DISCLAIMER, false, 0);
    }

    private static AdvisoryComment comment(String... citedIds) {
        return new AdvisoryComment("correctness", "info", "msg", List.of(citedIds));
    }

    // ---- Feature 223: a hand-built packet whose architecture section + claim checks seed the fact index. ----

    /** The exact module of {@link ReviewFixtures#CLASS_IN_A}'s architecture section in the packet below. */
    private static final String MODULE = "api";
    private static final String ROLE = "role.service";
    private static final double INSTABILITY = 0.16666666666666666;
    private static final String CLAIM_SUBJECT = "java.class:org.openmrs.api.impl.ConceptServiceImpl";

    /**
     * A single-target architecture packet: module={@code api}, role={@code role.service},
     * instability={@code 0.16666666666666666}, cyclic={@code false}, plus one {@code no-cycle} claim check on
     * {@code CLAIM_SUBJECT}. {@link ReviewFixtures#CLASS_IN_A} is the (snapshot-resolvable) target artifact.
     */
    private static io.effective.retrieval.core.api.model.review.ReviewPacket archPacket() {
        io.effective.retrieval.core.api.model.review.ArchitectureSection arch =
                new io.effective.retrieval.core.api.model.review.ArchitectureSection(
                        MODULE,
                        new io.effective.retrieval.core.api.model.review.ArchitectureSection.InstabilityFact(
                                INSTABILITY, 1, 5),
                        false, List.of(), false, null, ROLE);
        io.effective.retrieval.core.api.model.review.TargetReview review =
                new io.effective.retrieval.core.api.model.review.TargetReview(
                        ReviewFixtures.CLASS_IN_A, null, null, null, null, null, arch);
        io.effective.retrieval.core.api.model.review.ClaimCheck claim =
                new io.effective.retrieval.core.api.model.review.ClaimCheck("no-cycle", CLAIM_SUBJECT, "",
                        io.effective.retrieval.core.api.model.review.ClaimVerdict.CONFIRMED, List.of(), "");
        return packet(List.of(review), List.of(claim));
    }

    private static io.effective.retrieval.core.api.model.review.ReviewPacket packet(
            List<io.effective.retrieval.core.api.model.review.TargetReview> reviews,
            List<io.effective.retrieval.core.api.model.review.ClaimCheck> claims) {
        io.effective.retrieval.core.api.model.review.ReviewMeta meta =
                new io.effective.retrieval.core.api.model.review.ReviewMeta(null, "architecture-reviewer", null,
                        io.effective.retrieval.core.api.model.GenerationFreshnessState.CURRENT, List.of(),
                        List.of(), null, false, null, null, List.of());
        io.effective.retrieval.core.api.model.review.DeterministicZone zone =
                new io.effective.retrieval.core.api.model.review.DeterministicZone(null, "generation-review",
                        reviews, List.of(), claims);
        return new io.effective.retrieval.core.api.model.review.ReviewPacket(meta, zone);
    }

    @Test
    void stampsVerifiedPartialUnresolvedByCitedIds() {
        AdvisoryZone out = verifier.verify(raw(
                comment(ReviewFixtures.CLASS_IN_A, ReviewFixtures.CLASS_IN_C), // all real → VERIFIED
                comment(ReviewFixtures.CLASS_IN_A, "java.class:ghost"),        // mixed → PARTIAL
                comment("java.class:ghost")),                                  // none → UNRESOLVED
                graph(), EMPTY, VerifierReport.POLICY_ANNOTATE);
        assertThat(out.comments()).extracting(AdvisoryComment::grounding).containsExactly(
                GroundingStatus.VERIFIED, GroundingStatus.PARTIAL, GroundingStatus.UNRESOLVED);
        assertThat(out.comments().get(1).unresolvedIds()).containsExactly("java.class:ghost");
        assertThat(out.comments().get(2).unresolvedIds()).containsExactly("java.class:ghost");
    }

    @Test
    void emptyCitedIdsIsUnresolved() {
        AdvisoryZone out = verifier.verify(raw(comment()), graph(), EMPTY, VerifierReport.POLICY_ANNOTATE);
        assertThat(out.comments().get(0).grounding()).isEqualTo(GroundingStatus.UNRESOLVED);
    }

    @Test
    void verifierReportCountsAreExactUnderAnnotate() {
        AdvisoryZone out = verifier.verify(raw(
                comment(ReviewFixtures.CLASS_IN_A),
                comment(ReviewFixtures.CLASS_IN_A, "java.class:ghost"),
                comment("java.class:ghost")),
                graph(), EMPTY, VerifierReport.POLICY_ANNOTATE);
        VerifierReport r = out.verifierReport();
        assertThat(r.totalComments()).isEqualTo(3);
        assertThat(r.fullyGrounded()).isEqualTo(1);
        assertThat(r.withUnresolvedIds()).isEqualTo(2);
        assertThat(r.rejected()).isZero();
        assertThat(r.policy()).isEqualTo(VerifierReport.POLICY_ANNOTATE);
        assertThat(out.comments()).hasSize(3); // annotate keeps all
    }

    @Test
    void rejectPolicyDropsCommentsWithAnyUnresolvedId() {
        AdvisoryZone out = verifier.verify(raw(
                comment(ReviewFixtures.CLASS_IN_A),                     // kept
                comment(ReviewFixtures.CLASS_IN_A, "java.class:ghost"), // dropped (partial)
                comment("java.class:ghost")),                          // dropped (unresolved)
                graph(), EMPTY, VerifierReport.POLICY_REJECT);
        assertThat(out.comments()).hasSize(1);
        assertThat(out.comments().get(0).grounding()).isEqualTo(GroundingStatus.VERIFIED);
        VerifierReport r = out.verifierReport();
        assertThat(r.rejected()).isEqualTo(2);
        assertThat(r.policy()).isEqualTo(VerifierReport.POLICY_REJECT);
    }

    @Test
    void citedIdsAreTrimmedAndDeduplicatedBeforeClassifying() {
        AdvisoryZone out = verifier.verify(raw(
                comment(" " + ReviewFixtures.CLASS_IN_A + " ", ReviewFixtures.CLASS_IN_A)), // dup + spaces
                graph(), EMPTY, VerifierReport.POLICY_ANNOTATE);
        assertThat(out.comments().get(0).grounding()).isEqualTo(GroundingStatus.VERIFIED);
        assertThat(out.comments().get(0).citedIds()).containsExactly(ReviewFixtures.CLASS_IN_A);
    }

    @Test
    void rejectPolicyKeepsAllWhenEveryCommentIsVerified() {
        AdvisoryZone out = verifier.verify(raw(
                comment(ReviewFixtures.CLASS_IN_A),
                comment(ReviewFixtures.CLASS_IN_C)),
                graph(), EMPTY, VerifierReport.POLICY_REJECT);
        assertThat(out.comments()).hasSize(2);
        assertThat(out.verifierReport().rejected()).isZero();
        assertThat(out.verifierReport().fullyGrounded()).isEqualTo(2);
    }

    @Test
    void multipleUnresolvedIdsAreAllListedAsEvidence() {
        AdvisoryZone out = verifier.verify(raw(
                comment(ReviewFixtures.CLASS_IN_A, "java.class:ghost1", "java.class:ghost2")),
                graph(), EMPTY, VerifierReport.POLICY_ANNOTATE);
        assertThat(out.comments().get(0).grounding()).isEqualTo(GroundingStatus.PARTIAL);
        assertThat(out.comments().get(0).unresolvedIds())
                .containsExactlyInAnyOrder("java.class:ghost1", "java.class:ghost2");
    }

    @Test
    void provenanceAndDisclaimerArePreserved() {
        AdvisoryZone out = verifier.verify(raw(comment(ReviewFixtures.CLASS_IN_A)), graph(), EMPTY,
                VerifierReport.POLICY_ANNOTATE);
        assertThat(out.provenance()).isEqualTo(AdvisoryZone.PROVENANCE);
        assertThat(out.producedBy()).isEqualTo("model=stub");
        assertThat(out.disclaimer()).isEqualTo(AdvisoryZone.DISCLAIMER);
    }

    @Test
    void commentFieldsArePreservedThroughVerification() {
        AdvisoryZone out = verifier.verify(raw(
                new AdvisoryComment("maintainability", "warning", "extract method",
                        List.of(ReviewFixtures.CLASS_IN_A))),
                graph(), EMPTY, VerifierReport.POLICY_ANNOTATE);
        AdvisoryComment c = out.comments().get(0);
        assertThat(c.dimension()).isEqualTo("maintainability");
        assertThat(c.severity()).isEqualTo("warning");
        assertThat(c.message()).isEqualTo("extract method");
        assertThat(c.grounding()).isEqualTo(GroundingStatus.VERIFIED);
    }

    @Test
    void nullZoneReturnsNull() {
        assertThat(verifier.verify(null, graph(), EMPTY, VerifierReport.POLICY_ANNOTATE)).isNull();
    }

    // ---- Feature 223: fact grounding via the packet fact index ----

    @Test
    void moduleFactResolvesPrefixedAndBareForms() { // AC1
        PacketFactIndex index = PacketFactIndex.of(archPacket());
        AdvisoryZone out = verifier.verify(raw(
                comment("architecture:module:" + MODULE),
                comment("module:" + MODULE)),
                graph(), index, VerifierReport.POLICY_ANNOTATE);
        assertThat(out.comments()).extracting(AdvisoryComment::grounding)
                .containsExactly(GroundingStatus.VERIFIED, GroundingStatus.VERIFIED);
        assertThat(out.comments().get(0).unresolvedIds()).isEmpty();
        assertThat(out.comments().get(1).unresolvedIds()).isEmpty();
    }

    @Test
    void instabilityFactIsValueExact() { // AC2
        PacketFactIndex index = PacketFactIndex.of(archPacket());
        AdvisoryZone out = verifier.verify(raw(
                comment("architecture:instability:" + Double.toString(INSTABILITY)), // exact → VERIFIED
                comment("architecture:instability:0.17")),                           // wrong → UNRESOLVED
                graph(), index, VerifierReport.POLICY_ANNOTATE);
        assertThat(out.comments().get(0).grounding()).isEqualTo(GroundingStatus.VERIFIED);
        assertThat(out.comments().get(1).grounding()).isEqualTo(GroundingStatus.UNRESOLVED);
        assertThat(out.comments().get(1).unresolvedIds()).containsExactly("architecture:instability:0.17");
    }

    @Test
    void claimFactResolvesPrefixedAndBareFormsAndRejectsUnknown() { // AC3
        PacketFactIndex index = PacketFactIndex.of(archPacket());
        AdvisoryZone out = verifier.verify(raw(
                comment("claimChecks:no-cycle:" + CLAIM_SUBJECT),
                comment("claim:no-cycle:" + CLAIM_SUBJECT),
                comment("claimChecks:no-cycle:java.class:not.In.Packet")),
                graph(), index, VerifierReport.POLICY_ANNOTATE);
        assertThat(out.comments()).extracting(AdvisoryComment::grounding)
                .containsExactly(GroundingStatus.VERIFIED, GroundingStatus.VERIFIED, GroundingStatus.UNRESOLVED);
        assertThat(out.comments().get(2).unresolvedIds())
                .containsExactly("claimChecks:no-cycle:java.class:not.In.Packet");
    }

    @Test
    void mixedArtifactAndFactCitations() { // AC4
        PacketFactIndex index = PacketFactIndex.of(archPacket());
        AdvisoryZone out = verifier.verify(raw(
                comment(ReviewFixtures.CLASS_IN_A, "architecture:module:" + MODULE), // both resolve → VERIFIED
                comment("architecture:module:" + MODULE, "java.class:ghost")),       // fact + hallucinated
                graph(), index, VerifierReport.POLICY_ANNOTATE);
        assertThat(out.comments().get(0).grounding()).isEqualTo(GroundingStatus.VERIFIED);
        assertThat(out.comments().get(0).unresolvedIds()).isEmpty();
        assertThat(out.comments().get(1).grounding()).isEqualTo(GroundingStatus.PARTIAL);
        assertThat(out.comments().get(1).unresolvedIds()).containsExactly("java.class:ghost");
    }

    @Test
    void roleAndCyclicFactsResolve() { // AC5
        PacketFactIndex index = PacketFactIndex.of(archPacket());
        AdvisoryZone out = verifier.verify(raw(
                comment("role:" + ROLE),
                comment("architecture:role:" + ROLE),
                comment("cyclic:false"),  // packet cyclic == false
                comment("cyclic:true")),  // wrong boolean → does NOT resolve
                graph(), index, VerifierReport.POLICY_ANNOTATE);
        assertThat(out.comments()).extracting(AdvisoryComment::grounding).containsExactly(
                GroundingStatus.VERIFIED, GroundingStatus.VERIFIED, GroundingStatus.VERIFIED,
                GroundingStatus.UNRESOLVED);
        assertThat(out.comments().get(3).unresolvedIds()).containsExactly("cyclic:true");
    }

    @Test
    void bareTokenThatNamesNoModuleFactDoesNotResolve() { // AC6 (223) — superseded for fact tokens by 227
        PacketFactIndex index = PacketFactIndex.of(archPacket());
        // A bare token with no ':' and no '#' that is NOT a module fact stays UNRESOLVED (227 bare-module
        // resolution is uniqueness/fact-gated — it never grounds a non-fact token).
        AdvisoryZone out = verifier.verify(raw(comment("notamodule")),
                graph(), index, VerifierReport.POLICY_ANNOTATE);
        assertThat(out.comments().get(0).grounding()).isEqualTo(GroundingStatus.UNRESOLVED);
        assertThat(out.comments().get(0).unresolvedIds()).containsExactly("notamodule");
    }

    @Test
    void bareModuleTokenNamingARealFactResolvesViaNormalizer() { // 227 AC1 (was UNRESOLVED pre-227)
        PacketFactIndex index = PacketFactIndex.of(archPacket());
        AdvisoryZone out = verifier.verify(raw(comment(MODULE)), // bare "api" — module:api IS a fact now
                graph(), index, VerifierReport.POLICY_ANNOTATE);
        assertThat(out.comments().get(0).grounding()).isEqualTo(GroundingStatus.VERIFIED);
        assertThat(out.comments().get(0).citedIds()).containsExactly("module:" + MODULE);
        assertThat(out.comments().get(0).unresolvedIds()).isEmpty();
    }

    @Test
    void blankModuleAndRoleDoNotProduceDegenerateKeys() { // AC9
        io.effective.retrieval.core.api.model.review.ArchitectureSection arch =
                new io.effective.retrieval.core.api.model.review.ArchitectureSection(
                        "", null, false, List.of(), false, null, ""); // blank module + blank role
        io.effective.retrieval.core.api.model.review.TargetReview review =
                new io.effective.retrieval.core.api.model.review.TargetReview(
                        ReviewFixtures.CLASS_IN_A, null, null, null, null, null, arch);
        PacketFactIndex index = PacketFactIndex.of(packet(List.of(review), List.of()));
        AdvisoryZone out = verifier.verify(raw(
                comment("module:"),
                comment("architecture:module:"),
                comment("role:"),
                comment("architecture:role:")),
                graph(), index, VerifierReport.POLICY_ANNOTATE);
        assertThat(out.comments()).extracting(AdvisoryComment::grounding).containsExactly(
                GroundingStatus.UNRESOLVED, GroundingStatus.UNRESOLVED,
                GroundingStatus.UNRESOLVED, GroundingStatus.UNRESOLVED);
    }

    @Test
    void factGroundingIsDeterministicAcrossRuns() { // AC8
        PacketFactIndex index = PacketFactIndex.of(archPacket());
        AdvisoryZone zone = raw(
                comment("architecture:module:" + MODULE, "java.class:ghost"),
                comment("claim:no-cycle:" + CLAIM_SUBJECT));
        AdvisoryZone first = verifier.verify(zone, graph(), index, VerifierReport.POLICY_ANNOTATE);
        AdvisoryZone second = verifier.verify(zone, graph(), index, VerifierReport.POLICY_ANNOTATE);
        assertThat(second.comments()).isEqualTo(first.comments());
        assertThat(first.comments().get(0).unresolvedIds()).containsExactly("java.class:ghost");
    }

    @Test
    void emptyIndexFromArchitectureLessPacketIsByteIdenticalToPre223() { // AC7 (FR-007)
        PacketFactIndex empty = PacketFactIndex.of(packet(
                List.of(new io.effective.retrieval.core.api.model.review.TargetReview(
                        ReviewFixtures.CLASS_IN_A, null, null, null, null, null)), // no architecture section
                List.of()));
        AdvisoryZone withEmpty = verifier.verify(raw(
                comment("architecture:module:" + MODULE)), graph(), empty, VerifierReport.POLICY_ANNOTATE);
        AdvisoryZone withTrueEmpty = verifier.verify(raw(
                comment("architecture:module:" + MODULE)), graph(), EMPTY, VerifierReport.POLICY_ANNOTATE);
        assertThat(withEmpty.comments().get(0).grounding()).isEqualTo(GroundingStatus.UNRESOLVED);
        assertThat(withEmpty.comments()).isEqualTo(withTrueEmpty.comments());
    }
}
