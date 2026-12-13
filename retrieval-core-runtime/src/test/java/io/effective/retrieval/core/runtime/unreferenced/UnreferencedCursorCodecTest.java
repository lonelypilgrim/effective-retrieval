package io.effective.retrieval.core.runtime.unreferenced;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import org.junit.jupiter.api.Test;

/**
 * Feature 191 (D5/FR-011) — codec classification: round-trip; blank = first page; malformed (bad
 * base64 / wrong field count / wrong version / checksum tamper) = INVALID; well-formed under another
 * generation key = STALE. Stale and invalid are DISTINCT classifications (ADJ-1 hard-reject codes).
 */
class UnreferencedCursorCodecTest {

    private static final String GEN = "art-1:graph-1";

    @Test
    void roundTripResumesAfterTheEncodedArtifactId() {
        String token = UnreferencedCursorCodec.encode(GEN, "java.method:com.example.A#a()");

        UnreferencedCursorCodec.DecodeResult result = UnreferencedCursorCodec.decode(token, GEN);

        assertThat(result.invalid()).isFalse();
        assertThat(result.stale()).isFalse();
        assertThat(result.lastEmittedArtifactId()).isEqualTo("java.method:com.example.A#a()");
    }

    @Test
    void blankAndNullCursorsAreTheFirstPage() {
        for (String cursor : new String[] {null, "", "   "}) {
            UnreferencedCursorCodec.DecodeResult result = UnreferencedCursorCodec.decode(cursor, GEN);
            assertThat(result.invalid()).isFalse();
            assertThat(result.stale()).isFalse();
            assertThat(result.lastEmittedArtifactId()).isNull();
        }
    }

    @Test
    void differentGenerationKeyIsStaleNotInvalid() {
        String token = UnreferencedCursorCodec.encode(GEN, "java.method:com.example.A#a()");

        UnreferencedCursorCodec.DecodeResult result =
                UnreferencedCursorCodec.decode(token, "art-2:graph-2");

        assertThat(result.stale()).isTrue();
        assertThat(result.invalid()).isFalse();
        assertThat(result.lastEmittedArtifactId()).isNull(); // never a partial resume position.
    }

    @Test
    void garbageBase64IsInvalidNotStale() {
        UnreferencedCursorCodec.DecodeResult result =
                UnreferencedCursorCodec.decode("%%%not-base64%%%", GEN);

        assertThat(result.invalid()).isTrue();
        assertThat(result.stale()).isFalse();
    }

    @Test
    void wrongFieldCountIsInvalid() {
        String token = Base64.getUrlEncoder().withoutPadding()
                .encodeToString("1\tonly-two".getBytes(StandardCharsets.UTF_8));

        assertThat(UnreferencedCursorCodec.decode(token, GEN).invalid()).isTrue();
    }

    @Test
    void unknownVersionIsInvalid() {
        // A token claiming version 9 (fields well-formed otherwise) must not decode.
        String body = "9\t" + GEN + "\tjava.method:x#y()";
        String forged = Base64.getUrlEncoder().withoutPadding()
                .encodeToString((body + "\tdeadbeefdeadbeef").getBytes(StandardCharsets.UTF_8));

        assertThat(UnreferencedCursorCodec.decode(forged, GEN).invalid()).isTrue();
    }

    @Test
    void checksumTamperIsInvalid() {
        String token = UnreferencedCursorCodec.encode(GEN, "java.method:com.example.A#a()");
        String payload = new String(Base64.getUrlDecoder().decode(token), StandardCharsets.UTF_8);
        // Flip the last checksum character deterministically.
        char last = payload.charAt(payload.length() - 1);
        String tampered = payload.substring(0, payload.length() - 1) + (last == 'a' ? 'b' : 'a');
        String forged = Base64.getUrlEncoder().withoutPadding()
                .encodeToString(tampered.getBytes(StandardCharsets.UTF_8));

        assertThat(UnreferencedCursorCodec.decode(forged, GEN).invalid()).isTrue();
    }

    @Test
    void encodingIsDeterministic() {
        String a = UnreferencedCursorCodec.encode(GEN, "java.method:com.example.A#a()");
        String b = UnreferencedCursorCodec.encode(GEN, "java.method:com.example.A#a()");

        assertThat(a).isEqualTo(b);
    }
}
