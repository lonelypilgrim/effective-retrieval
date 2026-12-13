package io.effective.retrieval.core.runtime.trace;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Optional;

/**
 * Feature 169 (research.md Q2/I-1) — the NET-NEW segment-aware base64 cursor codec, modeled on
 * {@code SearchCursorCodec} (generationId + checksum + stale validation), NOT the impact bare-offset
 * codec. ONE base64 token encodes {@code {segment, offset, generationId}}; {@link #decodeFor} validates
 * the generationId against the loaded snapshot and reports STALE on mismatch (a flag, never an
 * exception). Because each segment is independently id-sorted and segments are ordered, resuming at
 * {@code (segment, offset)} continues with zero duplicates and zero omissions across the segment
 * boundary.
 */
public final class TraceSegmentCursorCodec {
    private static final String SEPARATOR = "\t";
    private static final int VERSION = 1;

    private TraceSegmentCursorCodec() {
    }

    public static String encode(TraceSegmentCursor cursor) {
        String body = String.join(SEPARATOR,
                String.valueOf(VERSION),
                String.valueOf(cursor.segment()),
                String.valueOf(cursor.offset()),
                cursor.generationId());
        String payload = body + SEPARATOR + checksum(body);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(payload.getBytes(StandardCharsets.UTF_8));
    }

    public static Optional<TraceSegmentCursor> decode(String encoded) {
        if (encoded == null || encoded.isBlank()) {
            return Optional.empty();
        }
        try {
            byte[] bytes = Base64.getUrlDecoder().decode(encoded);
            String payload = new String(bytes, StandardCharsets.UTF_8);
            String[] parts = payload.split(SEPARATOR, -1);
            if (parts.length != 5) {
                return Optional.empty();
            }
            if (Integer.parseInt(parts[0]) != VERSION) {
                return Optional.empty();
            }
            String body = String.join(SEPARATOR, parts[0], parts[1], parts[2], parts[3]);
            if (!checksum(body).equals(parts[4])) {
                return Optional.empty();
            }
            return Optional.of(new TraceSegmentCursor(
                    Integer.parseInt(parts[1]),
                    Integer.parseInt(parts[2]),
                    parts[3]));
        } catch (IllegalArgumentException ex) {
            return Optional.empty();
        }
    }

    /**
     * Decode {@code encoded} and validate its generationId against {@code currentGenerationId}. A blank
     * cursor is the first page (not stale, not invalid). A malformed token is INVALID; a token from a
     * different generation is STALE; both reset to {@code (segment=0, offset=0)} so paging restarts
     * honestly rather than throwing.
     */
    public static DecodeResult decodeFor(String encoded, String currentGenerationId) {
        if (encoded == null || encoded.isBlank()) {
            return new DecodeResult(0, 0, false, false);
        }
        Optional<TraceSegmentCursor> decoded = decode(encoded);
        if (decoded.isEmpty()) {
            return new DecodeResult(0, 0, false, true);
        }
        TraceSegmentCursor cursor = decoded.get();
        if (currentGenerationId == null || !currentGenerationId.equals(cursor.generationId())) {
            return new DecodeResult(0, 0, true, false);
        }
        return new DecodeResult(cursor.segment(), cursor.offset(), false, false);
    }

    /** The result of a generation-validating decode (research.md Q2). */
    public record DecodeResult(int segment, int offset, boolean stale, boolean invalid) {
    }

    private static String checksum(String body) {
        return sha256Hex("trace-segment-cursor-v1" + SEPARATOR + body).substring(0, 16);
    }

    private static String sha256Hex(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 is unavailable", ex);
        }
    }
}
