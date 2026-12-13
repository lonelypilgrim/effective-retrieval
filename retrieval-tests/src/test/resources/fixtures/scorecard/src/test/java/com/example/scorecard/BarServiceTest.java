package com.example.scorecard;

import org.junit.jupiter.api.Test;

/**
 * Feature 121 scorecard fixture — the BOTH-naming-AND-call coverage subject (T001 c2 / I1).
 *
 * <p>By naming convention this BDD test resolves to the {@link BarService} {@code java.class}
 * (a {@code naming-only} {@code tests} link). Its {@code shouldChargeAndName} body CALLS
 * {@link PaymentService#charge()} (real {@code calls} evidence via the test's java.method sibling).
 * Because the call target ({@code PaymentService.charge}) differs from the named target
 * ({@code BarService} class), BOTH a naming-only entry AND a call-evidence entry survive on the SAME
 * {@code covers} subject — so {@code callEvidenceCount} and {@code namingOnlyCount} are both non-zero,
 * making the strict inequality and the call-evidence-vs-naming ratio non-vacuous (I1).
 */
class BarServiceTest {

    @Test
    void shouldChargeAndName() {
        PaymentService payment = new PaymentService();
        String result = payment.charge();
        org.junit.jupiter.api.Assertions.assertEquals("charged", result);
    }
}
