package io.effective.retrieval.core.api.model.review;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.effective.retrieval.core.api.contract.GenerationInfo;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.GenerationFreshnessState;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 212 (RC1a): construction, null-safety, defensive copy, factories, and constants for the
 * envelope records {@link ReviewBounds}, {@link ReviewDiagnostic}, {@link FollowUp},
 * {@link TargetReview}, {@link DeterministicZone}, {@link ReviewMeta}, and {@link ReviewPacket}.
 */
class ReviewEnvelopeModelTest {

    private static GenerationInfo generation() {
        return new GenerationInfo("art-1", "graph-1", "CURRENT", "phash", "pshash");
    }

    // ---- ReviewBounds -----------------------------------------------------

    @Test
    void reviewBoundsRoundTripsAllFields() {
        ReviewBounds b = new ReviewBounds(50, 25, 32768, 1234);
        assertThat(b.maxContextItems()).isEqualTo(50);
        assertThat(b.perSectionCap()).isEqualTo(25);
        assertThat(b.maxResponseSize()).isEqualTo(32768);
        assertThat(b.serializedByteSize()).isEqualTo(1234);
    }

    // ---- ReviewDiagnostic -------------------------------------------------

    @Test
    void reviewDiagnosticSeverityConstants() {
        assertThat(ReviewDiagnostic.INFO).isEqualTo("info");
        assertThat(ReviewDiagnostic.WARNING).isEqualTo("warning");
        assertThat(ReviewDiagnostic.ERROR).isEqualTo("error");
    }

    @Test
    void reviewDiagnosticInfoFactory() {
        ReviewDiagnostic d = ReviewDiagnostic.info("smells.detector_unavailable", "no detector");
        assertThat(d.code()).isEqualTo("smells.detector_unavailable");
        assertThat(d.message()).isEqualTo("no detector");
        assertThat(d.severity()).isEqualTo("info");
    }

    @Test
    void reviewDiagnosticWarningFactory() {
        ReviewDiagnostic d = ReviewDiagnostic.warning("target.ambiguous", "two hits");
        assertThat(d.code()).isEqualTo("target.ambiguous");
        assertThat(d.message()).isEqualTo("two hits");
        assertThat(d.severity()).isEqualTo("warning");
    }

    @Test
    void reviewDiagnosticErrorFactory() {
        ReviewDiagnostic d = ReviewDiagnostic.error("target.unresolved", "no hit");
        assertThat(d.code()).isEqualTo("target.unresolved");
        assertThat(d.message()).isEqualTo("no hit");
        assertThat(d.severity()).isEqualTo("error");
    }

    @Test
    void reviewDiagnosticTrimsCodeAndMessage() {
        ReviewDiagnostic d = new ReviewDiagnostic("  code  ", "  msg  ", "  warning  ");
        assertThat(d.code()).isEqualTo("code");
        assertThat(d.message()).isEqualTo("msg");
        assertThat(d.severity()).isEqualTo("warning");
    }

    @Test
    void reviewDiagnosticRejectsNullCode() {
        assertThatThrownBy(() -> new ReviewDiagnostic(null, "m", "info"))
                .isInstanceOf(NullPointerException.class)
                .hasMessageContaining("code");
    }

    @Test
    void reviewDiagnosticNullMessageBecomesEmpty() {
        ReviewDiagnostic d = new ReviewDiagnostic("code", null, "info");
        assertThat(d.message()).isEmpty();
    }

    @Test
    void reviewDiagnosticNullOrBlankSeverityDefaultsToInfo() {
        assertThat(new ReviewDiagnostic("code", "m", null).severity()).isEqualTo("info");
        assertThat(new ReviewDiagnostic("code", "m", "   ").severity()).isEqualTo("info");
    }

    // ---- FollowUp ---------------------------------------------------------

    @Test
    void followUpTrimsToolAndReasonAndCopiesArgs() {
        Map<String, Object> args = Map.of("artifactId", "a1", "hops", 2);
        FollowUp f = new FollowUp("  impact  ", args, "  see dependents  ");
        assertThat(f.tool()).isEqualTo("impact");
        assertThat(f.args()).containsAllEntriesOf(args);
        assertThat(f.reason()).isEqualTo("see dependents");
    }

    @Test
    void followUpNullsBecomeEmpty() {
        FollowUp f = new FollowUp(null, null, null);
        assertThat(f.tool()).isEmpty();
        assertThat(f.args()).isEmpty();
        assertThat(f.reason()).isEmpty();
    }

    @Test
    void followUpArgsAreDefensiveCopyAndUnmodifiable() {
        Map<String, Object> input = new LinkedHashMap<>();
        input.put("a", 1);
        FollowUp f = new FollowUp("impact", input, "r");
        input.put("b", 2);
        assertThat(f.args()).hasSize(1).containsEntry("a", 1);
        assertThatThrownBy(() -> f.args().put("c", 3))
                .isInstanceOf(UnsupportedOperationException.class);
    }

    // ---- TargetReview -----------------------------------------------------

    @Test
    void targetReviewTrimsArtifactIdAndAllowsNullSections() {
        TargetReview tr = new TargetReview("  a1  ", null, null, null, null, null);
        assertThat(tr.artifactId()).isEqualTo("a1");
        assertThat(tr.structure()).isNull();
        assertThat(tr.neighborhood()).isNull();
        assertThat(tr.impact()).isNull();
        assertThat(tr.coverage()).isNull();
        assertThat(tr.smells()).isNull();
    }

    @Test
    void targetReviewNullArtifactIdBecomesEmpty() {
        TargetReview tr = new TargetReview(null, null, null, null, null, null);
        assertThat(tr.artifactId()).isEmpty();
    }

    @Test
    void targetReviewRoundTripsPresentSections() {
        StructureRef s = new StructureRef("a1", "k", "q", "p", 1, List.of(), false, 0);
        SmellsSection smells = SmellsSection.unavailable();
        TargetReview tr = new TargetReview("a1", s, null, null, null, smells);
        assertThat(tr.structure()).isSameAs(s);
        assertThat(tr.smells()).isSameAs(smells);
    }

    // ---- DeterministicZone ------------------------------------------------

    @Test
    void deterministicZoneProvenanceConstant() {
        assertThat(DeterministicZone.PROVENANCE).isEqualTo("deterministic");
    }

    @Test
    void deterministicZoneBlankProvenanceDefaultsToConstant() {
        DeterministicZone z = new DeterministicZone("   ", "gen-1", List.of(), List.of());
        assertThat(z.provenance()).isEqualTo("deterministic");
    }

    @Test
    void deterministicZoneNullProvenanceDefaultsToConstant() {
        DeterministicZone z = new DeterministicZone(null, "gen-1", null, null);
        assertThat(z.provenance()).isEqualTo("deterministic");
        assertThat(z.producedBy()).isEqualTo("gen-1");
        assertThat(z.targets()).isEmpty();
        assertThat(z.followUp()).isEmpty();
    }

    @Test
    void deterministicZoneTrimsProducedByAndKeepsExplicitProvenance() {
        DeterministicZone z = new DeterministicZone("custom", "  gen-1  ", List.of(), List.of());
        assertThat(z.provenance()).isEqualTo("custom");
        assertThat(z.producedBy()).isEqualTo("gen-1");
    }

    @Test
    void deterministicZoneListsAreDefensiveCopiesAndUnmodifiable() {
        List<TargetReview> targets = new ArrayList<>();
        targets.add(new TargetReview("a1", null, null, null, null, null));
        List<FollowUp> follow = new ArrayList<>();
        follow.add(new FollowUp("impact", Map.of(), "r"));
        DeterministicZone z = new DeterministicZone("deterministic", "gen-1", targets, follow);
        targets.clear();
        follow.clear();
        assertThat(z.targets()).hasSize(1);
        assertThat(z.followUp()).hasSize(1);
        assertThatThrownBy(() -> z.targets().clear())
                .isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> z.followUp().clear())
                .isInstanceOf(UnsupportedOperationException.class);
    }

    // ---- ReviewMeta -------------------------------------------------------

    @Test
    void reviewMetaToolConstant() {
        assertThat(ReviewMeta.TOOL).isEqualTo("assemble_review_context");
    }

    @Test
    void reviewMetaBlankToolDefaultsToConstantAndDefaultsNullCollections() {
        ReviewMeta m = new ReviewMeta(
                "   ", null, generation(), GenerationFreshnessState.CURRENT,
                null, null, null, false, null, null, null);
        assertThat(m.tool()).isEqualTo("assemble_review_context");
        assertThat(m.role()).isEmpty();
        assertThat(m.resolvedTargets()).isEmpty();
        assertThat(m.unresolvedTargets()).isEmpty();
        assertThat(m.responseConfidence()).isEqualTo(Confidence.HEURISTIC);
        assertThat(m.diagnostics()).isEmpty();
        assertThat(m.cursor()).isNull();
        assertThat(m.bounds()).isNull();
    }

    @Test
    void reviewMetaRejectsNullFreshness() {
        assertThatThrownBy(() -> new ReviewMeta(
                "assemble_review_context", "code-reviewer", generation(), null,
                List.of(), List.of(), null, false, null, Confidence.EXACT, List.of()))
                .isInstanceOf(NullPointerException.class)
                .hasMessageContaining("freshness");
    }

    @Test
    void reviewMetaTrimsRoleAndRoundTripsScalarFields() {
        ReviewBounds bounds = new ReviewBounds(50, 25, 32768, 100);
        ReviewMeta m = new ReviewMeta(
                "assemble_review_context", "  code-reviewer  ", generation(),
                GenerationFreshnessState.STALE, List.of(), List.of(), bounds,
                true, "cursor-1", Confidence.EXACT, List.of());
        assertThat(m.role()).isEqualTo("code-reviewer");
        assertThat(m.freshness()).isEqualTo(GenerationFreshnessState.STALE);
        assertThat(m.bounds()).isSameAs(bounds);
        assertThat(m.truncated()).isTrue();
        assertThat(m.cursor()).isEqualTo("cursor-1");
        assertThat(m.responseConfidence()).isEqualTo(Confidence.EXACT);
    }

    @Test
    void reviewMetaNullResponseConfidenceDefaultsToHeuristic() {
        ReviewMeta m = new ReviewMeta(
                "assemble_review_context", "code-reviewer", generation(),
                GenerationFreshnessState.CURRENT, List.of(), List.of(), null,
                false, null, null, List.of());
        assertThat(m.responseConfidence()).isEqualTo(Confidence.HEURISTIC);
    }

    @Test
    void reviewMetaTargetAndDiagnosticListsAreDefensiveCopiesAndUnmodifiable() {
        ReviewTarget t = new ReviewTarget("io.Foo", TargetKind.NAME);
        List<ResolvedTarget> resolved = new ArrayList<>();
        resolved.add(ResolvedTarget.resolved(t, "a1", Resolution.EXACT));
        List<ResolvedTarget> unresolved = new ArrayList<>();
        unresolved.add(ResolvedTarget.unresolved(t));
        List<ReviewDiagnostic> diags = new ArrayList<>();
        diags.add(ReviewDiagnostic.info("freshness.not_indexed", "m"));

        ReviewMeta m = new ReviewMeta(
                "assemble_review_context", "code-reviewer", generation(),
                GenerationFreshnessState.CURRENT, resolved, unresolved, null,
                false, null, Confidence.EXACT, diags);

        resolved.clear();
        unresolved.clear();
        diags.clear();

        assertThat(m.resolvedTargets()).hasSize(1);
        assertThat(m.unresolvedTargets()).hasSize(1);
        assertThat(m.diagnostics()).hasSize(1);
        assertThatThrownBy(() -> m.resolvedTargets().clear())
                .isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> m.unresolvedTargets().clear())
                .isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> m.diagnostics().clear())
                .isInstanceOf(UnsupportedOperationException.class);
    }

    // ---- ReviewPacket -----------------------------------------------------

    @Test
    void reviewPacketRoundTripsMetaAndDeterministicZone() {
        ReviewMeta m = new ReviewMeta(
                "assemble_review_context", "code-reviewer", generation(),
                GenerationFreshnessState.CURRENT, List.of(), List.of(), null,
                false, null, Confidence.EXACT, List.of());
        DeterministicZone z = new DeterministicZone("deterministic", "gen-1", List.of(), List.of());
        ReviewPacket p = new ReviewPacket(m, z);
        assertThat(p.meta()).isSameAs(m);
        assertThat(p.deterministic()).isSameAs(z);
    }

    @Test
    void reviewPacketRejectsNullMeta() {
        DeterministicZone z = new DeterministicZone("deterministic", "gen-1", List.of(), List.of());
        assertThatThrownBy(() -> new ReviewPacket(null, z))
                .isInstanceOf(NullPointerException.class)
                .hasMessageContaining("meta");
    }

    @Test
    void reviewPacketRejectsNullDeterministicZone() {
        ReviewMeta m = new ReviewMeta(
                "assemble_review_context", "code-reviewer", generation(),
                GenerationFreshnessState.CURRENT, List.of(), List.of(), null,
                false, null, Confidence.EXACT, List.of());
        assertThatThrownBy(() -> new ReviewPacket(m, null))
                .isInstanceOf(NullPointerException.class)
                .hasMessageContaining("deterministic");
    }
}
