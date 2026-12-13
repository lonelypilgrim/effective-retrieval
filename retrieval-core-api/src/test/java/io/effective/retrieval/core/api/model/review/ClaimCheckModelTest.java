package io.effective.retrieval.core.api.model.review;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Feature 215 (RC2b): contract tests for the claimChecks record family + DeterministicZone back-compat. */
class ClaimCheckModelTest {

    @Test
    void claimTypeTokenRoundTrip() {
        assertThat(ClaimType.DEPENDS_ONLY_ON.token()).isEqualTo("depends-only-on");
        assertThat(ClaimType.fromToken("no-cycle")).contains(ClaimType.NO_CYCLE);
        assertThat(ClaimType.fromToken("LIVES-IN-LAYER")).contains(ClaimType.LIVES_IN_LAYER);
        assertThat(ClaimType.fromToken("bogus")).isEmpty();
        assertThat(ClaimType.fromToken(null)).isEmpty();
    }

    @Test
    void claimCheckCoercesNullsAndCopiesEvidence() {
        List<String> ev = new ArrayList<>(List.of("a", "b"));
        ClaimCheck c = new ClaimCheck("no-cycle", "java.class:X", null, ClaimVerdict.REFUTED, ev, "in a cycle");
        ev.add("c"); // mutate source
        assertThat(c.value()).isEmpty();
        assertThat(c.evidence()).containsExactly("a", "b"); // defensive copy
        assertThatThrownBy(() -> c.evidence().add("z")).isInstanceOf(UnsupportedOperationException.class);
        assertThat(c.verdict()).isEqualTo(ClaimVerdict.REFUTED);
        assertThat(c.reason()).isEqualTo("in a cycle");
    }

    @Test
    void claimInputTrimsValue() {
        ClaimInput in = new ClaimInput(ClaimType.LIVES_IN_LAYER,
                new ReviewTarget("java.class:X", TargetKind.ARTIFACT_ID), "  service  ");
        assertThat(in.value()).isEqualTo("service");
    }

    @Test
    void claimInputNullValueCoercesToEmpty() {
        ClaimInput in = new ClaimInput(ClaimType.NO_CYCLE,
                new ReviewTarget("java.class:X", TargetKind.ARTIFACT_ID), null);
        assertThat(in.value()).isEmpty();
        assertThat(in.type()).isEqualTo(ClaimType.NO_CYCLE);
        assertThat(in.subject().ref()).isEqualTo("java.class:X");
    }

    @Test
    void confirmedClaimMayCarryAnEmptyReason() {
        ClaimCheck c = new ClaimCheck("no-cycle", "s", "", ClaimVerdict.CONFIRMED, List.of("modA"), "");
        assertThat(c.verdict()).isEqualTo(ClaimVerdict.CONFIRMED);
        assertThat(c.reason()).isEmpty();
        assertThat(c.evidence()).containsExactly("modA");
    }

    @Test
    void claimVerdictHasThreeValues() {
        assertThat(ClaimVerdict.values()).containsExactly(
                ClaimVerdict.CONFIRMED, ClaimVerdict.REFUTED, ClaimVerdict.UNVERIFIABLE);
    }

    @Test
    void claimCheckCoercesNullTypeAndSubjectToEmpty() {
        ClaimCheck c = new ClaimCheck(null, null, null, ClaimVerdict.UNVERIFIABLE, null, null);
        assertThat(c.type()).isEmpty();
        assertThat(c.subject()).isEmpty();
        assertThat(c.evidence()).isEmpty();
        assertThat(c.reason()).isEmpty();
    }

    @Test
    void allClaimTypeTokensRoundTrip() {
        for (ClaimType t : ClaimType.values()) {
            assertThat(ClaimType.fromToken(t.token())).contains(t);
        }
        assertThat(ClaimType.fromToken("  ")).isEmpty();
    }

    @Test
    void deterministicZoneBackCompatCtorDefaultsClaimChecksEmpty() {
        DeterministicZone four = new DeterministicZone("deterministic", "g", List.of(), List.of());
        assertThat(four.claimChecks()).isEmpty();
        ClaimCheck c = new ClaimCheck("no-cycle", "s", "", ClaimVerdict.CONFIRMED, List.of(), "");
        DeterministicZone five = new DeterministicZone("deterministic", "g", List.of(), List.of(), List.of(c));
        assertThat(five.claimChecks()).containsExactly(c);
    }
}
