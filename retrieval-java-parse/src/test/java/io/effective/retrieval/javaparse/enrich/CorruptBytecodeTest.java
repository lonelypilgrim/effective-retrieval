package io.effective.retrieval.javaparse.enrich;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.javaparse.JavaParseDiagnosticCodes;
import io.effective.retrieval.javaparse.spi.EnricherContext;
import io.effective.retrieval.javaparse.spi.TypeQuery;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 241 T032: a corrupt/unreadable {@code .class} or jar is SKIPPED with a diagnostic (never
 * thrown), and a total index-build failure DISABLES the enricher with a diagnostic rather than failing
 * the run.
 */
class CorruptBytecodeTest {

    private static final BytecodeFixtures.Source GOOD = new BytecodeFixtures.Source(
            "com.ex.Good", "package com.ex; public class Good {}");

    @Test
    void corruptClassFileIsSkippedWithDiagnosticAndGoodClassStillIndexed(@TempDir Path dir)
            throws IOException {
        Path classes = BytecodeFixtures.compile(dir, dir.resolve("target/classes"), List.of(GOOD));
        // Write garbage bytes into a .class file: ASM ClassReader will throw, the enricher must skip it.
        Path corrupt = classes.resolve("com/ex/Corrupt.class");
        Files.write(corrupt, new byte[] {1, 2, 3, 4, 5, 6, 7, 8});

        List<Diagnostic> sink = new ArrayList<>();
        EnricherContext context = BytecodeFixtures.context(dir, sink);
        AsmBytecodeEnricher enricher = AsmBytecodeEnricher.forRun(context);

        // The good class is still resolvable; the run did not throw.
        assertThat(enricher.resolveType(new TypeQuery("com.ex.Good"))).isPresent();
        List<Diagnostic> skipped = BytecodeFixtures.withCode(sink, JavaParseDiagnosticCodes.ASM_SKIPPED);
        assertThat(skipped).anySatisfy(d ->
                assertThat(d.details()).containsEntry("reason", "corrupt-bytecode"));
    }

    @Test
    void corruptJarIsSkippedWithDiagnostic(@TempDir Path dir) throws IOException {
        Path classes = BytecodeFixtures.compile(dir, dir.resolve("target/classes"), List.of(GOOD));
        Path corruptJar = dir.resolve("broken.jar");
        Files.write(corruptJar, new byte[] {9, 9, 9, 9});

        List<Diagnostic> sink = new ArrayList<>();
        AsmBytecodeEnricher enricher = AsmBytecodeEnricher.forRun(
                BytecodeFixtures.context(dir, sink), new BytecodeRootResolver(),
                List.of(classes), List.of(corruptJar));

        assertThat(enricher.resolveType(new TypeQuery("com.ex.Good"))).isPresent();
        assertThat(BytecodeFixtures.withCode(sink, JavaParseDiagnosticCodes.ASM_SKIPPED))
                .anySatisfy(d -> assertThat(d.details()).containsEntry("reason", "corrupt-bytecode"));
    }

    @Test
    void indexBuildFailureDisablesEnricherWithDiagnostic(@TempDir Path dir) {
        // A root resolver that throws simulates a catastrophic discovery failure.
        BytecodeRootResolver throwing = new BytecodeRootResolver() {
            @Override
            public List<Root> resolve(Path projectRoot, List<Path> explicitRoots, List<Path> explicitJars,
                    String generationId, java.util.function.Consumer<Diagnostic> diagnosticSink) {
                throw new IllegalStateException("boom");
            }
        };
        List<Diagnostic> sink = new ArrayList<>();
        EnricherContext context = BytecodeFixtures.context(dir, sink);
        AsmBytecodeEnricher enricher = AsmBytecodeEnricher.forRun(context, throwing, List.of(), List.of());

        assertThat(enricher.isAvailable(context)).isFalse();
        assertThat(BytecodeFixtures.withCode(sink, JavaParseDiagnosticCodes.ASM_SKIPPED))
                .anySatisfy(d -> assertThat(d.details()).containsEntry("reason", "index-build-failure"));
    }
}
