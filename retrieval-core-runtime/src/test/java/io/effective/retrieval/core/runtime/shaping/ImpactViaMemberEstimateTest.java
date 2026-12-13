package io.effective.retrieval.core.runtime.shaping;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.ImpactHop;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Feature 411 (FR-013, plan-gate Critical): the size estimate that drives impact paging and
 * {@code pageInfo.byteEstimate} counts {@code viaMember} when a row carries it, and only then.
 */
class ImpactViaMemberEstimateTest {
    private static final ImpactHop LEGACY = new ImpactHop("art-9", "java.class", "Widget", 1, "calls",
            "src/W.java:L3", Confidence.EXACT);

    @Test
    void aRowWithoutAttributionKeepsTheLegacyEstimate() {
        ImpactHop explicitNull = new ImpactHop("art-9", "java.class", "Widget", 1, "calls", "src/W.java:L3",
                Confidence.EXACT, null);

        assertThat(ResponseEstimator.impactBytes(List.of(explicitNull))).isEqualTo(137);
        assertThat(ResponseEstimator.impactBytes(List.of(LEGACY))).isEqualTo(137);
    }

    @Test
    void attributionCostsItsKeyPlusItsValue() {
        String member = "java.method:p.Widget#render()";
        ImpactHop attributed = new ImpactHop("art-9", "java.class", "Widget", 1, "calls", "src/W.java:L3",
                Confidence.EXACT, member);

        // ,"viaMember":"<value>" -> 15 structural characters plus the value.
        assertThat(ResponseEstimator.impactBytes(List.of(attributed))).isEqualTo(137 + 15 + member.length());
    }

    @Test
    void anOversizedMemberIdIsChargedInFull() {
        String member = "java.method:p.Widget#" + "x".repeat(4_000) + "()";
        ImpactHop attributed = new ImpactHop("art-9", "java.class", "Widget", 1, "calls", "src/W.java:L3",
                Confidence.EXACT, member);

        assertThat(ResponseEstimator.impactBytes(List.of(LEGACY, attributed)))
                .isEqualTo(ResponseEstimator.impactBytes(List.of(LEGACY)) + 135 + 15 + member.length());
    }
}
