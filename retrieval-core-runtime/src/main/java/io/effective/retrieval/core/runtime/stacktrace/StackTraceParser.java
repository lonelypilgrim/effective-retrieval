package io.effective.retrieval.core.runtime.stacktrace;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Feature 193 — the deterministic PURE stack-trace parser (grammar v1, FR-005..FR-017). A pure
 * function of the input text: no I/O, no snapshot, no clock, no locale dependence — identical
 * bytes produce an identical {@link ParsedTrace} (FR-016).
 *
 * <p><b>Table-driven line classifier (FR-014):</b> each line is classified by the FIRST anchor
 * occurrence within it — frame anchor, {@code Caused by:}, {@code Suppressed:}, {@code ... N more}
 * elision — with characters before the anchor treated as log-prefix noise. Lines with no anchor are
 * exception-header candidates only in header position (first content line / message continuation /
 * strict header shape after ≥1 frame of the current section — the Q1 concatenated-trace rule);
 * everything else is recorded {@code unparsed}. No line is silently dropped.
 *
 * <p><b>Frame anchor (pinned Q2 shape, amended per plan-critique PC1/PC5):</b> the token {@code at}
 * at start-of-content or whitespace-preceded; an OPTIONAL class-position classloader/module prefix
 * ({@code [loader/]module[@version]/} incl. the {@code loader//} empty-module form — JDK9+ renders
 * it BEFORE the FQN, never in the source-ref) stripped before normalization; a dotted identifier
 * chain ({@code $} permitted, the class portion may carry a {@code $$Lambda[$N][/0x<hex>]} suffix →
 * synthetic) whose final segment is the member token; the member immediately followed by {@code (};
 * a source-ref ∈ {file, file:line, {@code Native Method}, {@code Unknown Source}}; {@code )}
 * followed only by end-of-line or a whitespace-prefixed suffix (log-framework {@code ~[jar:ver]}
 * tolerated). Prose containing {@code at} without this shape is rejected ({@code unparsed}).
 *
 * <p><b>Caps (FR-017):</b> raw input is capped at {@link #MAX_INPUT_BYTES} UTF-8 bytes (truncated
 * at the last complete line inside the cap) AND {@link #MAX_FRAMES} parsed frames, whichever first;
 * the parsed prefix proceeds normally and the cap is recorded in {@link ParsedTrace.Truncation}.
 */
public final class StackTraceParser {

    public static final int MAX_INPUT_BYTES = 65_536;
    public static final int MAX_FRAMES = 300;

    /** Locates a frame-anchor candidate; strict chunk/source-ref validation happens after. */
    private static final Pattern FRAME_CANDIDATE = Pattern.compile(
            "(?:^|(?<=\\s))at\\s+([^\\s(]+)\\(([^()]*)\\)(?=\\s|$)");

    /**
     * The class+member chunk: optional class-position prefix (≤3 {@code /}-terminated
     * loader/module tokens — PC1), dotted identifier chain, optional {@code /0x<hex>} lambda-class
     * suffix (PC5), {@code .} member token.
     */
    private static final Pattern CHUNK = Pattern.compile(
            "^(?<prefix>(?:[A-Za-z0-9_.$@\\-]*+/){0,3}?)"
                    + "(?<chain>[A-Za-z_$][A-Za-z0-9_$]*(?:\\.[A-Za-z_$][A-Za-z0-9_$]*)*)"
                    + "(?<lambda>/0x[0-9a-fA-F]+)?"
                    + "\\.(?<member><init>|<clinit>|[A-Za-z_$][A-Za-z0-9_$]*)$");

    /** Source-ref: Native Method | Unknown Source | file[:line]; file has no whitespace/parens/colon. */
    private static final Pattern SOURCE_REF = Pattern.compile(
            "^(?:Native Method|Unknown Source|(?<file>[^\\s():]+)(?::(?<line>\\d+))?)$");

    private static final Pattern ELISION = Pattern.compile("\\.\\.\\.\\s+(\\d+)\\s+more\\b");

    /** Strict header shape: optional thread prefix + dotted FQN + optional {@code : message}. */
    private static final Pattern HEADER = Pattern.compile(
            "^(?:Exception in thread \"[^\"]*\"\\s+)?"
                    + "(?<type>[A-Za-z_$][A-Za-z0-9_$]*(?:\\.[A-Za-z_$][A-Za-z0-9_$]*)+)"
                    + "(?::\\s?(?<message>.*))?$");

    private static final Pattern LAMBDA_MEMBER = Pattern.compile("^lambda\\$(.+)\\$\\d+$");
    private static final Pattern ACCESS_MEMBER = Pattern.compile("^access\\$\\d+$");
    private static final Pattern PROXY_SIMPLE_NAME = Pattern.compile("^\\$Proxy\\d+$");

    private static final String CAUSED_BY = "Caused by:";
    private static final String SUPPRESSED = "Suppressed:";

    /** Parses {@code raw}, deriving the raw size from the text itself (the MCP path). */
    public ParsedTrace parse(String raw) {
        String text = raw == null ? "" : raw;
        return parse(text, text.getBytes(StandardCharsets.UTF_8).length);
    }

    /**
     * Parses {@code raw} with an explicit {@code rawSizeBytes} (the CLI {@code --file} path reads
     * only the capped prefix but reports the true on-disk size honestly).
     */
    public ParsedTrace parse(String raw, long rawSizeBytes) {
        String text = raw == null ? "" : raw;
        byte[] utf8 = text.getBytes(StandardCharsets.UTF_8);
        ParsedTrace.Truncation byteCap = null;
        if (rawSizeBytes > MAX_INPUT_BYTES || utf8.length > MAX_INPUT_BYTES) {
            int cut = lastNewlineWithin(utf8, MAX_INPUT_BYTES);
            text = new String(utf8, 0, cut, StandardCharsets.UTF_8);
            byteCap = new ParsedTrace.Truncation(
                    ParsedTrace.Truncation.CAP_BYTES, rawSizeBytes, cut, 0);
        }
        return parseLines(text, rawSizeBytes, byteCap);
    }

    private static int lastNewlineWithin(byte[] utf8, int cap) {
        int limit = Math.min(utf8.length, cap);
        for (int i = limit - 1; i >= 0; i--) {
            if (utf8[i] == '\n') {
                return i; // exclusive cut at the newline → last COMPLETE line kept.
            }
        }
        return 0; // no complete line inside the cap → empty parsed prefix (deterministic).
    }

    private ParsedTrace parseLines(String text, long rawSizeBytes, ParsedTrace.Truncation byteCap) {
        List<MutableSection> sections = new ArrayList<>();
        List<StackFrame> frames = new ArrayList<>();
        List<ParsedTrace.UnparsedLine> unparsed = new ArrayList<>();
        int elisions = 0;
        ParsedTrace.Truncation truncation = byteCap;

        String[] lines = text.isEmpty() ? new String[0] : text.split("\n", -1);
        // A sole trailing empty segment is the artifact of a final '\n', not an input line.
        int lineCount = lines.length;
        if (lineCount > 0 && lines[lineCount - 1].isEmpty()) {
            lineCount--;
        }

        MutableSection current = null;
        long consumedBytes = 0;
        int inputLines = 0;
        boolean sawContent = false;

        for (int i = 0; i < lineCount; i++) {
            String rawLine = lines[i];
            String content = stripTrailing(rawLine);
            Anchor anchor = content.isBlank() ? null : firstAnchor(content);

            if (anchor != null && anchor.kind == AnchorKind.FRAME && frames.size() >= MAX_FRAMES) {
                // FR-017 frame cap: deterministic prefix semantics — stop BEFORE this line.
                truncation = new ParsedTrace.Truncation(
                        ParsedTrace.Truncation.CAP_FRAMES, rawSizeBytes, consumedBytes, frames.size());
                break;
            }
            inputLines++;
            consumedBytes += rawLine.getBytes(StandardCharsets.UTF_8).length + 1L;

            if (content.isBlank()) {
                continue; // counted in inputLines; structurally inert.
            }
            boolean firstContentLine = !sawContent;
            sawContent = true;

            if (anchor == null) {
                current = classifyNonAnchorLine(content, firstContentLine, sections, current, unparsed, i);
                continue;
            }
            switch (anchor.kind) {
                case FRAME -> {
                    current = ensureSection(sections, current);
                    StackFrame frame = anchor.frame.withIndexes(frames.size(), rawLine, current.index);
                    frames.add(frame);
                    current.frameIndexes.add(frame.frameIndex());
                }
                case CAUSED_BY -> {
                    MutableSection section = new MutableSection(sections.size(),
                            current == null ? 0 : current.depth + 1, false,
                            current == null ? null : current.index);
                    applyHeader(section, anchor.rest);
                    sections.add(section);
                    current = section;
                }
                case SUPPRESSED -> {
                    MutableSection section = new MutableSection(sections.size(),
                            current == null ? 0 : current.depth, true,
                            current == null ? null : current.index);
                    applyHeader(section, anchor.rest);
                    sections.add(section);
                    current = section;
                }
                case ELISION -> {
                    current = ensureSection(sections, current);
                    current.elisions.add(new ParsedTrace.ElisionMarker(anchor.elisionCount));
                    elisions++;
                }
                default -> throw new IllegalStateException("unreachable anchor kind");
            }
        }

        if (truncation != null) {
            truncation = new ParsedTrace.Truncation(truncation.capKind(), truncation.rawSizeBytes(),
                    truncation.parsedBytes(), frames.size());
        }
        List<ParsedTrace.ExceptionSection> built = new ArrayList<>(sections.size());
        for (MutableSection section : sections) {
            built.add(section.build());
        }
        return new ParsedTrace(List.copyOf(built), List.copyOf(frames),
                new ParsedTrace.ParseStats(inputLines, frames.size(), built.size(), elisions,
                        List.copyOf(unparsed), truncation));
    }

    /** FR-014/FR-015 header-position rule for lines with no anchor. Returns the current section. */
    private MutableSection classifyNonAnchorLine(String content, boolean firstContentLine,
                                                 List<MutableSection> sections, MutableSection current,
                                                 List<ParsedTrace.UnparsedLine> unparsed, int lineNumber) {
        String trimmed = content.strip();
        Matcher header = HEADER.matcher(trimmed);
        if (firstContentLine) {
            if (header.matches()) {
                MutableSection section = new MutableSection(sections.size(), 0, false, null);
                section.headerType = header.group("type");
                section.headerMessage = header.group("message");
                sections.add(section);
                return section;
            }
            unparsed.add(new ParsedTrace.UnparsedLine(lineNumber, content, -1));
            return current;
        }
        if (current != null && current.headerType != null
                && current.frameIndexes.isEmpty() && current.elisions.isEmpty()) {
            // Message continuation: any non-anchor line directly after a recognized header,
            // before the section's first frame/elision (FR-014/FR-015).
            current.headerMessage = current.headerMessage == null
                    ? content : current.headerMessage + "\n" + content;
            return current;
        }
        if (header.matches() && current != null
                && (!current.frameIndexes.isEmpty() || !current.elisions.isEmpty())) {
            // Q1 concatenated traces: a strict header-shaped line after ≥1 frame/elision of the
            // current section starts a NEW depth-0 primary section.
            MutableSection section = new MutableSection(sections.size(), 0, false, null);
            section.headerType = header.group("type");
            section.headerMessage = header.group("message");
            sections.add(section);
            return section;
        }
        unparsed.add(new ParsedTrace.UnparsedLine(lineNumber, content,
                current == null ? -1 : current.index));
        return current;
    }

    private static void applyHeader(MutableSection section, String rest) {
        String trimmed = rest == null ? "" : rest.strip();
        if (trimmed.isEmpty()) {
            return;
        }
        Matcher header = HEADER.matcher(trimmed);
        if (header.matches()) {
            section.headerType = header.group("type");
            section.headerMessage = header.group("message");
        } else {
            section.headerMessage = trimmed; // honest: keep the text, no fabricated type.
        }
    }

    private static MutableSection ensureSection(List<MutableSection> sections, MutableSection current) {
        if (current != null) {
            return current;
        }
        MutableSection section = new MutableSection(sections.size(), 0, false, null);
        sections.add(section);
        return section;
    }

    private static String stripTrailing(String line) {
        int end = line.length();
        while (end > 0 && (line.charAt(end - 1) == '\r' || Character.isWhitespace(line.charAt(end - 1)))) {
            end--;
        }
        return line.substring(0, end);
    }

    // ===== anchors =====

    private enum AnchorKind { FRAME, CAUSED_BY, SUPPRESSED, ELISION }

    private record Anchor(AnchorKind kind, int position, FrameFields frame, String rest, int elisionCount) {
    }

    /** First anchor occurrence in the line wins (FR-014); prefix characters are noise. */
    private Anchor firstAnchor(String content) {
        Anchor best = null;
        FrameMatch frame = findValidFrame(content);
        if (frame != null) {
            best = new Anchor(AnchorKind.FRAME, frame.position, frame.fields, null, 0);
        }
        int causedBy = content.indexOf(CAUSED_BY);
        if (causedBy >= 0 && (best == null || causedBy < best.position)) {
            best = new Anchor(AnchorKind.CAUSED_BY, causedBy, null,
                    content.substring(causedBy + CAUSED_BY.length()), 0);
        }
        int suppressed = content.indexOf(SUPPRESSED);
        if (suppressed >= 0 && (best == null || suppressed < best.position)) {
            best = new Anchor(AnchorKind.SUPPRESSED, suppressed, null,
                    content.substring(suppressed + SUPPRESSED.length()), 0);
        }
        Matcher elision = ELISION.matcher(content);
        if (elision.find() && (best == null || elision.start() < best.position)) {
            best = new Anchor(AnchorKind.ELISION, elision.start(), null, null,
                    Integer.parseInt(elision.group(1)));
        }
        return best;
    }

    private record FrameMatch(int position, FrameFields fields) {
    }

    /** Extracted frame fields before global indexes are assigned. */
    private record FrameFields(String rawClassFqn, String normalizedClassFqn, String rawMember,
                               String resolutionMember, StackFrame.MemberKind memberKind,
                               boolean syntheticClass, String sourceFile, Integer line) {
        StackFrame withIndexes(int frameIndex, String rawLine, int sectionIndex) {
            return new StackFrame(frameIndex, rawLine, sectionIndex, rawClassFqn, normalizedClassFqn,
                    rawMember, resolutionMember, memberKind, syntheticClass, sourceFile, line);
        }
    }

    /** Scans frame-anchor candidates left-to-right; the first STRICTLY valid one wins (Q2). */
    private FrameMatch findValidFrame(String content) {
        Matcher candidate = FRAME_CANDIDATE.matcher(content);
        while (candidate.find()) {
            FrameFields fields = validateFrame(candidate.group(1), candidate.group(2));
            if (fields != null) {
                return new FrameMatch(candidate.start(), fields);
            }
        }
        return null;
    }

    private FrameFields validateFrame(String chunk, String sourceRef) {
        Matcher chunkMatch = CHUNK.matcher(chunk);
        if (!chunkMatch.matches()) {
            return null;
        }
        Matcher refMatch = SOURCE_REF.matcher(sourceRef);
        if (!refMatch.matches()) {
            return null;
        }
        String chain = chunkMatch.group("chain");
        String lambdaSuffix = chunkMatch.group("lambda");
        String memberToken = chunkMatch.group("member");
        // The CHUNK pattern's trailing "\.member" already split class chain vs member; the
        // ≥1-dot requirement (FR-014) is satisfied by that mandatory dot (a default-package
        // `Foo.bar` is a valid frame). The /0x<hex> suffix binds to the CLASS token (PC5).
        String rawClassFqn = lambdaSuffix == null ? chain : chain + lambdaSuffix;
        boolean synthetic = lambdaSuffix != null || chain.contains("$$")
                || PROXY_SIMPLE_NAME.matcher(simpleName(chain)).matches();
        String normalized = chain.replace('$', '.');

        String resolutionMember;
        StackFrame.MemberKind kind;
        if ("<init>".equals(memberToken)) {
            resolutionMember = "<init>";
            kind = StackFrame.MemberKind.CONSTRUCTOR;
        } else if ("<clinit>".equals(memberToken)) {
            resolutionMember = null;
            kind = StackFrame.MemberKind.CLASS_LEVEL;
        } else if (ACCESS_MEMBER.matcher(memberToken).matches()
                || "$deserializeLambda$".equals(memberToken)) {
            resolutionMember = null;
            kind = StackFrame.MemberKind.CLASS_LEVEL;
        } else {
            Matcher lambda = LAMBDA_MEMBER.matcher(memberToken);
            if (lambda.matches()) {
                resolutionMember = lambda.group(1);
            } else {
                resolutionMember = memberToken;
            }
            kind = StackFrame.MemberKind.METHOD;
        }

        String file = refMatch.group("file");
        String lineText = refMatch.group("line");
        Integer line = lineText == null ? null : safeParseInt(lineText);
        return new FrameFields(rawClassFqn, normalized, memberToken, resolutionMember, kind,
                synthetic, file, line);
    }

    private static Integer safeParseInt(String digits) {
        try {
            return Integer.parseInt(digits);
        } catch (NumberFormatException ex) {
            return null; // pathological digit run beyond int range → honest no-line.
        }
    }

    private static String simpleName(String chain) {
        int lastDot = chain.lastIndexOf('.');
        return lastDot < 0 ? chain : chain.substring(lastDot + 1);
    }

    private static final class MutableSection {
        final int index;
        final int depth;
        final boolean suppressed;
        final Integer parentSection;
        final List<Integer> frameIndexes = new ArrayList<>();
        final List<ParsedTrace.ElisionMarker> elisions = new ArrayList<>();
        String headerType;
        String headerMessage;

        MutableSection(int index, int depth, boolean suppressed, Integer parentSection) {
            this.index = index;
            this.depth = depth;
            this.suppressed = suppressed;
            this.parentSection = parentSection;
        }

        ParsedTrace.ExceptionSection build() {
            return new ParsedTrace.ExceptionSection(index, headerType, headerMessage, depth,
                    suppressed, parentSection, List.copyOf(frameIndexes), List.copyOf(elisions));
        }
    }
}
