package io.effective.retrieval.core.runtime.stacktrace;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

/**
 * Feature 193 (US4 + foundational, T010–T013) — the parser-grammar matrix: one exact-assertion
 * case per pinned grammar shape (FR-005..FR-016), the PC1/PC5 class-position prefix + lambda-class
 * matrix, adversarial inputs, and the FR-017 cap diagnostics. The parser is a pure function — no
 * index, no environment.
 */
class StackTraceParserTest {

    private final StackTraceParser parser = new StackTraceParser();

    // ===== T010 — one case per pinned grammar shape =====

    @Test
    void standardFrameExtractsClassMemberFileAndLine() {
        ParsedTrace trace = parser.parse("""
                java.lang.NullPointerException: boom
                \tat com.x.PatientService.save(PatientService.java:45)
                """);
        assertThat(trace.frames()).hasSize(1);
        StackFrame frame = trace.frames().get(0);
        assertThat(frame.rawClassFqn()).isEqualTo("com.x.PatientService");
        assertThat(frame.normalizedClassFqn()).isEqualTo("com.x.PatientService");
        assertThat(frame.rawMember()).isEqualTo("save");
        assertThat(frame.resolutionMember()).isEqualTo("save");
        assertThat(frame.memberKind()).isEqualTo(StackFrame.MemberKind.METHOD);
        assertThat(frame.sourceFile()).isEqualTo("PatientService.java");
        assertThat(frame.line()).isEqualTo(45);
        assertThat(frame.syntheticClass()).isFalse();
        assertThat(frame.sectionIndex()).isEqualTo(0);
        assertThat(trace.sections().get(0).headerType()).isEqualTo("java.lang.NullPointerException");
        assertThat(trace.sections().get(0).headerMessage()).isEqualTo("boom");
    }

    @Test
    void causedByChainAtArbitraryDepthAndSuppressedBlocksBecomeDistinctSections() {
        ParsedTrace trace = parser.parse("""
                java.lang.RuntimeException: outer
                \tat com.x.A.a(A.java:1)
                Caused by: java.lang.IllegalStateException: mid
                \tat com.x.B.b(B.java:2)
                \tSuppressed: java.io.IOException: closing
                \t\tat com.x.S.s(S.java:9)
                Caused by: java.sql.SQLException: deepest
                \tat com.x.C.c(C.java:3)
                \t... 17 more
                """);
        assertThat(trace.sections()).hasSize(4);
        assertThat(trace.sections().get(0).depth()).isEqualTo(0);
        assertThat(trace.sections().get(0).suppressed()).isFalse();
        assertThat(trace.sections().get(1).depth()).isEqualTo(1);
        assertThat(trace.sections().get(1).headerType()).isEqualTo("java.lang.IllegalStateException");
        assertThat(trace.sections().get(1).parentSection()).isEqualTo(0);
        // The suppressed block is its own section at its parent's depth with the flag set.
        assertThat(trace.sections().get(2).suppressed()).isTrue();
        assertThat(trace.sections().get(2).depth()).isEqualTo(1);
        assertThat(trace.sections().get(2).headerType()).isEqualTo("java.io.IOException");
        assertThat(trace.sections().get(2).parentSection()).isEqualTo(1);
        // The deepest cause hangs off the suppressed-current section (depth +1) and records its elision.
        assertThat(trace.sections().get(3).headerType()).isEqualTo("java.sql.SQLException");
        assertThat(trace.sections().get(3).elisions())
                .containsExactly(new ParsedTrace.ElisionMarker(17));
        assertThat(trace.parseStats().elisions()).isEqualTo(1);
        assertThat(trace.parseStats().sections()).isEqualTo(4);
        assertThat(trace.parseStats().unparsed()).isEmpty();
    }

    @Test
    void innerClassDollarNestingNormalizesToDotJoinedFormPreservingRaw() {
        ParsedTrace trace = parser.parse("\tat pkg.Foo$Bar.baz(Foo.java:12)\n");
        StackFrame frame = trace.frames().get(0);
        assertThat(frame.rawClassFqn()).isEqualTo("pkg.Foo$Bar");
        assertThat(frame.normalizedClassFqn()).isEqualTo("pkg.Foo.Bar");
        assertThat(frame.syntheticClass()).isFalse();
        // Headerless frames-only input: one implicit section without a header (Edge Case).
        assertThat(trace.sections()).hasSize(1);
        assertThat(trace.sections().get(0).headerType()).isNull();
    }

    @Test
    void initAndClinitMemberTokensClassifyConstructorAndClassLevel() {
        ParsedTrace trace = parser.parse(
                "\tat com.x.Foo.<init>(Foo.java:10)\n\tat com.x.Foo.<clinit>(Foo.java:3)\n");
        StackFrame init = trace.frames().get(0);
        assertThat(init.rawMember()).isEqualTo("<init>");
        assertThat(init.resolutionMember()).isEqualTo("<init>");
        assertThat(init.memberKind()).isEqualTo(StackFrame.MemberKind.CONSTRUCTOR);
        StackFrame clinit = trace.frames().get(1);
        assertThat(clinit.rawMember()).isEqualTo("<clinit>");
        assertThat(clinit.resolutionMember()).isNull(); // PC6: class-level only.
        assertThat(clinit.memberKind()).isEqualTo(StackFrame.MemberKind.CLASS_LEVEL);
    }

    @Test
    void lambdaMemberStripsToEnclosingMethodPreservingRawAndSyntheticMembersFallToClassLevel() {
        ParsedTrace trace = parser.parse("""
                \tat com.x.Foo.lambda$bar$0(Foo.java:21)
                \tat com.x.Foo.access$000(Foo.java:5)
                \tat com.x.Foo.$deserializeLambda$(Foo.java:1)
                """);
        StackFrame lambda = trace.frames().get(0);
        assertThat(lambda.rawMember()).isEqualTo("lambda$bar$0");
        assertThat(lambda.resolutionMember()).isEqualTo("bar");
        assertThat(lambda.memberKind()).isEqualTo(StackFrame.MemberKind.METHOD);
        assertThat(trace.frames().get(1).resolutionMember()).isNull();
        assertThat(trace.frames().get(1).memberKind()).isEqualTo(StackFrame.MemberKind.CLASS_LEVEL);
        assertThat(trace.frames().get(2).resolutionMember()).isNull();
        assertThat(trace.frames().get(2).memberKind()).isEqualTo(StackFrame.MemberKind.CLASS_LEVEL);
    }

    @Test
    void proxyAndCglibClassTokensParseAsSyntheticFrames() {
        ParsedTrace trace = parser.parse("""
                \tat com.sun.proxy.$Proxy42.invoke(Unknown Source)
                \tat com.x.FooService$$EnhancerBySpringCGLIB$$1a2b3c.save(<generated>:1)
                """);
        assertThat(trace.frames()).hasSize(2);
        assertThat(trace.frames().get(0).syntheticClass()).isTrue();
        assertThat(trace.frames().get(0).line()).isNull();
        assertThat(trace.frames().get(1).syntheticClass()).isTrue();
        assertThat(trace.frames().get(1).rawClassFqn())
                .isEqualTo("com.x.FooService$$EnhancerBySpringCGLIB$$1a2b3c");
    }

    @Test
    void nativeMethodUnknownSourceAndFileWithoutLineYieldNullLine() {
        ParsedTrace trace = parser.parse("""
                \tat java.lang.Object.wait(Native Method)
                \tat com.x.Foo.bar(Unknown Source)
                \tat com.x.Foo.baz(Foo.java)
                """);
        assertThat(trace.frames()).extracting(StackFrame::line).containsExactly(null, null, null);
        assertThat(trace.frames().get(0).sourceFile()).isNull();
        assertThat(trace.frames().get(1).sourceFile()).isNull();
        assertThat(trace.frames().get(2).sourceFile()).isEqualTo("Foo.java");
    }

    @Test
    void exceptionInThreadPrefixHeaderAndMessageContinuationAreRecognized() {
        ParsedTrace trace = parser.parse("""
                Exception in thread "main" java.lang.IllegalStateException: first line
                second message line
                \tat com.x.Foo.bar(Foo.java:5)
                """);
        ParsedTrace.ExceptionSection section = trace.sections().get(0);
        assertThat(section.headerType()).isEqualTo("java.lang.IllegalStateException");
        assertThat(section.headerMessage()).isEqualTo("first line\nsecond message line");
        assertThat(trace.parseStats().unparsed()).isEmpty();
    }

    // ===== T011 — PC1/PC5 class-position prefix + lambda-class matrix =====

    @Test
    void jdkModulePrefixInClassPositionIsStrippedBeforeResolutionForm() {
        ParsedTrace trace = parser.parse(
                "\tat java.base/java.lang.String.length(String.java:100)\n");
        StackFrame frame = trace.frames().get(0);
        assertThat(frame.rawClassFqn()).isEqualTo("java.lang.String");
        assertThat(frame.normalizedClassFqn()).isEqualTo("java.lang.String");
        assertThat(frame.resolutionMember()).isEqualTo("length");
        assertThat(frame.line()).isEqualTo(100);
    }

    @Test
    void appClassloaderDoubleSlashPrefixIsStripped() {
        ParsedTrace trace = parser.parse("\tat app//com.x.Foo.bar(Foo.java:5)\n");
        StackFrame frame = trace.frames().get(0);
        assertThat(frame.rawClassFqn()).isEqualTo("com.x.Foo");
        assertThat(frame.normalizedClassFqn()).isEqualTo("com.x.Foo");
        assertThat(frame.line()).isEqualTo(5);
    }

    @Test
    void loaderModuleAndVersionedPrefixFormsAreStripped() {
        ParsedTrace trace = parser.parse("""
                \tat com.ex.Loader/mymod//com.x.Foo.bar(Foo.java:5)
                \tat loader/mod@1.0/com.x.Foo.bar(Foo.java:6)
                """);
        assertThat(trace.frames()).hasSize(2);
        assertThat(trace.frames().get(0).rawClassFqn()).isEqualTo("com.x.Foo");
        assertThat(trace.frames().get(1).rawClassFqn()).isEqualTo("com.x.Foo");
        assertThat(trace.frames().get(1).line()).isEqualTo(6);
    }

    @Test
    void modernLambdaClassTokensWithHexIdParseAsSyntheticNeverUnparsed() {
        ParsedTrace trace = parser.parse("""
                \tat com.x.Foo$$Lambda$12/0x0000000800c01040.run(Unknown Source)
                \tat com.x.Foo$$Lambda/0x00000008011d2b00.accept(Unknown Source)
                """);
        assertThat(trace.frames()).hasSize(2);
        assertThat(trace.parseStats().unparsed()).isEmpty();
        StackFrame numbered = trace.frames().get(0);
        assertThat(numbered.syntheticClass()).isTrue();
        assertThat(numbered.rawClassFqn()).isEqualTo("com.x.Foo$$Lambda$12/0x0000000800c01040");
        assertThat(numbered.rawMember()).isEqualTo("run");
        StackFrame jdk21 = trace.frames().get(1);
        assertThat(jdk21.syntheticClass()).isTrue();
        assertThat(jdk21.rawClassFqn()).isEqualTo("com.x.Foo$$Lambda/0x00000008011d2b00");
    }

    // ===== T012 — adversarial matrix =====

    @Test
    void logPrefixNoiseBeforeAnchorsIsIgnoredForFramesCausesAndElisions() {
        ParsedTrace trace = parser.parse("""
                2026-06-11 02:14:07,123 ERROR [http-nio-8080-exec-3] c.x.Foo - \tat com.x.Foo.bar(Foo.java:7)
                2026-06-11 02:14:07,124 ERROR [http-nio-8080-exec-3] c.x.Foo - Caused by: java.lang.IllegalStateException: deep
                2026-06-11 02:14:07,125 ERROR [http-nio-8080-exec-3] c.x.Foo - \tat com.x.Bar.baz(Bar.java:9)
                2026-06-11 02:14:07,126 ERROR [http-nio-8080-exec-3] c.x.Foo - \t... 3 more
                """);
        assertThat(trace.frames()).hasSize(2);
        assertThat(trace.frames().get(0).rawClassFqn()).isEqualTo("com.x.Foo");
        assertThat(trace.frames().get(0).line()).isEqualTo(7);
        assertThat(trace.sections()).hasSize(2);
        assertThat(trace.sections().get(1).headerType()).isEqualTo("java.lang.IllegalStateException");
        assertThat(trace.sections().get(1).elisions()).containsExactly(new ParsedTrace.ElisionMarker(3));
    }

    @Test
    void logFrameworkSuffixAfterTheClosingParenIsTolerated() {
        ParsedTrace trace = parser.parse(
                "\tat com.x.Foo.bar(Foo.java:5) ~[classes/:na]\n");
        assertThat(trace.frames()).hasSize(1);
        assertThat(trace.frames().get(0).line()).isEqualTo(5);
    }

    @Test
    void proseContainingAtWithoutTheStrictShapeIsRecordedUnparsedNotAFrame() {
        ParsedTrace trace = parser.parse("""
                java.lang.RuntimeException: x
                \tat com.x.Foo.bar(Foo.java:5)
                failed at step 3 (config.yml:12)
                """);
        assertThat(trace.frames()).hasSize(1);
        assertThat(trace.parseStats().unparsed()).hasSize(1);
        ParsedTrace.UnparsedLine unparsed = trace.parseStats().unparsed().get(0);
        assertThat(unparsed.text()).isEqualTo("failed at step 3 (config.yml:12)");
        assertThat(unparsed.sectionIndex()).isEqualTo(0);
    }

    @Test
    void twoConcatenatedTracesYieldTwoDepthZeroPrimarySections() {
        ParsedTrace trace = parser.parse("""
                java.lang.RuntimeException: first
                \tat com.x.A.a(A.java:1)
                java.lang.IllegalStateException: second
                \tat com.x.B.b(B.java:2)
                """);
        assertThat(trace.sections()).hasSize(2);
        assertThat(trace.sections().get(0).depth()).isEqualTo(0);
        assertThat(trace.sections().get(1).depth()).isEqualTo(0);
        assertThat(trace.sections().get(1).headerType()).isEqualTo("java.lang.IllegalStateException");
        assertThat(trace.sections().get(1).parentSection()).isNull();
        assertThat(trace.frames().get(1).sectionIndex()).isEqualTo(1);
    }

    @Test
    void crlfAndTrailingWhitespaceClassifyIdenticallyToBareNewlines() {
        String unix = "java.lang.RuntimeException: x\n\tat com.x.Foo.bar(Foo.java:5)\n";
        String windows = "java.lang.RuntimeException: x\r\n\tat com.x.Foo.bar(Foo.java:5)   \r\n";
        ParsedTrace fromUnix = parser.parse(unix);
        ParsedTrace fromWindows = parser.parse(windows);
        assertThat(fromWindows.frames()).hasSize(1);
        StackFrame uf = fromUnix.frames().get(0);
        StackFrame wf = fromWindows.frames().get(0);
        // rawLine differs (verbatim preserves \r / spaces); every CLASSIFIED field is identical.
        assertThat(wf.rawClassFqn()).isEqualTo(uf.rawClassFqn());
        assertThat(wf.rawMember()).isEqualTo(uf.rawMember());
        assertThat(wf.line()).isEqualTo(uf.line());
        assertThat(fromWindows.sections().get(0).headerType())
                .isEqualTo(fromUnix.sections().get(0).headerType());
        assertThat(fromWindows.parseStats().unparsed()).isEmpty();
    }

    @Test
    void headerOnlyInputIsAZeroFrameSuccessAndRandomNoiseIsUnparsedWithoutStoppingTheParse() {
        ParsedTrace headerOnly = parser.parse("java.lang.OutOfMemoryError: heap\n");
        assertThat(headerOnly.sections()).hasSize(1);
        assertThat(headerOnly.frames()).isEmpty();

        ParsedTrace noisy = parser.parse("""
                java.lang.RuntimeException: x
                \tat com.x.A.a(A.java:1)
                %%% random garbage that matches nothing %%%
                \tat com.x.B.b(B.java:2)
                """);
        assertThat(noisy.frames()).hasSize(2);
        assertThat(noisy.parseStats().unparsed()).hasSize(1);
        assertThat(noisy.parseStats().inputLines()).isEqualTo(4);
    }

    @Test
    void firstContentLineThatIsNotHeaderShapedIsUnparsedAndFramesStillParseHeaderless() {
        ParsedTrace trace = parser.parse("""
                some pasted prose
                \tat com.x.Foo.bar(Foo.java:5)
                """);
        assertThat(trace.parseStats().unparsed()).hasSize(1);
        assertThat(trace.parseStats().unparsed().get(0).sectionIndex()).isEqualTo(-1);
        assertThat(trace.sections()).hasSize(1);
        assertThat(trace.sections().get(0).headerType()).isNull();
        assertThat(trace.frames()).hasSize(1);
    }

    @Test
    void truncatedMidLineFrameFailsTheAnchorAndIsUnparsed() {
        // The truncated final line has no closing ')' → not a frame; after ≥1 frame it is not
        // header-shaped either → recorded unparsed (FR-014: never silently dropped).
        ParsedTrace trace = parser.parse(
                "java.lang.RuntimeException: x\n\tat com.x.Foo.bar(Foo.java:5)\n\tat com.x.Foo.baz(Foo.ja");
        assertThat(trace.frames()).hasSize(1);
        assertThat(trace.parseStats().unparsed()).hasSize(1);
        assertThat(trace.parseStats().unparsed().get(0).sectionIndex()).isEqualTo(0);
    }

    @Test
    void nonAnchorLineDirectlyAfterAHeaderIsMessageContinuationEvenWhenItLooksLikeNoise() {
        // The pinned FR-014/FR-015 rule: ANY non-anchor line after a recognized header, before the
        // section's first frame/elision, is message continuation (multi-line exception messages).
        ParsedTrace trace = parser.parse(
                "java.lang.RuntimeException: x\n\tat com.x.Foo.bar(Foo.ja\n\tat com.x.Foo.bar(Foo.java:5)\n");
        assertThat(trace.sections().get(0).headerMessage()).isEqualTo("x\n\tat com.x.Foo.bar(Foo.ja");
        assertThat(trace.frames()).hasSize(1);
        assertThat(trace.parseStats().unparsed()).isEmpty();
    }

    // ===== T013 — caps + determinism =====

    @Test
    void frameCapStopsAtExactlyThreeHundredFramesWithDeterministicPrefixSemantics() {
        StringBuilder input = new StringBuilder("java.lang.RuntimeException: many\n");
        for (int i = 0; i < 350; i++) {
            input.append("\tat com.x.Foo.m").append(i).append("(Foo.java:").append(i + 1).append(")\n");
        }
        ParsedTrace trace = parser.parse(input.toString());

        assertThat(trace.frames()).hasSize(StackTraceParser.MAX_FRAMES);
        ParsedTrace.Truncation truncation = trace.parseStats().truncation();
        assertThat(truncation).isNotNull();
        assertThat(truncation.capKind()).isEqualTo(ParsedTrace.Truncation.CAP_FRAMES);
        assertThat(truncation.parsedFrames()).isEqualTo(StackTraceParser.MAX_FRAMES);
        assertThat(truncation.rawSizeBytes())
                .isEqualTo(input.toString().getBytes(StandardCharsets.UTF_8).length);
        // The 300th frame is the last parsed; the 301st line onward is beyond the prefix.
        assertThat(trace.frames().get(299).rawMember()).isEqualTo("m299");
        assertThat(trace.parseStats().inputLines()).isEqualTo(301); // header + 300 frames.
    }

    @Test
    void byteCapVariantWinsWhenItBitesBeforeTheFrameCapAndRecordsExactFields() {
        // ~30KB header + ~30KB frame lines: the 65,536-byte cap cuts inside frame `two`,
        // truncating at the last complete line → exactly one parsed frame, exact byte accounting.
        String filler = "x".repeat(30_000);
        String header = "java.lang.RuntimeException: " + filler + "\n";
        String frameOne = "\tat com.x.Foo.one(Foo.java:1) ~[" + filler + "]\n";
        String input = header + frameOne + "\tat com.x.Foo.two(Foo.java:2) ~[" + filler + "]\n";
        ParsedTrace trace = parser.parse(input);
        ParsedTrace.Truncation truncation = trace.parseStats().truncation();
        assertThat(truncation).isNotNull();
        assertThat(truncation.capKind()).isEqualTo(ParsedTrace.Truncation.CAP_BYTES);
        assertThat(truncation.rawSizeBytes())
                .isEqualTo(input.getBytes(StandardCharsets.UTF_8).length);
        // The cut lands on the newline ending frame `one` (the last complete line within the cap).
        assertThat(truncation.parsedBytes())
                .isEqualTo(header.getBytes(StandardCharsets.UTF_8).length
                        + frameOne.getBytes(StandardCharsets.UTF_8).length - 1);
        assertThat(truncation.parsedFrames()).isEqualTo(1);
        assertThat(trace.frames()).hasSize(1);
        assertThat(trace.frames().get(0).rawMember()).isEqualTo("one");
    }

    @Test
    void emptyAndWhitespaceOnlyInputsYieldZeroSectionsFramesAndLinesAccounted() {
        ParsedTrace empty = parser.parse("");
        assertThat(empty.sections()).isEmpty();
        assertThat(empty.frames()).isEmpty();
        assertThat(empty.parseStats().inputLines()).isEqualTo(0);

        ParsedTrace blank = parser.parse("   \n\t\n");
        assertThat(blank.sections()).isEmpty();
        assertThat(blank.frames()).isEmpty();
        assertThat(blank.parseStats().inputLines()).isEqualTo(2);
        assertThat(blank.parseStats().unparsed()).isEmpty();
    }

    @Test
    void identicalInputBytesProduceIdenticalParseOutputOnRepeatedRuns() {
        String input = """
                Exception in thread "pool-1" java.lang.RuntimeException: outer
                \tat app//com.x.Foo$Inner.lambda$run$2(Foo.java:88)
                \tat java.base/java.util.Optional.map(Optional.java:260)
                Caused by: java.io.IOException: io
                \tat com.x.Bar.<init>(Bar.java:12)
                \t... 9 more
                noise line
                """;
        ParsedTrace first = parser.parse(input);
        ParsedTrace second = parser.parse(input);
        assertThat(second).isEqualTo(first); // records: full deep equality, pure function (FR-016).
        assertThat(first.frames()).hasSize(3);
        assertThat(first.parseStats().unparsed()).hasSize(1);
    }
}
