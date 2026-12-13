package io.effective.retrieval.core.api.model.claims;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.effective.retrieval.core.api.model.claims.ClaimReference.Resolution;
import org.junit.jupiter.api.Test;

/**
 * Feature 321 (T039a / FR-017, FR-023) — the two records that carry the disclosure this surface's
 * safety argument rests on.
 *
 * <p><strong>{@link ClaimReference}</strong> evaluates an ambiguous reference existentially, which is
 * a knowing departure from {@code TargetResolver}'s "never an auto-pick". What makes that safe is not
 * the argument, it is that {@code resolution}, {@code candidatesTotal} and {@code resolvedId} are
 * always echoed — so the tests below are about the disclosure being present and honest, not about
 * the pick.
 *
 * <p><strong>{@link ClaimEvidence}</strong> has exactly two shapes and no third. The constructor
 * rejects a hybrid because a record carrying both a path and a "no source line" detail cannot be
 * rendered by a consumer without guessing which one to trust.
 */
class ClaimReferenceAndEvidenceTest {

    // ===== ClaimReference =====

    @Test
    void aReferenceWithoutANameIsNotAReference() {
        assertThatThrownBy(() -> ClaimReference.of(null)).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> ClaimReference.of("   "))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("must not be blank");
    }

    @Test
    void theNameIsTrimmedAndABlankKindHintIsAbsentRatherThanEmpty() {
        ClaimReference r = ClaimReference.of("  app.Svc  ", "   ");
        assertThat(r.ref()).isEqualTo("app.Svc");
        assertThat(r.kind())
                .describedAs("an empty-string kind hint would narrow resolution to nothing; absent is "
                        + "the only sane reading of a blank one")
                .isNull();
        assertThat(ClaimReference.of("app.Svc", "  java.class ").kind()).isEqualTo("java.class");
        assertThat(ClaimReference.of("app.Svc").kind()).isNull();
    }

    @Test
    void aNegativeCandidateCountIsRejected() {
        assertThatThrownBy(() -> new ClaimReference("x", null, Resolution.EXACT, -1, "id"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("candidatesTotal must be >= 0");
    }

    @Test
    void anInputSideReferenceCarriesNoResolutionAndIsNotYetResolved() {
        ClaimReference input = ClaimReference.of("app.Svc");
        assertThat(input.resolution()).isNull();
        assertThat(input.candidatesTotal()).isZero();
        assertThat(input.resolvedId()).isNull();
        assertThat(input.isResolved())
                .describedAs("un-evaluated must never read as resolved — that is the difference "
                        + "between 'not looked up yet' and 'looked up and found'")
                .isFalse();
    }

    @Test
    void resolutionDisclosureIsAttachedWithoutLosingTheCallersInput() {
        ClaimReference resolved = ClaimReference.of("Svc", "java.class")
                .resolvedAs(Resolution.AMBIGUOUS, 4, "java.class:a");
        assertThat(resolved.ref()).isEqualTo("Svc");
        assertThat(resolved.kind()).isEqualTo("java.class");
        assertThat(resolved.resolution()).isEqualTo(Resolution.AMBIGUOUS);
        assertThat(resolved.candidatesTotal()).isEqualTo(4);
        assertThat(resolved.resolvedId())
                .describedAs("on an existential positive this names WHICH candidate witnessed it")
                .isEqualTo("java.class:a");
        assertThat(resolved.isResolved()).isTrue();
    }

    @Test
    void onlyUnresolvedCountsAsNotResolved() {
        assertThat(ClaimReference.of("x").resolvedAs(Resolution.EXACT, 1, "id").isResolved()).isTrue();
        assertThat(ClaimReference.of("x").resolvedAs(Resolution.INFERRED, 1, "id").isResolved()).isTrue();
        assertThat(ClaimReference.of("x").resolvedAs(Resolution.AMBIGUOUS, 3, "id").isResolved()).isTrue();
        assertThat(ClaimReference.of("x").resolvedAs(Resolution.UNRESOLVED, 0, null).isResolved())
                .describedAs("drives SUBJECT_NOT_FOUND")
                .isFalse();
    }

    // ===== ClaimEvidence =====

    @Test
    void aSourceLocationCarriesAPathAndARange() {
        ClaimEvidence e = ClaimEvidence.source("java-source", "src/App.java", 10, 14);
        assertThat(e.structural()).isFalse();
        assertThat(e.producer()).isEqualTo("java-source");
        assertThat(e.sourcePath()).isEqualTo("src/App.java");
        assertThat(e.lineStart()).isEqualTo(10);
        assertThat(e.lineEnd()).isEqualTo(14);
        assertThat(e.detail()).isNull();
    }

    @Test
    void aStructuralMarkerSaysWhyThereIsNoSourceLine() {
        ClaimEvidence e = ClaimEvidence.structural("no link of type writes was extracted");
        assertThat(e.structural()).isTrue();
        assertThat(e.detail()).isEqualTo("no link of type writes was extracted");
        assertThat(e.sourcePath()).isNull();
        assertThat(e.lineStart()).isNull();
        assertThat(e.lineEnd()).isNull();
        assertThat(e.producer()).isNull();
    }

    @Test
    void aStructuralMarkerWithoutADetailIsRejected() {
        // A marker whose whole job is to say WHY there is no source line, that does not say why,
        // is worse than absent: it renders as evidence while carrying none.
        assertThatThrownBy(() -> ClaimEvidence.structural(null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("requires a detail");
        assertThatThrownBy(() -> ClaimEvidence.structural("  "))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("requires a detail");
    }

    @Test
    void theTwoShapesCannotBeMixed() {
        assertThatThrownBy(() -> new ClaimEvidence(true, null, "src/App.java", null, null, "why"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("must not carry a path or line range");
        assertThatThrownBy(() -> new ClaimEvidence(true, null, null, 1, null, "why"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("must not carry a path or line range");
        assertThatThrownBy(() -> new ClaimEvidence(true, null, null, null, 9, "why"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("must not carry a path or line range");
        assertThatThrownBy(() -> new ClaimEvidence(false, "p", "src/App.java", 1, 2, "why"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("must not carry a detail");
    }

    @Test
    void anIncompleteSourceLocationIsRejected() {
        assertThatThrownBy(() -> new ClaimEvidence(false, "p", null, 1, 2, null))
                .isInstanceOf(NullPointerException.class)
                .hasMessageContaining("sourcePath");
        assertThatThrownBy(() -> new ClaimEvidence(false, "p", "src/App.java", null, 2, null))
                .isInstanceOf(NullPointerException.class)
                .hasMessageContaining("lineStart");
        assertThatThrownBy(() -> new ClaimEvidence(false, "p", "src/App.java", 1, null, null))
                .isInstanceOf(NullPointerException.class)
                .hasMessageContaining("lineEnd");
        assertThatThrownBy(() -> ClaimEvidence.source("p", null, 1, 2))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("path is required");
        assertThatThrownBy(() -> ClaimEvidence.source("p", "  ", 1, 2))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("path is required");
    }

    @Test
    void anInvertedLineRangeIsRejectedButASingleLineIsNot() {
        assertThatThrownBy(() -> ClaimEvidence.source("p", "src/App.java", 9, 4))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("lineEnd must be >= lineStart");
        assertThat(ClaimEvidence.source("p", "src/App.java", 7, 7).lineEnd()).isEqualTo(7);
    }
}
