package io.effective.retrieval.core.runtime.source;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Feature 149 (D-4): shared read + window + truncate primitive extracted from
 * {@link SourceContentSearchService}. Used by BOTH {@code search_source}
 * ({@link SourceContentSearchService}) and the {@code get_code_fragment} fragment service
 * ({@code SourceFragmentService}).
 *
 * <h3>Design invariants (C-1, C-3)</h3>
 * <ul>
 *   <li>{@link #sliceRange} is <strong>UNBOUNDED</strong> — it applies NO per-response byte budget.
 *       The byte budget lives at the envelope layer ({@code bound()} in
 *       {@link SourceContentSearchService} and the fragment service wrapper), not inside the window.
 *       Threading a {@code maxResponseSize} into {@code sliceRange} would silently change
 *       {@code search_source} bytes and break
 *       {@code SourceContentSearchServiceTest#responseSizeBudgetTrimsReturnedButNotTotal}.</li>
 *   <li>{@link #clampFragmentContext} uses the fragment-specific rule (negative→0, 0..10 pass,
 *       {@code >10}→10). Do NOT use {@code SourceSearchRequest.clampContext} which maps
 *       negative→DEFAULT(2).</li>
 * </ul>
 *
 * @since 149
 */
public final class SourceSlicer {

    /** Maximum context lines the fragment service allows. Same ceiling as {@code search_source}. */
    public static final int MAX_CONTEXT_LINES_CEILING = 10;

    private SourceSlicer() {
    }

    // -----------------------------------------------------------------------
    // Sealed ReadOutcome (O-4 from the critique)
    // -----------------------------------------------------------------------

    /** Sealed outcome of {@link #read(Path, int)}. */
    public sealed interface ReadOutcome permits ReadOutcome.Missing, ReadOutcome.Binary, ReadOutcome.Ok {

        /** The file was not found or an {@link IOException} occurred reading it. */
        record Missing() implements ReadOutcome {
        }

        /** The file contains a NUL byte in the probe window — treated as binary/non-UTF-8. */
        record Binary() implements ReadOutcome {
        }

        /** The file was successfully read as bytes (UTF-8 assumed; convert with {@link StandardCharsets#UTF_8}). */
        record Ok(byte[] bytes) implements ReadOutcome {
        }
    }

    // -----------------------------------------------------------------------
    // SliceResult
    // -----------------------------------------------------------------------

    /**
     * Immutable result of a {@link #sliceRange} call.
     *
     * @param content   {@code \n}-joined, per-line-truncated, {@code \r}-stripped content
     * @param lineStart actual 1-based start line returned (post-context, post-clamp)
     * @param lineEnd   actual 1-based end line returned (post-context, post-clamp)
     * @param truncated {@code true} iff any line was per-line-truncated
     */
    public record SliceResult(String content, int lineStart, int lineEnd, boolean truncated) {
    }

    // -----------------------------------------------------------------------
    // read
    // -----------------------------------------------------------------------

    /**
     * Reads up to {@code perFileByteCap} bytes from {@code file}.
     *
     * @param file          the file to read
     * @param perFileByteCap maximum bytes to read (files larger than this are read only up to the cap)
     * @return {@link ReadOutcome.Missing} on {@link IOException}/not-found,
     *         {@link ReadOutcome.Binary} if the file contains a NUL byte,
     *         {@link ReadOutcome.Ok} on successful UTF-8 read
     */
    public static ReadOutcome read(Path file, int perFileByteCap) {
        byte[] bytes;
        try {
            bytes = readBounded(file, perFileByteCap);
        } catch (IOException ex) {
            return new ReadOutcome.Missing();
        }
        if (isBinary(bytes)) {
            return new ReadOutcome.Binary();
        }
        return new ReadOutcome.Ok(bytes);
    }

    // -----------------------------------------------------------------------
    // sliceRange (UNBOUNDED — no response budget applied here)
    // -----------------------------------------------------------------------

    /**
     * Windows {@code lines[lineStart-1 .. lineEnd-1]} ± {@code contextLines} (1-based, inclusive),
     * clamped to {@code [1, lines.length]}. Per-line {@code truncate} applied; {@code \r} stripped.
     * {@code \n}-joined.
     *
     * <p><strong>UNBOUNDED</strong>: no per-response byte budget is applied here. Apply the budget
     * once at the envelope layer (the caller's responsibility).
     *
     * @param lines       the full file split by {@code "\n"} with {@code -1} limit
     * @param lineStart   1-based start line (inclusive)
     * @param lineEnd     1-based end line (inclusive)
     * @param contextLines extra lines before/after the range (non-negative; use
     *                    {@link #clampFragmentContext} before calling)
     * @param maxLineLength per-line character limit; lines longer than this are truncated with {@code …}
     * @return a {@link SliceResult} with the windowed content and the actual span
     */
    public static SliceResult sliceRange(
            String[] lines, int lineStart, int lineEnd, int contextLines, int maxLineLength) {
        int len = lines.length;

        // Convert 1-based inclusive to 0-based inclusive, then apply context
        int from = Math.max(0, (lineStart - 1) - contextLines);
        int to = Math.min(len - 1, (lineEnd - 1) + contextLines);

        StringBuilder out = new StringBuilder();
        boolean truncated = false;
        for (int i = from; i <= to; i++) {
            if (i > from) {
                out.append('\n');
            }
            String raw = stripCr(lines[i]);
            String truncLine = truncate(raw, maxLineLength);
            out.append(truncLine);
            if (truncLine.length() < raw.length() || truncLine.endsWith("…")) {
                // per-line truncation occurred
                if (raw.length() > maxLineLength) {
                    truncated = true;
                }
            }
        }

        // Convert back to 1-based inclusive
        int actualStart = from + 1;
        int actualEnd = to + 1;
        return new SliceResult(out.toString(), actualStart, actualEnd, truncated);
    }

    // -----------------------------------------------------------------------
    // Fragment-specific contextLines clamp (C-3)
    // -----------------------------------------------------------------------

    /**
     * Clamps {@code contextLines} for the fragment service: negative → 0, 0..10 pass through,
     * {@code >10} → 10.
     *
     * <p><strong>Do NOT use {@code SourceSearchRequest.clampContext}</strong> — that helper maps a
     * negative value to the DEFAULT (2). The fragment default is 0.
     *
     * @param contextLines the raw caller-supplied value
     * @return clamped value in {@code [0, 10]}
     */
    public static int clampFragmentContext(int contextLines) {
        if (contextLines < 0) {
            return 0;
        }
        return Math.min(contextLines, MAX_CONTEXT_LINES_CEILING);
    }

    // -----------------------------------------------------------------------
    // Private helpers (lifted verbatim from SourceContentSearchService)
    // -----------------------------------------------------------------------

    static String truncate(String line, int max) {
        return line.length() <= max ? line : line.substring(0, max) + "…";
    }

    static String stripCr(String line) {
        return line.endsWith("\r") ? line.substring(0, line.length() - 1) : line;
    }

    static boolean isBinary(byte[] bytes) {
        int probe = Math.min(bytes.length, SourceSearchRequest.BINARY_PROBE_BYTES);
        for (int i = 0; i < probe; i++) {
            if (bytes[i] == 0x00) {
                return true;
            }
        }
        return false;
    }

    /** Reads up to {@code cap} bytes from the file. */
    static byte[] readBounded(Path file, int cap) throws IOException {
        try (var in = Files.newInputStream(file)) {
            return in.readNBytes(cap);
        }
    }
}
