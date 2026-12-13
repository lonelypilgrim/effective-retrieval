package io.effective.retrieval.plugin.java;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Diagnostic;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 241 (FR-013): the recall-miss SCAN's text-recognition branches that {@link RecallMissDetectorTest}
 * does not cover — the FIRST top-level type wins among several, modifier/annotation prefixes before the
 * keyword, an unpackaged file (simple-name FQN), the {@code @ interface} spacing variant, a block comment
 * that masks a real type that follows, and the on-disk read-failure fallback to empty.
 */
class RecallMissDetectorScanTest {

    @Test
    void firstTopLevelTypeWinsAmongMultipleDeclarations() {
        // A file declaring two top-level types: the scan reports the FIRST (it keys the recall miss by the
        // file's leading declared type).
        String src = "package com.acme;\n"
                + "class FirstType {}\n"
                + "class SecondType {}\n";
        assertThat(RecallMissDetector.scanSource(src, Path.of("FirstType.java")))
                .contains("com.acme.FirstType");
    }

    @Test
    void enumDeclaredBeforeClassIsTheFirstMatch() {
        String src = "package com.acme; enum Mode { A, B } class Helper {}";
        assertThat(RecallMissDetector.scanSource(src, Path.of("Mode.java")))
                .contains("com.acme.Mode");
    }

    @Test
    void modifiersAndAnnotationsBeforeKeywordDoNotBreakRecognition() {
        String src = "package com.acme;\n"
                + "@Deprecated\n"
                + "public final class Annotated {}\n";
        assertThat(RecallMissDetector.scanSource(src, Path.of("Annotated.java")))
                .contains("com.acme.Annotated");
    }

    @Test
    void unpackagedFileYieldsSimpleNameFqn() {
        // No package declaration => the FQN is just the simple name.
        assertThat(RecallMissDetector.scanSource("class NoPkg {}", Path.of("NoPkg.java")))
                .contains("NoPkg");
    }

    @Test
    void annotationTypeWithSpaceAfterAtIsRecognized() {
        // The pattern allows "@ interface" with optional whitespace after the @.
        assertThat(RecallMissDetector.scanSource("package p; public @ interface Spaced {}",
                Path.of("Spaced.java")))
                .contains("p.Spaced");
    }

    @Test
    void blockCommentBeforeRealTypeIsStrippedAndRealTypeFound() {
        String src = "package p;\n/* class FakeCommented {} */\npublic class RealType {}\n";
        assertThat(RecallMissDetector.scanSource(src, Path.of("RealType.java")))
                .contains("p.RealType");
    }

    @Test
    void scanOfUnreadableFileYieldsEmptyNotThrows(@TempDir Path dir) {
        // A path that does not exist => readString fails internally and scan returns empty (no throw).
        assertThat(RecallMissDetector.scan(dir.resolve("Absent.java"))).isEmpty();
    }

    @Test
    void detectEmitsNothingWhenScanFindsNoType(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("OnlyComments.java");
        Files.writeString(file, "package p;\n// no real type here\n");
        List<Diagnostic> captured = new ArrayList<>();

        RecallMissDetector.detect(dir, file, captured::add, "gen-1");

        // No top-level type => no recall-miss diagnostic (no false positive).
        assertThat(captured).isEmpty();
    }

    @Test
    void detectSourcePathIsRelativeToProjectRoot(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("src/main/java/com/acme/Deep.java");
        Files.createDirectories(file.getParent());
        Files.writeString(file, "package com.acme; class Deep {}");
        List<Diagnostic> captured = new ArrayList<>();

        RecallMissDetector.detect(dir, file, captured::add, "gen-1");

        assertThat(captured).hasSize(1);
        // The recorded sourcePath is project-relative (forward-slashed), naming the deep path.
        String sourcePath = String.valueOf(captured.get(0).details().get("sourcePath"));
        assertThat(sourcePath).isEqualTo("src/main/java/com/acme/Deep.java");
        assertThat(captured.get(0).sourceLocation()).isEqualTo(sourcePath);
    }
}
