package io.effective.retrieval.core.runtime.impact.multi;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Feature 531 (FR-016, plan D7): the multi-origin cursor is {@code base64("o1|" + fp16 + "|" + offset)}; it decodes to
 * its offset only under the same fingerprint, names a mismatch for another set or a single-origin cursor, and is
 * invalid otherwise.
 */
class OriginCursorTest {

    private static final String A = "java.method:p.T#a()";
    private static final String B = "java.method:p.T#b()";
    private static final String FP = "0123456789abcdef";
    private static final String OTHER_FP = "fedcba9876543210";

    @Test
    void theFingerprintIsTheFirstSixteenHexOfSha256OverTheNewlineJoinedIds() {
        assertThat(OriginCursor.fingerprint(List.of())).isEqualTo("e3b0c44298fc1c14");
        assertThat(OriginCursor.fingerprint(List.of(A))).isEqualTo("c630441267063b0b");
        assertThat(OriginCursor.fingerprint(List.of(A, B))).isEqualTo("48f985deb64bf772");
    }

    @Test
    void theFingerprintReadsTheListInTheOrderGivenSoCallersMustSortIt() {
        assertThat(OriginCursor.fingerprint(List.of(B, A))).isEqualTo("add409d2c42f464f");
        assertThat(OriginCursor.fingerprint(List.of(B, A))).isNotEqualTo(OriginCursor.fingerprint(List.of(A, B)));
    }

    @Test
    void theFingerprintSeparatesIdsSoConcatenationsDoNotCollide() {
        assertThat(OriginCursor.fingerprint(List.of("ab"))).isNotEqualTo(OriginCursor.fingerprint(List.of("a", "b")));
        assertThat(OriginCursor.fingerprint(List.of(A, B, "java.method:p.T#c()")))
                .isNotEqualTo(OriginCursor.fingerprint(List.of(A, B)));
    }

    @Test
    void encodeIsTheBase64OfTheVersionedText() {
        String cursor = OriginCursor.encode(FP, 42);

        assertThat(cursor).isEqualTo("bzF8MDEyMzQ1Njc4OWFiY2RlZnw0Mg==");
        assertThat(text(cursor)).isEqualTo("o1|" + FP + "|42");
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 1, 17, 999_999_999})
    void aCursorDecodesToItsOffsetUnderTheSameFingerprint(int offset) {
        assertThat(OriginCursor.decode(OriginCursor.encode(FP, offset), FP))
                .isEqualTo(new OriginCursor.Decoded(offset, false, false));
    }

    @Test
    void aRealFingerprintRoundTripsThroughEncodeAndDecode() {
        String fingerprint = OriginCursor.fingerprint(List.of(A, B));

        assertThat(OriginCursor.decode(OriginCursor.encode(fingerprint, 5), fingerprint))
                .isEqualTo(new OriginCursor.Decoded(5, false, false));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", " ", "\t\n"})
    void aBlankCursorIsPageOneWithNoFlag(String cursor) {
        assertThat(OriginCursor.decode(cursor, FP)).isEqualTo(new OriginCursor.Decoded(0, false, false));
    }

    @Test
    void aNullCursorIsPageOneWithNoFlag() {
        assertThat(OriginCursor.decode(null, FP)).isEqualTo(new OriginCursor.Decoded(0, false, false));
    }

    @Test
    void aCursorFromAnotherOriginSetIsAMismatchServingPageOne() {
        assertThat(OriginCursor.decode(OriginCursor.encode(OTHER_FP, 8), FP))
                .isEqualTo(new OriginCursor.Decoded(0, true, false));
    }

    @Test
    void aSingleOriginCursorIsAMismatchNotInvalid() {
        assertThat(OriginCursor.decode(base64("17"), FP)).isEqualTo(new OriginCursor.Decoded(0, true, false));
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "o2|0123456789abcdef|3",
        "o1|0123456789abcdef|-1",
        "o1|0123456789ABCDEF|3",
        "o1|0123456789abcde|3",
        "o1|0123456789abcdef0|3",
        "o1|0123456789abcdef|",
        "o1|0123456789abcdef|3|x",
        "o1|0123456789abcdef|3 ",
        "o1|0123456789abcdef|1000000000",
        "-4",
        "1234567890",
        "page-2"
    })
    void aDecodableTextOfNoKnownShapeIsInvalid(String text) {
        assertThat(OriginCursor.decode(base64(text), FP)).isEqualTo(new OriginCursor.Decoded(0, false, true));
    }

    @ParameterizedTest
    @ValueSource(strings = {"%%not-base64%%", "a", "b-_x"})
    void aCursorThatIsNotBase64IsInvalid(String cursor) {
        assertThat(OriginCursor.decode(cursor, FP)).isEqualTo(new OriginCursor.Decoded(0, false, true));
    }

    @Test
    void isMultiCursorAcceptsAnyWellFormedMultiCursorWhateverItsFingerprint() {
        assertThat(OriginCursor.isMultiCursor(OriginCursor.encode(FP, 0))).isTrue();
        assertThat(OriginCursor.isMultiCursor(OriginCursor.encode(OTHER_FP, 123))).isTrue();
    }

    @Test
    void isMultiCursorRejectsSingleGarbageVersionedAndNullCursors() {
        assertThat(OriginCursor.isMultiCursor(null)).isFalse();
        assertThat(OriginCursor.isMultiCursor(base64("4"))).isFalse();
        assertThat(OriginCursor.isMultiCursor("%%not-base64%%")).isFalse();
        assertThat(OriginCursor.isMultiCursor(base64("o2|" + FP + "|4"))).isFalse();
        assertThat(OriginCursor.isMultiCursor(base64("o1|" + FP + "|-4"))).isFalse();
    }

    private static String base64(String text) {
        return Base64.getEncoder().encodeToString(text.getBytes(StandardCharsets.UTF_8));
    }

    private static String text(String cursor) {
        return new String(Base64.getDecoder().decode(cursor), StandardCharsets.UTF_8);
    }
}
