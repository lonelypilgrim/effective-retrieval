package io.effective.retrieval.graph.snapshot.testutil;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.zip.DataFormatException;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;
import java.util.zip.Inflater;

/**
 * Feature 502: gzip member arithmetic for the level oracles (research R4).
 *
 * <p>The JDK's {@link GZIPOutputStream} writes a fixed 10-byte header (FLG = 0, MTIME = 0, XFL = 0), so the
 * header carries no trace of the deflate level. The level is read back instead by RECOMPRESSION: inflate a
 * member, deflate it again at a candidate level in one write, and compare bytes. Deflate output does not
 * depend on how the input was chunked (measured on 60 MB of ER's snapshot JSON, levels 3 and 6), so a
 * one-write re-deflate reproduces the production writer's chunked output exactly.
 */
public final class GzipMembers {

    private static final int HEADER_LENGTH = 10;
    private static final int TRAILER_LENGTH = 8;

    private GzipMembers() {
    }

    /**
     * Splits a (possibly multi-member) gzip file into its members. Each boundary comes from inflating
     * the member's raw deflate data after its 10-byte header, then stepping over the 8-byte CRC-32/ISIZE
     * trailer. It never searches for the magic, which can occur inside compressed data.
     */
    public static List<byte[]> split(byte[] file) {
        List<byte[]> members = new ArrayList<>();
        int pos = 0;
        while (pos < file.length) {
            if (file.length - pos < HEADER_LENGTH + TRAILER_LENGTH
                    || (file[pos] & 0xff) != 0x1f || (file[pos + 1] & 0xff) != 0x8b || file[pos + 2] != 8) {
                throw new IllegalArgumentException("no gzip member at offset " + pos);
            }
            if (file[pos + 3] != 0) {
                throw new IllegalArgumentException("gzip FLG " + file[pos + 3] + " at offset " + pos
                        + ": only the JDK writer's FLG=0 header is supported");
            }
            int dataStart = pos + HEADER_LENGTH;
            Inflater inflater = new Inflater(true);
            try {
                inflater.setInput(file, dataStart, file.length - dataStart);
                byte[] sink = new byte[64 * 1024];
                while (!inflater.finished()) {
                    if (inflater.inflate(sink) == 0 && (inflater.needsInput() || inflater.needsDictionary())) {
                        throw new IllegalArgumentException("truncated deflate data in member at " + pos);
                    }
                }
                int end = file.length - inflater.getRemaining() + TRAILER_LENGTH;
                if (end > file.length) {
                    throw new IllegalArgumentException("truncated gzip trailer in member at " + pos);
                }
                members.add(Arrays.copyOfRange(file, pos, end));
                pos = end;
            } catch (DataFormatException ex) {
                throw new IllegalArgumentException("corrupt deflate data in member at " + pos, ex);
            } finally {
                inflater.end();
            }
        }
        return members;
    }

    /** Inflates one gzip member (or a whole multi-member stream) to its raw bytes. */
    public static byte[] inflate(byte[] gzip) {
        try (GZIPInputStream in = new GZIPInputStream(new java.io.ByteArrayInputStream(gzip))) {
            return in.readAllBytes();
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
    }

    /** Deflates {@code raw} as one gzip member at {@code level}, in a single write. */
    public static byte[] deflate(byte[] raw, int level) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (OutputStream gz = new LevelGzip(out, level)) {
            gz.write(raw);
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
        return out.toByteArray();
    }

    /** True when {@code member} is exactly what a level-{@code level} writer produces for its content. */
    public static boolean writtenAtLevel(byte[] member, int level) {
        return Arrays.equals(member, deflate(inflate(member), level));
    }

    /**
     * Re-deflates every member of {@code file} at {@code level}, keeping the member framing. At level 6,
     * this is the file the merge-base build (default {@code GZIPOutputStream}) wrote for the same content.
     */
    public static byte[] reDeflate(byte[] file, int level) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (byte[] member : split(file)) {
            out.writeBytes(deflate(inflate(member), level));
        }
        return out.toByteArray();
    }

    /**
     * Feature 502 (diff gate r1): every member re-written the way the MERGE-BASE build wrote it, on THIS
     * JVM's zlib: a plain {@code new GZIPOutputStream(sink)} (JDK default level, default buffer, exactly
     * the merge base's {@code GraphSnapshotStore.gzip} and {@code FileFactCache.save}). It is fed in
     * 8000-byte writes, not the merge base's irregular Jackson flushes: zlib's output does not depend on
     * input chunking under {@code Z_NO_FLUSH}, and comparing this with {@link #reDeflate}'s single write
     * checks exactly that on the running zlib. Comparing against this, not a digest captured on one
     * machine, keeps the level-6 reference valid on a JDK that links a different zlib (the Linux host's
     * OpenJDK uses system zlib 1.2.11, the Mac's Temurin its bundled copy).
     */
    public static byte[] mergeBaseWrite(byte[] file) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (byte[] member : split(file)) {
            byte[] raw = inflate(member);
            try (OutputStream gz = new GZIPOutputStream(out)) {
                for (int offset = 0; offset < raw.length; offset += 8_000) {
                    gz.write(raw, offset, Math.min(8_000, raw.length - offset));
                }
            } catch (IOException ex) {
                throw new UncheckedIOException(ex);
            }
        }
        return out.toByteArray();
    }

    public static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private static final class LevelGzip extends GZIPOutputStream {
        LevelGzip(OutputStream sink, int level) throws IOException {
            super(sink);
            def.setLevel(level);
        }
    }
}
