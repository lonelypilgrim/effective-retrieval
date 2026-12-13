package io.effective.retrieval.core.api.model.review;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Feature 216 (RC3): contract tests for the advisory-zone record family + additive packet/execution ctors. */
class AdvisoryModelTest {

    @Test
    void reviewPacketBackCompatTwoArgCtorLeavesAdvisoryNull() {
        DeterministicZone zone = new DeterministicZone("deterministic", "g", List.of(), List.of());
        ReviewMeta meta = sampleMeta();
        ReviewPacket two = new ReviewPacket(meta, zone);
        assertThat(two.advisory()).isNull();
        AdvisoryZone a = new AdvisoryZone(AdvisoryZone.PROVENANCE, "k", List.of(), null, "d", false, 0);
        ReviewPacket three = new ReviewPacket(meta, zone, a);
        assertThat(three.advisory()).isSameAs(a);
    }

    @Test
    void reviewExecutionBackCompatThreeArgDefaultsPolicy() {
        // Feature 240: the default verifier policy is now reject (was annotate-and-downgrade).
        ReviewExecution three = new ReviewExecution("advisory", "local", List.of());
        assertThat(three.policy()).isEqualTo(VerifierReport.POLICY_REJECT);
        ReviewExecution explicit = new ReviewExecution("advisory", "local", List.of(),
                VerifierReport.POLICY_ANNOTATE);
        assertThat(explicit.policy()).isEqualTo("annotate-and-downgrade"); // opt-in escape hatch preserved
        assertThat(ReviewExecution.defaults().policy()).isEqualTo(VerifierReport.POLICY_REJECT);
    }

    @Test
    void advisoryCommentCoercesNullsAndCopiesLists() {
        List<String> ids = new ArrayList<>(List.of("a"));
        AdvisoryComment c = new AdvisoryComment("dim", "sev", "msg", ids);
        ids.add("b");
        assertThat(c.citedIds()).containsExactly("a"); // defensive copy
        assertThat(c.grounding()).isEqualTo(GroundingStatus.UNRESOLVED); // 4-arg default
        assertThat(c.unresolvedIds()).isEmpty();
        assertThatThrownBy(() -> c.citedIds().add("z")).isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void advisoryZoneDefaultsProvenanceAndDisclaimer() {
        AdvisoryZone a = new AdvisoryZone(null, null, null, null, null, false, 0);
        assertThat(a.provenance()).isEqualTo(AdvisoryZone.PROVENANCE);
        assertThat(a.disclaimer()).isEqualTo(AdvisoryZone.DISCLAIMER);
        assertThat(a.comments()).isEmpty();
    }

    @Test
    void verifierReportDefaultsPolicyAndGroundingStatusHasThreeValues() {
        assertThat(new VerifierReport(0, 0, 0, 0, null).policy()).isEqualTo(VerifierReport.POLICY_ANNOTATE);
        assertThat(GroundingStatus.values()).containsExactly(
                GroundingStatus.VERIFIED, GroundingStatus.PARTIAL, GroundingStatus.UNRESOLVED);
    }

    @Test
    void reviewExecutorConfigDisabledDefault() {
        ReviewExecutorConfig c = ReviewExecutorConfig.disabled();
        assertThat(c.enabled()).isFalse();
        assertThat(c.temperature()).isEqualTo(0.0);
        assertThat(c.dimensions()).isEmpty();
    }

    @Test
    void reviewExecutorConfigRoundTripsCustomValues() {
        ReviewExecutorConfig c = new ReviewExecutorConfig(true, "http://h/", "mdl", 0.0, 30,
                List.of("correctness"));
        assertThat(c.enabled()).isTrue();
        assertThat(c.baseUrl()).isEqualTo("http://h/");
        assertThat(c.model()).isEqualTo("mdl");
        assertThat(c.timeoutSeconds()).isEqualTo(30);
        assertThat(c.dimensions()).containsExactly("correctness");
    }

    @Test
    void advisoryCommentSixArgKeepsExplicitGroundingAndUnresolved() {
        AdvisoryComment c = new AdvisoryComment("d", "warning", "m", List.of("a", "b"),
                GroundingStatus.PARTIAL, List.of("b"));
        assertThat(c.grounding()).isEqualTo(GroundingStatus.PARTIAL);
        assertThat(c.citedIds()).containsExactly("a", "b");
        assertThat(c.unresolvedIds()).containsExactly("b");
    }

    @Test
    void advisoryZonePreservesCommentsAndReportAndFlags() {
        AdvisoryComment c = new AdvisoryComment("d", "info", "m", List.of("a"));
        VerifierReport r = new VerifierReport(1, 1, 0, 0, "annotate-and-downgrade");
        AdvisoryZone z = new AdvisoryZone("llm-advisory", "k", List.of(c), r, "disc", true, 4);
        assertThat(z.comments()).containsExactly(c);
        assertThat(z.verifierReport()).isEqualTo(r);
        assertThat(z.truncated()).isTrue();
        assertThat(z.omittedCount()).isEqualTo(4);
        assertThat(z.disclaimer()).isEqualTo("disc");
    }

    @Test
    void reviewExecutionFullCtorRoundTripsModeBackendDimensionsPolicy() {
        ReviewExecution e = new ReviewExecution("advisory", "local", List.of("correctness", "security"),
                "reject");
        assertThat(e.mode()).isEqualTo("advisory");
        assertThat(e.backend()).isEqualTo("local");
        assertThat(e.dimensions()).containsExactly("correctness", "security");
        assertThat(e.policy()).isEqualTo("reject");
    }

    @Test
    void reviewExecutionBlankModeAndBackendCoerceToDefaults() {
        ReviewExecution e = new ReviewExecution("  ", "  ", null, "  ");
        assertThat(e.mode()).isEqualTo(ReviewExecution.MODE_PACKET_ONLY);
        assertThat(e.backend()).isEqualTo("local");
        assertThat(e.policy()).isEqualTo(VerifierReport.POLICY_REJECT); // feature 240: blank policy → reject default
        assertThat(e.dimensions()).isEmpty();
    }

    @Test
    void reviewExecutorConfigDimensionsAreDefensivelyCopied() {
        List<String> dims = new ArrayList<>(List.of("a"));
        ReviewExecutorConfig c = new ReviewExecutorConfig(true, "u", "m", 0.0, 5, dims);
        dims.add("b");
        assertThat(c.dimensions()).containsExactly("a");
    }

    @Test
    void advisoryZoneCommentsAreUnmodifiable() {
        AdvisoryZone z = new AdvisoryZone("llm-advisory", "k",
                List.of(new AdvisoryComment("d", "info", "m", List.of())), null, "x", false, 0);
        assertThatThrownBy(() -> z.comments().add(null)).isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void verifierReportExposesAllCounts() {
        VerifierReport r = new VerifierReport(5, 3, 2, 1, "reject");
        assertThat(r.totalComments()).isEqualTo(5);
        assertThat(r.fullyGrounded()).isEqualTo(3);
        assertThat(r.withUnresolvedIds()).isEqualTo(2);
        assertThat(r.rejected()).isEqualTo(1);
        assertThat(r.policy()).isEqualTo("reject");
    }

    private static ReviewMeta sampleMeta() {
        return new ReviewMeta(ReviewMeta.TOOL, "code-reviewer",
                new io.effective.retrieval.core.api.contract.GenerationInfo("a", "g", "CURRENT", "", ""),
                io.effective.retrieval.core.api.model.GenerationFreshnessState.CURRENT,
                List.of(), List.of(), new ReviewBounds(50, 25, 32768, 0), false, null,
                io.effective.retrieval.core.api.model.Confidence.EXACT, List.of());
    }
}
