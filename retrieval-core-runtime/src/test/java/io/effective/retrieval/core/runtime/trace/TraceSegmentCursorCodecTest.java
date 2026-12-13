package io.effective.retrieval.core.runtime.trace;

import java.util.Optional;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 169 (T004, TQ-003) — the NET-NEW segment-aware cursor codec, modeled on
 * {@code SearchCursorCodec} (generationId + stale validation). Encodes {@code {segment, offset,
 * generationId}} to ONE base64 token; a generationId mismatch is detected as STALE (a flag, not an
 * exception); decoding at {@code (segment=k, offset=n)} resumes exactly there (no re-emit).
 */
class TraceSegmentCursorCodecTest {

    @Test
    void encodeDecodeRoundTripsSegmentOffsetGenerationIdExactly() {
        TraceSegmentCursor cursor = new TraceSegmentCursor(2, 7, "gen-123");
        String token = TraceSegmentCursorCodec.encode(cursor);

        Optional<TraceSegmentCursor> decoded = TraceSegmentCursorCodec.decode(token);
        assertThat(decoded).isPresent();
        assertThat(decoded.orElseThrow().segment()).isEqualTo(2);
        assertThat(decoded.orElseThrow().offset()).isEqualTo(7);
        assertThat(decoded.orElseThrow().generationId()).isEqualTo("gen-123");
    }

    @Test
    void tokenIsDeterministicForTheSameTriple() {
        String a = TraceSegmentCursorCodec.encode(new TraceSegmentCursor(1, 3, "gen-x"));
        String b = TraceSegmentCursorCodec.encode(new TraceSegmentCursor(1, 3, "gen-x"));
        assertThat(a).isEqualTo(b);
    }

    @Test
    void staleCursorIsDetectedAgainstAMismatchedGenerationWithoutThrowing() {
        String token = TraceSegmentCursorCodec.encode(new TraceSegmentCursor(0, 4, "old-gen"));
        TraceSegmentCursorCodec.DecodeResult result = TraceSegmentCursorCodec.decodeFor(token, "new-gen");

        assertThat(result.stale()).isTrue();
        assertThat(result.invalid()).isFalse();
        // A stale cursor resets to the first page (segment 0, offset 0), never an exception.
        assertThat(result.segment()).isEqualTo(0);
        assertThat(result.offset()).isEqualTo(0);
    }

    @Test
    void matchingGenerationIsNotStaleAndResumesAtTheEncodedPosition() {
        String token = TraceSegmentCursorCodec.encode(new TraceSegmentCursor(1, 5, "gen-ok"));
        TraceSegmentCursorCodec.DecodeResult result = TraceSegmentCursorCodec.decodeFor(token, "gen-ok");

        assertThat(result.stale()).isFalse();
        assertThat(result.invalid()).isFalse();
        assertThat(result.segment()).isEqualTo(1);
        assertThat(result.offset()).isEqualTo(5);
    }

    @Test
    void aGarbledTokenIsInvalidAndResetsToTheFirstPage() {
        TraceSegmentCursorCodec.DecodeResult result = TraceSegmentCursorCodec.decodeFor("!!not-base64!!", "gen");
        assertThat(result.invalid()).isTrue();
        assertThat(result.stale()).isFalse();
        assertThat(result.segment()).isEqualTo(0);
        assertThat(result.offset()).isEqualTo(0);
    }

    @Test
    void blankCursorIsTreatedAsTheFirstPageNeitherStaleNorInvalid() {
        TraceSegmentCursorCodec.DecodeResult result = TraceSegmentCursorCodec.decodeFor(null, "gen");
        assertThat(result.invalid()).isFalse();
        assertThat(result.stale()).isFalse();
        assertThat(result.segment()).isEqualTo(0);
        assertThat(result.offset()).isEqualTo(0);
    }

    @Test
    void decodeAtSegmentBoundaryResumesExactlyThereNeverReEmitting() {
        // Resuming at (segment=2, offset=0) means segments 0 and 1 are already fully emitted; the
        // codec round-trips that boundary position exactly, so the caller resumes with no overlap.
        String token = TraceSegmentCursorCodec.encode(new TraceSegmentCursor(2, 0, "gen-b"));
        TraceSegmentCursor decoded = TraceSegmentCursorCodec.decode(token).orElseThrow();
        assertThat(decoded.segment()).isEqualTo(2);
        assertThat(decoded.offset()).isEqualTo(0);
    }
}
