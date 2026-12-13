package io.effective.retrieval.plugin.java;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/**
 * Feature 241 T015 (FR-013): the recall-miss scan finds the top-level type's FQN on the parse-failure
 * path, and a no-false-positive guarantee for enums/records/annotations/package-info comes from the scan
 * itself plus the detector being invoked ONLY on parse failure.
 */
class RecallMissDetectorTest {

    @Test
    void findsFqnForTopLevelClassWithModernSyntax() {
        String src = "package com.acme.svc;\n"
                + "public sealed class SourceFragmentService permits A {\n"
                + "  String pick(java.util.List<String> xs) { return xs.getFirst(); }\n"
                + "}\n";
        assertThat(RecallMissDetector.scanSource(src, Path.of("SourceFragmentService.java")))
                .contains("com.acme.svc.SourceFragmentService");
    }

    @Test
    void findsFqnForTopLevelInterfaceAndRecordAndEnumAndAnnotation() {
        assertThat(RecallMissDetector.scanSource("package p; interface Repo {}", Path.of("Repo.java")))
                .contains("p.Repo");
        assertThat(RecallMissDetector.scanSource("package p; public record Point(int x) {}", Path.of("Point.java")))
                .contains("p.Point");
        assertThat(RecallMissDetector.scanSource("package p; enum Color { RED }", Path.of("Color.java")))
                .contains("p.Color");
        assertThat(RecallMissDetector.scanSource("package p; public @interface Tag {}", Path.of("Tag.java")))
                .contains("p.Tag");
    }

    @Test
    void noTypeDeclarationYieldsEmpty() {
        // A file with only a package + import + comment declares no type.
        assertThat(RecallMissDetector.scanSource(
                "package p;\nimport java.util.List;\n// just a comment", Path.of("X.java")))
                .isEmpty();
    }

    @Test
    void packageInfoNeverYieldsAType() {
        assertThat(RecallMissDetector.scanSource(
                "package p;", Path.of("package-info.java")))
                .isEmpty();
    }

    @Test
    void commentedOutDeclarationIsIgnored() {
        assertThat(RecallMissDetector.scanSource(
                "package p;\n/* class Commented {} */\n// class AlsoCommented {}\n", Path.of("Y.java")))
                .isEmpty();
    }

    @Test
    void emitsDiagnosticOnDetectMatch(@org.junit.jupiter.api.io.TempDir Path dir) throws Exception {
        Path file = dir.resolve("Bad.java");
        java.nio.file.Files.writeString(file, "package p; class Bad { void m(Object o) { } }");
        var captured = new java.util.ArrayList<io.effective.retrieval.core.api.model.Diagnostic>();

        RecallMissDetector.detect(dir, file, captured::add, "gen-1");

        assertThat(captured).hasSize(1);
        var d = captured.get(0);
        assertThat(d.code()).isEqualTo("java.recall.typed-miss");
        assertThat(d.severity()).isEqualTo(io.effective.retrieval.core.api.model.DiagnosticSeverity.WARN);
        assertThat(d.producer()).isEqualTo("java-source");
        assertThat(d.details()).containsEntry("fqn", "p.Bad").containsKey("sourcePath");
        assertThat(d.recommendedAction()).contains("languageLevel");
    }

    @Test
    void scanReadsFromDiskWhenFilePresent(@org.junit.jupiter.api.io.TempDir Path dir) throws Exception {
        Path file = dir.resolve("Disk.java");
        java.nio.file.Files.writeString(file, "package q; final class Disk {}");
        Optional<String> fqn = RecallMissDetector.scan(file);
        assertThat(fqn).contains("q.Disk");
    }
}
