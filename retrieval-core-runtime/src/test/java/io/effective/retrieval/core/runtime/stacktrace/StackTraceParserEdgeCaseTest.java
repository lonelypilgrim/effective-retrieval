package io.effective.retrieval.core.runtime.stacktrace;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/**
 * Feature 193 (US4 — T012 extension) — anchor-STRICTNESS negatives (every rejection is the pinned
 * Q2/PC1/PC5 shape failing for exactly one reason), first-anchor-wins ordering, header/message edge
 * forms, deep cause chains, and boundary inputs. Complements {@link StackTraceParserTest} (the
 * happy-shape matrix) with the adversarial half of the grammar.
 */
class StackTraceParserEdgeCaseTest {

    private final StackTraceParser parser = new StackTraceParser();

    private ParsedTrace parse(String text) {
        return parser.parse(text);
    }

    /** Each line breaks the pinned anchor for ONE distinct reason → unparsed, never a frame. */
    @Test
    void anchorStrictnessRejectsEachMalformedShapeAsUnparsed() {
        String[] malformed = {
                "\tat com.x.Foo.bar (Foo.java:5)",          // whitespace between member and '('
                "\tat com.x.Foo.bar(Foo.java:5)trailing",   // no whitespace/EOL after ')'
                "\tat com.x.Foo.bar(some doc here)",        // source-ref with whitespace
                "\tat com.x.Foo.bar()",                     // empty source-ref
                "\tat com.x.Foo.bar(Foo.java:12x)",         // non-digit line suffix
                "\tat .com.x.Foo.bar(Foo.java:5)",          // leading dot — not an identifier chain
                "\tat a/b/c/d/com.x.Foo.bar(Foo.java:5)",   // 4 prefix slashes (cap is 3)
                "\tat com.x.Foo$$Lambda/0X1A2B.run(Unknown Source)", // uppercase 0X marker
                "\tat com.x.Foo.bar[Foo.java:5]",           // wrong brackets
                "at",                                        // bare token
        };
        for (String line : malformed) {
            ParsedTrace trace = parse("java.lang.RuntimeException: x\n\tat com.x.Ok.ok(Ok.java:1)\n"
                    + line + "\n");
            assertThat(trace.frames()).as("only the valid frame parses for: %s", line).hasSize(1);
            assertThat(trace.parseStats().unparsed()).as("rejected as unparsed: %s", line).hasSize(1);
            assertThat(trace.parseStats().unparsed().get(0).text()).isEqualTo(line.strip().isEmpty()
                    ? line : trimTrailing(line));
        }
    }

    private static String trimTrailing(String s) {
        int end = s.length();
        while (end > 0 && Character.isWhitespace(s.charAt(end - 1))) {
            end--;
        }
        return s.substring(0, end);
    }

    @Test
    void firstAnchorOccurrenceWinsWhenALineCarriesTwoAnchorShapes() {
        // "Caused by:" appears BEFORE a frame-shaped tail → the line is a section header.
        ParsedTrace causedFirst = parse(
                "java.lang.RuntimeException: x\n"
                        + "\tat com.x.A.a(A.java:1)\n"
                        + "Caused by: java.lang.IllegalStateException: at com.x.B.b(B.java:2)\n");
        assertThat(causedFirst.sections()).hasSize(2);
        assertThat(causedFirst.frames()).hasSize(1); // the embedded frame text is header MESSAGE.
        assertThat(causedFirst.sections().get(1).headerMessage()).contains("at com.x.B.b(B.java:2)");

        // A frame anchor BEFORE the "Caused by:" token → the line is a frame.
        ParsedTrace frameFirst = parse(
                "java.lang.RuntimeException: x\n"
                        + "\tat com.x.A.a(A.java:1) ~[Caused by: nothing]\n");
        assertThat(frameFirst.frames()).hasSize(1);
        assertThat(frameFirst.sections()).hasSize(1);
    }

    @Test
    void causedByWithUnheaderableRestKeepsTheTextAsMessageWithoutFabricatingAType() {
        ParsedTrace trace = parse(
                "java.lang.RuntimeException: x\n"
                        + "\tat com.x.A.a(A.java:1)\n"
                        + "Caused by: [CIRCULAR REFERENCE: java.lang.RuntimeException: x]\n");
        ParsedTrace.ExceptionSection cause = trace.sections().get(1);
        assertThat(cause.headerType()).isNull();
        assertThat(cause.headerMessage()).isEqualTo("[CIRCULAR REFERENCE: java.lang.RuntimeException: x]");
        assertThat(cause.depth()).isEqualTo(1);
    }

    @Test
    void fourLevelCausedByChainCarriesIncrementingDepthsAndParentLinks() {
        ParsedTrace trace = parse("""
                java.lang.A0Exception: zero
                \tat com.x.A.a(A.java:1)
                Caused by: java.lang.A1Exception: one
                \tat com.x.B.b(B.java:2)
                Caused by: java.lang.A2Exception: two
                \tat com.x.C.c(C.java:3)
                Caused by: java.lang.A3Exception: three
                \tat com.x.D.d(D.java:4)
                """);
        assertThat(trace.sections()).hasSize(4);
        for (int i = 0; i < 4; i++) {
            assertThat(trace.sections().get(i).depth()).as("depth of section %d", i).isEqualTo(i);
            assertThat(trace.sections().get(i).parentSection())
                    .as("parent of section %d", i).isEqualTo(i == 0 ? null : i - 1);
        }
        assertThat(trace.frames()).extracting(StackFrame::sectionIndex).containsExactly(0, 1, 2, 3);
    }

    @Test
    void elisionBeforeAnyHeaderCreatesAnImplicitSectionAndLargeCountsAreCaptured() {
        ParsedTrace trace = parse("\t... 12345 more\n");
        assertThat(trace.sections()).hasSize(1);
        assertThat(trace.sections().get(0).headerType()).isNull();
        assertThat(trace.sections().get(0).elisions())
                .containsExactly(new ParsedTrace.ElisionMarker(12345));
        assertThat(trace.parseStats().elisions()).isEqualTo(1);
    }

    @Test
    void finalLineWithoutTrailingNewlineStillParses() {
        ParsedTrace trace = parse(
                "java.lang.RuntimeException: x\n\tat com.x.A.a(A.java:7)");
        assertThat(trace.frames()).hasSize(1);
        assertThat(trace.frames().get(0).line()).isEqualTo(7);
        assertThat(trace.parseStats().inputLines()).isEqualTo(2);
    }

    @Test
    void defaultPackageFrameParsesWithEmptyPackageSemantics() {
        ParsedTrace trace = parse("\tat Main.run(Main.java:3)\n");
        assertThat(trace.frames()).hasSize(1);
        assertThat(trace.frames().get(0).rawClassFqn()).isEqualTo("Main");
        assertThat(trace.frames().get(0).resolutionMember()).isEqualTo("run");
    }

    @Test
    void lambdaMemberWithMultiPartEnclosingNameStripsToTheFullEnclosingName() {
        ParsedTrace trace = parse("\tat com.x.Foo.lambda$doWork$3(Foo.java:9)\n");
        assertThat(trace.frames().get(0).rawMember()).isEqualTo("lambda$doWork$3");
        assertThat(trace.frames().get(0).resolutionMember()).isEqualTo("doWork");
    }

    @Test
    void headerWithTrailingColonYieldsEmptyMessageAndNoMessageHeaderYieldsNull() {
        ParsedTrace withColon = parse("java.lang.OutOfMemoryError: \n");
        assertThat(withColon.sections().get(0).headerType()).isEqualTo("java.lang.OutOfMemoryError");
        assertThat(withColon.sections().get(0).headerMessage()).isEmpty();

        ParsedTrace bare = parse("java.lang.OutOfMemoryError\n");
        assertThat(bare.sections().get(0).headerType()).isEqualTo("java.lang.OutOfMemoryError");
        assertThat(bare.sections().get(0).headerMessage()).isNull();
    }

    @Test
    void suppressedBlockFollowedByPrimaryFramesKeepsSectionAttributionByPosition() {
        // After a suppressed block, subsequent frames belong to the suppressed section (the JVM
        // indents them; v1 attributes by position — deterministic and honest).
        ParsedTrace trace = parse("""
                java.lang.RuntimeException: outer
                \tat com.x.A.a(A.java:1)
                \tSuppressed: java.io.IOException: closing
                \t\tat com.x.S.s(S.java:9)
                \t\tat com.x.S.t(S.java:10)
                """);
        assertThat(trace.sections()).hasSize(2);
        assertThat(trace.sections().get(1).suppressed()).isTrue();
        assertThat(trace.sections().get(1).frameIndexes()).containsExactly(1, 2);
        assertThat(trace.frames().get(0).sectionIndex()).isEqualTo(0);
    }

    @Test
    void globalFrameIndexesAreContinuousAcrossSectionsAndMatchListPositions() {
        ParsedTrace trace = parse("""
                java.lang.RuntimeException: x
                \tat com.x.A.a(A.java:1)
                \tat com.x.A.b(A.java:2)
                Caused by: java.io.IOException: y
                \tat com.x.B.c(B.java:3)
                """);
        for (int i = 0; i < trace.frames().size(); i++) {
            assertThat(trace.frames().get(i).frameIndex()).isEqualTo(i);
        }
        assertThat(trace.sections().get(0).frameIndexes()).containsExactly(0, 1);
        assertThat(trace.sections().get(1).frameIndexes()).containsExactly(2);
    }

    @Test
    void multiByteUtf8MessageDoesNotCorruptByteCapAccounting() {
        // 3-byte CJK chars: the byte cap must cut on BYTES (not chars) at a line boundary.
        String filler = "界".repeat(10_000); // 30,000 bytes
        String header = "java.lang.RuntimeException: " + filler + "\n";
        String frame = "\tat com.x.Foo.one(Foo.java:1) ~[" + filler + "]\n";
        ParsedTrace trace = parser.parse(header + frame + frame);
        ParsedTrace.Truncation truncation = trace.parseStats().truncation();
        assertThat(truncation).isNotNull();
        assertThat(truncation.capKind()).isEqualTo(ParsedTrace.Truncation.CAP_BYTES);
        assertThat(trace.frames()).hasSize(1); // header + one complete frame fit under 65,536 B.
        assertThat(truncation.parsedBytes()).isLessThanOrEqualTo(StackTraceParser.MAX_INPUT_BYTES);
    }

    @Test
    void exactlyThreeHundredFramesIsTheBoundaryNotATruncation() {
        // Boundary negative: an input with EXACTLY the frame-cap count parses fully and reports
        // NO truncation (the cap fires only when a 301st frame anchor is encountered).
        StringBuilder input = new StringBuilder("java.lang.RuntimeException: exact\n");
        for (int i = 0; i < StackTraceParser.MAX_FRAMES; i++) {
            input.append("\tat com.x.Foo.m").append(i).append("(Foo.java:").append(i + 1).append(")\n");
        }
        ParsedTrace trace = parse(input.toString());
        assertThat(trace.frames()).hasSize(StackTraceParser.MAX_FRAMES);
        assertThat(trace.parseStats().truncation()).isNull();
    }

    @Test
    void explicitRawSizeLargerThanTheTextTriggersTheHonestByteCapDisclosure() {
        // The CLI --file path reads only the capped prefix but passes the TRUE file size: the
        // parser must disclose rawSizeBytes as given even when the in-memory text is small.
        ParsedTrace trace = parser.parse(
                "java.lang.RuntimeException: x\n\tat com.x.A.a(A.java:1)\n", 100_000L);
        ParsedTrace.Truncation truncation = trace.parseStats().truncation();
        assertThat(truncation).isNotNull();
        assertThat(truncation.capKind()).isEqualTo(ParsedTrace.Truncation.CAP_BYTES);
        assertThat(truncation.rawSizeBytes()).isEqualTo(100_000L);
        assertThat(trace.frames()).hasSize(1);
    }
}
