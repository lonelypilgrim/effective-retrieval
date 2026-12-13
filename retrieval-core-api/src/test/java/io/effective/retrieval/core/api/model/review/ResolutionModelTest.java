package io.effective.retrieval.core.api.model.review;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Feature 212 (RC1a): construction, null-safety, defensive copy, factories, and the candidate cap for
 * {@link Candidate} and {@link ResolvedTarget}.
 */
class ResolutionModelTest {

    private static ReviewTarget target() {
        return new ReviewTarget("io.Foo", TargetKind.NAME);
    }

    // ---- Candidate --------------------------------------------------------

    @Test
    void candidateTrimsStringsAndKeepsNullableLine() {
        Candidate c = new Candidate("  a1  ", "  java.class  ", "  io.Foo  ", "  src/Foo.java  ", 42);
        assertThat(c.artifactId()).isEqualTo("a1");
        assertThat(c.kind()).isEqualTo("java.class");
        assertThat(c.qualifiedName()).isEqualTo("io.Foo");
        assertThat(c.sourcePath()).isEqualTo("src/Foo.java");
        assertThat(c.line()).isEqualTo(42);
    }

    @Test
    void candidateNullStringsBecomeEmptyAndLineMayBeNull() {
        Candidate c = new Candidate(null, null, null, null, null);
        assertThat(c.artifactId()).isEmpty();
        assertThat(c.kind()).isEmpty();
        assertThat(c.qualifiedName()).isEmpty();
        assertThat(c.sourcePath()).isEmpty();
        assertThat(c.line()).isNull();
    }

    // ---- ResolvedTarget: cap & null-safety --------------------------------

    @Test
    void candidateCapValueIsTen() {
        assertThat(ResolvedTarget.CANDIDATE_CAP).isEqualTo(10);
    }

    @Test
    void resolvedTargetRejectsNullInput() {
        assertThatThrownBy(() -> new ResolvedTarget(null, "a1", Resolution.EXACT, List.of(), 0, 0))
                .isInstanceOf(NullPointerException.class)
                .hasMessageContaining("input");
    }

    @Test
    void resolvedTargetRejectsNullResolution() {
        assertThatThrownBy(() -> new ResolvedTarget(target(), "a1", null, List.of(), 0, 0))
                .isInstanceOf(NullPointerException.class)
                .hasMessageContaining("resolution");
    }

    @Test
    void resolvedTargetNullCandidatesBecomeEmpty() {
        ResolvedTarget t = new ResolvedTarget(target(), "a1", Resolution.EXACT, null, 0, 0);
        assertThat(t.candidates()).isEmpty();
    }

    @Test
    void resolvedTargetCandidatesAreDefensiveCopyAndUnmodifiable() {
        List<Candidate> input = new ArrayList<>();
        input.add(new Candidate("a1", "java.class", "io.Foo", "src/Foo.java", 1));
        ResolvedTarget t = new ResolvedTarget(target(), null, Resolution.AMBIGUOUS, input, 2, 12);
        input.add(new Candidate("a2", "java.class", "io.Bar", "src/Bar.java", 2));

        assertThat(t.candidates()).hasSize(1);
        assertThatThrownBy(() -> t.candidates().add(input.get(0)))
                .isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void resolvedTargetPreservesOmittedAndTotalCounts() {
        ResolvedTarget t = new ResolvedTarget(target(), null, Resolution.AMBIGUOUS, List.of(), 2, 12);
        assertThat(t.candidatesOmitted()).isEqualTo(2);
        assertThat(t.candidatesTotal()).isEqualTo(12);
    }

    // ---- ResolvedTarget: factories ----------------------------------------

    @Test
    void resolvedFactoryProducesResolvedVerdictWithNoCandidates() {
        ReviewTarget in = target();
        ResolvedTarget t = ResolvedTarget.resolved(in, "a1", Resolution.EXACT);
        assertThat(t.input()).isSameAs(in);
        assertThat(t.artifactId()).isEqualTo("a1");
        assertThat(t.resolution()).isEqualTo(Resolution.EXACT);
        assertThat(t.candidates()).isEmpty();
        assertThat(t.candidatesOmitted()).isZero();
        assertThat(t.candidatesTotal()).isZero();
    }

    @Test
    void resolvedFactoryAcceptsInferredResolution() {
        ResolvedTarget t = ResolvedTarget.resolved(target(), "a1", Resolution.INFERRED);
        assertThat(t.resolution()).isEqualTo(Resolution.INFERRED);
        assertThat(t.resolution().isResolved()).isTrue();
    }

    @Test
    void unresolvedFactoryProducesNullArtifactAndUnresolvedVerdict() {
        ReviewTarget in = target();
        ResolvedTarget t = ResolvedTarget.unresolved(in);
        assertThat(t.input()).isSameAs(in);
        assertThat(t.artifactId()).isNull();
        assertThat(t.resolution()).isEqualTo(Resolution.UNRESOLVED);
        assertThat(t.candidates()).isEmpty();
        assertThat(t.candidatesOmitted()).isZero();
        assertThat(t.candidatesTotal()).isZero();
    }
}
