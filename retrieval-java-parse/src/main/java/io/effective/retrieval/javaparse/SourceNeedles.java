package io.effective.retrieval.javaparse;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Cheap ASCII substring scan over a source file's bytes, used to skip JavaParser when a file cannot
 * contain the literals an extractor matches on.
 *
 * <p><b>Streaming, not buffering.</b> The scan reads a fixed {@value #CHUNK_BYTES}-byte window and
 * stops at the first match. The source branch used {@code Files.readAllBytes}, which allocates the
 * whole file — on camel's megabyte-scale generated sources that is a megabyte per consulting
 * extractor, allocated in order to decide NOT to parse. Since the point of the scan is to keep those
 * files from filling the heap, buffering them defeats it (FR-025b).
 *
 * <p><b>Needles are bare identifiers, not {@code @Annotation} spellings.</b> The recognisers this
 * scan guards match an annotation's LAST NAME SEGMENT
 * ({@code annotation.getName().getIdentifier()}), so {@code @org.springframework.scheduling.annotation.Scheduled}
 * is recognised by the extractor — and does not contain the string {@code "@Scheduled"}. A needle set
 * spelled with the {@code @} therefore drops every fully-qualified usage silently. Bare identifiers
 * additionally cover the import line and the legal-but-rare {@code @ Scheduled} whitespace form. The
 * cost is false positives (a file that merely mentions "Repository" gets parsed), and a false
 * positive costs one parse and changes no output.
 *
 * <p>An unreadable file returns "may match" so the caller falls through to its existing read-failure
 * path rather than silently dropping the file (FR-026).
 */
public final class SourceNeedles {

    /** Window size for the streaming scan. */
    static final int CHUNK_BYTES = 8 * 1024;

    /** Outcome of one scan, including what it cost. */
    public record Scan(boolean mayMatch, long bytesRead, long peakBufferBytes, boolean skippedForSize) {
    }

    private SourceNeedles() {
    }

    /** {@code true} when {@code needles} is empty or any needle occurs in {@code file}. */
    public static boolean containsAny(Path file, String... needles) {
        return scan(file, 0, needles).mayMatch();
    }

    /**
     * {@code true} when {@code needles} is empty, any needle occurs in {@code file}, or the file is
     * at or above {@code parseCapBytes} (in which case the parse seam will refuse it and scanning it
     * would be wasted work).
     */
    public static boolean containsAny(Path file, long parseCapBytes, String... needles) {
        return scan(file, parseCapBytes, needles).mayMatch();
    }

    /**
     * Scans {@code file} for any of {@code needles}, reading at most {@value #CHUNK_BYTES} bytes at a
     * time and stopping at the first match.
     *
     * @param parseCapBytes the parse-size cap, or {@code 0} for none. A file at or above it is not
     *     read at all: it is refused by the parse seam regardless, once, with a diagnostic.
     */
    public static Scan scan(Path file, long parseCapBytes, String... needles) {
        if (needles == null || needles.length == 0) {
            return new Scan(true, 0, 0, false);
        }
        byte[][] patterns = new byte[needles.length][];
        int longest = 0;
        int count = 0;
        for (String needle : needles) {
            if (needle != null && !needle.isEmpty()) {
                byte[] bytes = needle.getBytes(StandardCharsets.US_ASCII);
                patterns[count++] = bytes;
                longest = Math.max(longest, bytes.length);
            }
        }
        if (count == 0) {
            return new Scan(true, 0, 0, false);
        }

        try {
            if (parseCapBytes > 0 && Files.size(file) >= parseCapBytes) {
                return new Scan(true, 0, 0, true);
            }
        } catch (IOException ex) {
            return new Scan(true, 0, 0, false);
        }

        // The window carries the previous chunk's tail so a needle straddling a chunk boundary is
        // still found; without it the scan would silently miss matches on exactly the large files it
        // exists for.
        int overlap = Math.max(0, longest - 1);
        byte[] window = new byte[CHUNK_BYTES + overlap];
        long bytesRead = 0;
        int carried = 0;

        try (InputStream in = Files.newInputStream(file)) {
            int read;
            while ((read = in.read(window, carried, CHUNK_BYTES)) > 0) {
                bytesRead += read;
                int available = carried + read;
                for (int i = 0; i < count; i++) {
                    if (indexOf(window, available, patterns[i]) >= 0) {
                        return new Scan(true, bytesRead, window.length, false);
                    }
                }
                carried = Math.min(overlap, available);
                System.arraycopy(window, available - carried, window, 0, carried);
            }
        } catch (IOException ex) {
            return new Scan(true, bytesRead, window.length, false);
        }
        return new Scan(false, bytesRead, window.length, false);
    }

    private static int indexOf(byte[] haystack, int length, byte[] needle) {
        if (needle.length == 0 || needle.length > length) {
            return needle.length == 0 ? 0 : -1;
        }
        outer:
        for (int i = 0; i <= length - needle.length; i++) {
            for (int j = 0; j < needle.length; j++) {
                if (haystack[i + j] != needle[j]) {
                    continue outer;
                }
            }
            return i;
        }
        return -1;
    }
}
