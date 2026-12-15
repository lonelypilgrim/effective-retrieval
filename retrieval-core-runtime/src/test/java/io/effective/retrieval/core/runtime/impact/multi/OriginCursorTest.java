package io.effective.retrieval.core.runtime.impact.multi;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Version two binds the whole analysis. Version one only triggers a restart. */
class OriginCursorTest {
    private static final String FP = "0123456789abcdef".repeat(4);
    private static final String OTHER_FP = "fedcba9876543210".repeat(4);

    @Test
    void legacyCursorsAreRecognizedButNeverResumed() {
        String old = base64("o1|0123456789abcdef|2");
        assertThat(OriginCursor.isMultiCursor(old)).isTrue();
        assertThat(OriginCursor.decode(old, FP)).isEqualTo(new OriginCursor.Decoded(0, true, false));
        for (String offset : List.of("0", "02", "2147483648", "-1")) {
            for (String header : List.of("o1|0123456789abcdef|", "o2|" + FP + "|")) {
                String token = base64(header + offset);
                assertThat(OriginCursor.isMultiCursor(token)).as(header + offset).isFalse();
                assertThat(OriginCursor.decode(token, FP)).isEqualTo(new OriginCursor.Decoded(0, false, true));
            }
        }
    }

    @Test
    void onlyCanonicalEncodingIsAccepted() {
        String padded = base64("o2|" + FP + "|11");
        assertThat(padded).endsWith("=");
        for (String bad : List.of(padded.replace("=", ""), padded + "=", "X".repeat(129),
                base64("o2|" + FP.toUpperCase(java.util.Locale.ROOT) + "|1"), base64("o2|" + FP + "|+1"))) {
            assertThat(OriginCursor.decode(bad, FP)).isEqualTo(new OriginCursor.Decoded(0, false, true));
            assertThat(OriginCursor.isMultiCursor(bad)).isFalse();
        }
    }

    @Test
    void theEncoderNeverMintsAnInvalidToken() {
        for (String bad : List.of("", "a".repeat(16), "z".repeat(64), "a".repeat(65))) {
            assertThatThrownBy(() -> OriginCursor.encode(bad, 1)).isInstanceOf(IllegalArgumentException.class);
        }
        assertThatThrownBy(() -> OriginCursor.encode(FP, 0)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> OriginCursor.encode(FP, -1)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void encodeIsTheBase64OfTheVersionedText() {
        String cursor = OriginCursor.encode(FP, 42);

        assertThat(cursor).isEqualTo(base64("o2|" + FP + "|42"));
        assertThat(text(cursor)).isEqualTo("o2|" + FP + "|42");
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 17, 999_999_999, Integer.MAX_VALUE})
    void aCursorDecodesToItsOffsetUnderTheSameFingerprint(int offset) {
        assertThat(OriginCursor.decode(OriginCursor.encode(FP, offset), FP))
                .isEqualTo(new OriginCursor.Decoded(offset, false, false));
    }

    @Test
    void aRealFingerprintRoundTripsThroughEncodeAndDecode() {
        String fingerprint = "ab".repeat(32);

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
        assertThat(OriginCursor.isMultiCursor(OriginCursor.encode(FP, 1))).isTrue();
        assertThat(OriginCursor.isMultiCursor(OriginCursor.encode(OTHER_FP, 123))).isTrue();
    }

    @Test
    void isMultiCursorRejectsSingleGarbageVersionedAndNullCursors() {
        assertThat(OriginCursor.isMultiCursor(null)).isFalse();
        assertThat(OriginCursor.isMultiCursor(base64("4"))).isFalse();
        assertThat(OriginCursor.isMultiCursor("%%not-base64%%")).isFalse();
        assertThat(OriginCursor.isMultiCursor(base64("o3|" + FP + "|4"))).isFalse();
        assertThat(OriginCursor.isMultiCursor(base64("o1|" + FP + "|-4"))).isFalse();
    }

    private static String base64(String text) {
        return Base64.getEncoder().encodeToString(text.getBytes(StandardCharsets.UTF_8));
    }

    private static String text(String cursor) {
        return new String(Base64.getDecoder().decode(cursor), StandardCharsets.UTF_8);
    }
}
