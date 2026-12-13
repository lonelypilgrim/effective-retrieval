package io.effective.retrieval.core.api.model;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.api.Test;

/**
 * Feature 411 (FR-007, data-model): {@code ImpactHop.viaMember} names the declared member of a
 * rolled-up type origin through which a hop was reached. It is absent ({@code null}) for a hop reached
 * through the origin itself, so every pre-feature construction site keeps its bytes.
 */
class ImpactHopViaMemberTest {
    private static final String MEMBER = "java.method:p.T#a()";

    @Test
    void canonicalConstructorKeepsTheMemberId() {
        ImpactHop hop = new ImpactHop("java.method:p.C#use()", "java.method", "use", 1, "calls", null,
                Confidence.EXACT, MEMBER);

        assertThat(hop.viaMember()).isEqualTo(MEMBER);
        assertThat(hop.linkType()).isEqualTo("calls");
        assertThat(hop.confidence()).isEqualTo(Confidence.EXACT);
    }

    @Test
    void canonicalConstructorTrimsTheMemberId() {
        ImpactHop hop = new ImpactHop("java.method:p.C#use()", "", "", 1, "calls", null, Confidence.EXACT,
                "  " + MEMBER + " ");

        assertThat(hop.viaMember()).isEqualTo(MEMBER);
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", "   "})
    void blankOrNullMemberMeansReachedThroughTheOrigin(String viaMember) {
        ImpactHop hop = new ImpactHop("java.class:p.S", "", "", 1, "extends", null, Confidence.EXACT, viaMember);

        assertThat(hop.viaMember()).isNull();
    }

    @Test
    void legacyConstructorsCarryNoMember() {
        ImpactHop seven = new ImpactHop("java.class:p.S", "java.class", "S", 1, "extends", "S.java:L1-L2",
                Confidence.EXACT);
        ImpactHop six = new ImpactHop("java.class:p.S", "java.class", "S", 1, "extends", "S.java:L1-L2");

        assertThat(seven.viaMember()).isNull();
        assertThat(six.viaMember()).isNull();
        assertThat(seven).isEqualTo(new ImpactHop("java.class:p.S", "java.class", "S", 1, "extends",
                "S.java:L1-L2", Confidence.EXACT, null));
    }

    @Test
    void hopsThatDifferOnlyInTheirMemberAreDifferentFacts() {
        ImpactHop viaA = new ImpactHop("java.method:p.C#use()", "", "", 1, "calls", null, Confidence.EXACT,
                MEMBER);
        ImpactHop viaB = new ImpactHop("java.method:p.C#use()", "", "", 1, "calls", null, Confidence.EXACT,
                "java.method:p.T#b()");
        ImpactHop viaOrigin = new ImpactHop("java.method:p.C#use()", "", "", 1, "calls", null,
                Confidence.EXACT);

        assertThat(viaA).isNotEqualTo(viaB);
        assertThat(viaA).isNotEqualTo(viaOrigin);
        assertThat(viaA).isEqualTo(new ImpactHop("java.method:p.C#use()", "", "", 1, "calls", null,
                Confidence.EXACT, MEMBER));
    }
}
