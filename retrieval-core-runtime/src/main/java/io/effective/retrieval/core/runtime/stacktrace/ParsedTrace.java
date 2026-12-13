package io.effective.retrieval.core.runtime.stacktrace;

import java.util.List;

/**
 * Feature 193 — the deterministic pure-parse output of {@link StackTraceParser} (data-model.md).
 * Every input line of the parsed prefix is accounted for in {@link ParseStats} (FR-014: no silent
 * drops); all lists are in final document/input order at construction (FR-016/FR-030).
 *
 * @param sections   exception sections in document order; depth-0 sections may repeat
 *                   (spec-critique Q1 concatenated traces)
 * @param frames     GLOBAL input order (frame index == list position)
 * @param parseStats exact accounting incl. unparsed-line records + the optional truncation marker
 */
public record ParsedTrace(
        List<ExceptionSection> sections,
        List<StackFrame> frames,
        ParseStats parseStats
) {

    /**
     * One exception in the chain. {@code depth} is 0 for a primary section and parent+1 per
     * {@code Caused by:}; a {@code Suppressed:} block keeps its parent's depth and sets the flag.
     */
    public record ExceptionSection(
            int index,
            String headerType,
            String headerMessage,
            int depth,
            boolean suppressed,
            Integer parentSection,
            List<Integer> frameIndexes,
            List<ElisionMarker> elisions
    ) {
    }

    /** A {@code ... N more} elision marker — resolves to nothing (FR-007). */
    public record ElisionMarker(int count) {
    }

    /** A line matching no grammar rule, preserved verbatim with its section context (FR-014). */
    public record UnparsedLine(int lineNumber, String text, int sectionIndex) {
    }

    /**
     * The FR-017 cap marker (PCQ3-aligned shape). {@code capKind} is {@code bytes} or
     * {@code frames}; {@code rawSizeBytes} the FULL raw input size; {@code parsedBytes} the bytes
     * of the parsed prefix; {@code parsedFrames} the frames parsed within it.
     */
    public record Truncation(String capKind, long rawSizeBytes, long parsedBytes, int parsedFrames) {
        public static final String CAP_BYTES = "bytes";
        public static final String CAP_FRAMES = "frames";
    }

    /** Exact line accounting for the parsed prefix. {@code truncation} is null when no cap hit. */
    public record ParseStats(
            int inputLines,
            int parsedFrames,
            int sections,
            int elisions,
            List<UnparsedLine> unparsed,
            Truncation truncation
    ) {
        public int unparsedLines() {
            return unparsed.size();
        }
    }
}
