package io.effective.retrieval.javaparse.enrich;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.javaparse.JavaParseDiagnosticCodes;
import io.effective.retrieval.javaparse.spi.TypeFacts;
import io.effective.retrieval.javaparse.spi.TypeQuery;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 241 T030 (FR-008): when a source file is newer than its compiled {@code .class}, the bytecode
 * fact's provenance flags {@code sourceNewerThanBytecode=true} and a {@code java.parse.asm.stale} WARN
 * is emitted.
 */
class AsmStalenessTest {

    private static final BytecodeFixtures.Source FOO = new BytecodeFixtures.Source(
            "com.ex.Foo", "package com.ex; public class Foo {}");

    @Test
    void sourceNewerThanClassFlagsStaleAndWarns(@TempDir Path dir) throws IOException {
        Path classesDir = BytecodeFixtures.compile(dir, dir.resolve("target/classes"), List.of(FOO));
        // Place a companion source next to the .class and make it newer than the .class.
        BytecodeFixtures.placeSourceBesideClasses(classesDir, List.of(FOO));
        Path classFile = classesDir.resolve("com/ex/Foo.class");
        Path sourceFile = classesDir.resolve("com/ex/Foo.java");
        Files.setLastModifiedTime(classFile, FileTime.fromMillis(1_000_000L));
        Files.setLastModifiedTime(sourceFile, FileTime.fromMillis(2_000_000L));

        List<Diagnostic> sink = new ArrayList<>();
        AsmBytecodeEnricher enricher = AsmBytecodeEnricher.forRun(BytecodeFixtures.context(dir, sink));

        TypeFacts facts = enricher.resolveType(new TypeQuery("com.ex.Foo")).orElseThrow();
        assertThat(facts.provenance().sourceNewerThanBytecode()).isTrue();

        List<Diagnostic> stale = BytecodeFixtures.withCode(sink, JavaParseDiagnosticCodes.ASM_STALE);
        assertThat(stale).hasSize(1);
        assertThat(stale.get(0).severity()).isEqualTo(DiagnosticSeverity.WARN);
        assertThat(stale.get(0).details()).containsEntry("fqn", "com.ex.Foo");
        assertThat(stale.get(0).details()).containsKey("bytecodePath");
        // FR-008 / diagnostics.md: the stale diagnostic must name the newer source file (sourcePath).
        assertThat(stale.get(0).details().get("sourcePath").toString()).endsWith("Foo.java");
    }

    @Test
    void classNewerThanSourceIsNotStale(@TempDir Path dir) throws IOException {
        Path classesDir = BytecodeFixtures.compile(dir, dir.resolve("target/classes"), List.of(FOO));
        BytecodeFixtures.placeSourceBesideClasses(classesDir, List.of(FOO));
        Path classFile = classesDir.resolve("com/ex/Foo.class");
        Path sourceFile = classesDir.resolve("com/ex/Foo.java");
        Files.setLastModifiedTime(sourceFile, FileTime.fromMillis(1_000_000L));
        Files.setLastModifiedTime(classFile, FileTime.fromMillis(2_000_000L));

        List<Diagnostic> sink = new ArrayList<>();
        AsmBytecodeEnricher enricher = AsmBytecodeEnricher.forRun(BytecodeFixtures.context(dir, sink));

        assertThat(enricher.resolveType(new TypeQuery("com.ex.Foo")).orElseThrow()
                .provenance().sourceNewerThanBytecode()).isFalse();
        assertThat(BytecodeFixtures.withCode(sink, JavaParseDiagnosticCodes.ASM_STALE)).isEmpty();
    }
}
