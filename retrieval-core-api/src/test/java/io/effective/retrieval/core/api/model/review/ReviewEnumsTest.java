package io.effective.retrieval.core.api.model.review;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Optional;
import org.junit.jupiter.api.Test;

/**
 * Feature 212 (RC1a): token/parse round-trips and verdict logic for the review enums
 * {@link ReviewRole}, {@link TargetKind}, and {@link Resolution}.
 */
class ReviewEnumsTest {

    // ---- ReviewRole -------------------------------------------------------

    @Test
    void reviewRoleExposesExactKebabTokens() {
        assertThat(ReviewRole.CODE_REVIEWER.token()).isEqualTo("code-reviewer");
        assertThat(ReviewRole.TEST_REVIEWER.token()).isEqualTo("test-reviewer");
        assertThat(ReviewRole.ARCHITECTURE_REVIEWER.token()).isEqualTo("architecture-reviewer");
    }

    @Test
    void reviewRoleFromTokenRoundTripsEveryValue() {
        for (ReviewRole role : ReviewRole.values()) {
            assertThat(ReviewRole.fromToken(role.token())).contains(role);
        }
    }

    @Test
    void reviewRoleFromTokenIsCaseInsensitiveAndTrimmed() {
        assertThat(ReviewRole.fromToken("  CODE-REVIEWER  ")).contains(ReviewRole.CODE_REVIEWER);
        assertThat(ReviewRole.fromToken("Test-Reviewer")).contains(ReviewRole.TEST_REVIEWER);
    }

    @Test
    void reviewRoleFromUnknownTokenIsEmpty() {
        assertThat(ReviewRole.fromToken("security-reviewer")).isEmpty();
    }

    @Test
    void reviewRoleFromNullTokenIsEmpty() {
        assertThat(ReviewRole.fromToken(null)).isEmpty();
    }

    @Test
    void reviewRoleFromBlankTokenIsEmpty() {
        assertThat(ReviewRole.fromToken("   ")).isEmpty();
    }

    // ---- TargetKind -------------------------------------------------------

    @Test
    void targetKindExposesExactCamelTokens() {
        assertThat(TargetKind.ARTIFACT_ID.token()).isEqualTo("artifactId");
        assertThat(TargetKind.PATH.token()).isEqualTo("path");
        assertThat(TargetKind.NAME.token()).isEqualTo("name");
    }

    @Test
    void targetKindFromTokenRoundTripsEveryValue() {
        for (TargetKind kind : TargetKind.values()) {
            assertThat(TargetKind.fromToken(kind.token())).contains(kind);
        }
    }

    @Test
    void targetKindFromTokenIsCaseInsensitiveAndTrimmed() {
        assertThat(TargetKind.fromToken("  ARTIFACTID  ")).contains(TargetKind.ARTIFACT_ID);
        assertThat(TargetKind.fromToken("Path")).contains(TargetKind.PATH);
    }

    @Test
    void targetKindFromUnknownTokenIsEmpty() {
        assertThat(TargetKind.fromToken("symbol")).isEmpty();
    }

    @Test
    void targetKindFromNullTokenIsEmpty() {
        assertThat(TargetKind.fromToken(null)).isEmpty();
    }

    // ---- Resolution -------------------------------------------------------

    @Test
    void resolutionIsResolvedTruthTable() {
        assertThat(Resolution.EXACT.isResolved()).isTrue();
        assertThat(Resolution.INFERRED.isResolved()).isTrue();
        assertThat(Resolution.AMBIGUOUS.isResolved()).isFalse();
        assertThat(Resolution.UNRESOLVED.isResolved()).isFalse();
    }

    @Test
    void resolutionHasExactlyFourVerdicts() {
        assertThat(Resolution.values())
                .containsExactly(
                        Resolution.EXACT,
                        Resolution.INFERRED,
                        Resolution.AMBIGUOUS,
                        Resolution.UNRESOLVED);
    }

    @Test
    void onlyExactAndInferredAreResolved() {
        Optional<Resolution> firstUnresolved =
                java.util.Arrays.stream(Resolution.values())
                        .filter(r -> !r.isResolved())
                        .findFirst();
        assertThat(firstUnresolved).contains(Resolution.AMBIGUOUS);
    }
}
