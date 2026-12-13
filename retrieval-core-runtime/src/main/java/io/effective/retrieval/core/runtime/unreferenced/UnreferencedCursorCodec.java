package io.effective.retrieval.core.runtime.unreferenced;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;
import java.util.HexFormat;

/**
 * Feature 191 (D5/FR-011) — the generation-pinned resume-cursor codec, modeled on the
 * {@code TraceSegmentCursorCodec} shape (versioned, tab-joined, checksummed, url-safe base64). ONE
 * token encodes exactly {@code {version, generationKey, lastEmittedArtifactId}} — never result data,
 * counts, or id lists (adjudication IMP-2). The generation key is
 * {@code artifactGenerationId + ":" + graphGenerationId} so the cursor invalidates when EITHER
 * generation moves (the 179 dual-generation snapshotId lesson).
 *
 * <p>Deliberate deviation from the TracePager degrade-to-first-page convention (ANALYSIS.md ADJ-1):
 * decode CLASSIFIES — the caller HARD-REJECTS with NO partial results, using DISTINCT stable codes for
 * {@code find_unreferenced.stale_cursor} (generation mismatch) vs {@code find_unreferenced.invalid_cursor}
 * (malformed token).
 */
public final class UnreferencedCursorCodec {
    private static final String SEPARATOR = "\t";
    private static final int VERSION = 1;

    private UnreferencedCursorCodec() {
    }

    /** Mint a cursor resuming strictly after {@code lastEmittedArtifactId} under {@code generationKey}. */
    public static String encode(String generationKey, String lastEmittedArtifactId) {
        String body = String.join(SEPARATOR,
                String.valueOf(VERSION), generationKey, lastEmittedArtifactId);
        String payload = body + SEPARATOR + checksum(body);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(payload.getBytes(StandardCharsets.UTF_8));
    }

    /**
     * Decode {@code encoded} against {@code currentGenerationKey}. Blank → first page (valid).
     * Malformed (bad base64 / wrong field count / wrong version / checksum mismatch) → INVALID.
     * Well-formed but minted under another generation → STALE. Both are classifications, never throws.
     */
    public static DecodeResult decode(String encoded, String currentGenerationKey) {
        if (encoded == null || encoded.isBlank()) {
            return DecodeResult.firstPage();
        }
        String payload;
        try {
            payload = new String(Base64.getUrlDecoder().decode(encoded), StandardCharsets.UTF_8);
        } catch (IllegalArgumentException ex) {
            return DecodeResult.ofInvalid();
        }
        String[] parts = payload.split(SEPARATOR, -1);
        if (parts.length != 4) {
            return DecodeResult.ofInvalid();
        }
        try {
            if (Integer.parseInt(parts[0]) != VERSION) {
                return DecodeResult.ofInvalid();
            }
        } catch (NumberFormatException ex) {
            return DecodeResult.ofInvalid();
        }
        String body = String.join(SEPARATOR, parts[0], parts[1], parts[2]);
        if (!checksum(body).equals(parts[3])) {
            return DecodeResult.ofInvalid();
        }
        if (currentGenerationKey == null || !currentGenerationKey.equals(parts[1])) {
            return DecodeResult.ofStale();
        }
        return DecodeResult.resume(parts[2]);
    }

    /**
     * The classification of a decode. Exactly one of: first page (no cursor), resume-after id, stale,
     * or invalid. {@code lastEmittedArtifactId} is non-null ONLY for {@code resume}.
     */
    public record DecodeResult(String lastEmittedArtifactId, boolean stale, boolean invalid) {
        static DecodeResult firstPage() {
            return new DecodeResult(null, false, false);
        }

        static DecodeResult resume(String lastEmittedArtifactId) {
            return new DecodeResult(lastEmittedArtifactId, false, false);
        }

        static DecodeResult ofStale() {
            return new DecodeResult(null, true, false);
        }

        static DecodeResult ofInvalid() {
            return new DecodeResult(null, false, true);
        }
    }

    private static String checksum(String body) {
        return sha256Hex("find-unreferenced-cursor-v1" + SEPARATOR + body).substring(0, 16);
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
