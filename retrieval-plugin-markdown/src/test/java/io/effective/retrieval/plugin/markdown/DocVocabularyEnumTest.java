package io.effective.retrieval.plugin.markdown;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/**
 * Enum vocabulary coverage for {@link DocKind}/{@link DocStatus}: the exact string values (the
 * cross-plugin forward-vocabulary contract), case-insensitive tolerant parse, unknown handling, and
 * {@code isKnown}. These values are load-bearing — they are written verbatim to served artifacts and
 * must equal the feature-160 constants.
 */
class DocVocabularyEnumTest {

    @Test
    void docKindStringValuesAreTheForwardVocabulary() {
        assertThat(DocKind.JAVADOC.value()).isEqualTo("javadoc");
        assertThat(DocKind.GUIDE.value()).isEqualTo("guide");
        assertThat(DocKind.ADR.value()).isEqualTo("adr");
        assertThat(DocKind.README.value()).isEqualTo("readme");
        assertThat(DocKind.SPEC.value()).isEqualTo("spec");
        assertThat(DocKind.CHANGELOG.value()).isEqualTo("changelog");
        assertThat(DocKind.PROPOSAL.value()).isEqualTo("proposal");
        assertThat(DocKind.RESEARCH.value()).isEqualTo("research");
        assertThat(DocKind.WIKI.value()).isEqualTo("wiki");
        assertThat(DocKind.UNKNOWN.value()).isEqualTo("unknown");
    }

    @Test
    void docStatusStringValuesAreTheForwardVocabulary() {
        assertThat(DocStatus.ACTIVE.value()).isEqualTo("active");
        assertThat(DocStatus.DRAFT.value()).isEqualTo("draft");
        assertThat(DocStatus.ACCEPTED.value()).isEqualTo("accepted");
        assertThat(DocStatus.REJECTED.value()).isEqualTo("rejected");
        assertThat(DocStatus.PROPOSED.value()).isEqualTo("proposed");
        assertThat(DocStatus.SUPERSEDED.value()).isEqualTo("superseded");
        assertThat(DocStatus.DEPRECATED.value()).isEqualTo("deprecated");
        assertThat(DocStatus.ARCHIVED.value()).isEqualTo("archived");
    }

    @Test
    void docKindFromStringIsCaseInsensitiveAndTolerant() {
        assertThat(DocKind.fromString("ADR")).isEqualTo(DocKind.ADR);
        assertThat(DocKind.fromString("  guide  ")).isEqualTo(DocKind.GUIDE);
        assertThat(DocKind.fromString("Readme")).isEqualTo(DocKind.README);
        assertThat(DocKind.fromString("videoguide")).isEqualTo(DocKind.UNKNOWN);
        assertThat(DocKind.fromString(null)).isEqualTo(DocKind.UNKNOWN);
        assertThat(DocKind.fromString("")).isEqualTo(DocKind.UNKNOWN);
    }

    @Test
    void docStatusFromStringFoldsUnknownToActive() {
        assertThat(DocStatus.fromString("ACCEPTED")).isEqualTo(DocStatus.ACCEPTED);
        assertThat(DocStatus.fromString("  superseded ")).isEqualTo(DocStatus.SUPERSEDED);
        assertThat(DocStatus.fromString("wip")).isEqualTo(DocStatus.ACTIVE); // unknown → active
        assertThat(DocStatus.fromString(null)).isEqualTo(DocStatus.ACTIVE);
        assertThat(DocStatus.fromString("")).isEqualTo(DocStatus.ACTIVE);
    }

    @Test
    void isKnownReflectsRecognition() {
        assertThat(DocKind.isKnown("adr")).isTrue();
        assertThat(DocKind.isKnown("ADR")).isTrue();
        assertThat(DocKind.isKnown("videoguide")).isFalse();
        assertThat(DocKind.isKnown(null)).isFalse();
        assertThat(DocStatus.isKnown("accepted")).isTrue();
        assertThat(DocStatus.isKnown("wip")).isFalse();
        assertThat(DocStatus.isKnown(null)).isFalse();
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {
            "javadoc", "guide", "adr", "readme", "spec", "changelog", "proposal", "research", "wiki"})
    void everyKnownDocKindRoundTripsThroughFromString(String value) {
        assertThat(DocKind.fromString(value).value()).isEqualTo(value);
        assertThat(DocKind.isKnown(value)).isTrue();
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {
            "active", "draft", "accepted", "rejected", "proposed", "superseded", "deprecated", "archived"})
    void everyKnownDocStatusRoundTripsThroughFromString(String value) {
        assertThat(DocStatus.fromString(value).value()).isEqualTo(value);
        assertThat(DocStatus.isKnown(value)).isTrue();
    }

    @Test
    void docKindHasExactlyTenValuesAndDocStatusEight() {
        assertThat(DocKind.values()).hasSize(10);
        assertThat(DocStatus.values()).hasSize(8);
        assertThat(DocTrust.values()).hasSize(9);
    }

    @Test
    void docTrustOrderingIsTheNormativeV1Ordering() {
        assertThat(java.util.Arrays.stream(DocTrust.values()).map(Enum::name).toList())
                .containsExactly("AUTHORITATIVE", "VERIFIED", "DECIDED", "INFORMATIONAL", "PROPOSED",
                        "RESEARCH", "HISTORICAL", "SUPERSEDED", "ARCHIVED");
    }
}
