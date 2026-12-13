package io.effective.retrieval.javaparse.enrich;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.javaparse.JavaParseDiagnosticCodes;
import io.effective.retrieval.javaparse.spi.TypeFacts;
import io.effective.retrieval.javaparse.spi.TypeQuery;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 241 T031 (FR-018): bytecode-root precedence (compiled-dir &gt; exploded-archive &gt; jar),
 * the multi-root same-class collision diagnostic, and the roots-capped bound.
 */
class BytecodeRootResolverTest {

    @Test
    void rootsAreOrderedByPrecedenceCompiledDirThenExplodedThenJar(@TempDir Path dir) throws IOException {
        Path compiled = Files.createDirectories(dir.resolve("target/classes"));
        Path exploded = Files.createDirectories(dir.resolve("WEB-INF/classes"));
        Path jar = Files.createFile(dir.resolve("lib.jar"));

        List<Diagnostic> sink = new ArrayList<>();
        List<BytecodeRootResolver.Root> roots = new BytecodeRootResolver()
                .resolve(dir, List.of(), List.of(), "gen-1", sink::add);

        List<BytecodeRootResolver.RootKind> kinds = roots.stream()
                .map(BytecodeRootResolver.Root::kind).toList();
        assertThat(kinds).containsExactly(
                BytecodeRootResolver.RootKind.COMPILED_DIR,
                BytecodeRootResolver.RootKind.EXPLODED_ARCHIVE,
                BytecodeRootResolver.RootKind.JAR);
        assertThat(roots.get(0).path()).isEqualTo(compiled.toAbsolutePath().normalize());
        assertThat(roots.get(1).path()).isEqualTo(exploded.toAbsolutePath().normalize());
        assertThat(roots.get(2).path()).isEqualTo(jar.toAbsolutePath().normalize());
    }

    @Test
    void rootsCapEmitsCappedDiagnosticAndTruncates(@TempDir Path dir) throws IOException {
        List<Path> jars = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            jars.add(Files.createFile(dir.resolve("lib" + i + ".jar")));
        }
        List<Diagnostic> sink = new ArrayList<>();
        // cap = 3: 5 explicit jars exceed it.
        List<BytecodeRootResolver.Root> roots = new BytecodeRootResolver(3)
                .resolve(dir, List.of(), jars, "gen-1", sink::add);

        assertThat(roots).hasSize(3);
        List<Diagnostic> capped = sink.stream()
                .filter(d -> JavaParseDiagnosticCodes.ASM_ROOTS_CAPPED.equals(d.code())).toList();
        assertThat(capped).hasSize(1);
        assertThat(capped.get(0).details()).containsEntry("cap", 3).containsEntry("seen", 5);
    }

    @Test
    void sameClassInTwoRootsKeepsCompiledDirAndEmitsCollision(@TempDir Path dir) throws IOException {
        // Compile the same class into a compiled-dir AND a jar-substitute exploded dir; the compiled-dir
        // copy (higher precedence) wins and a root-collision diagnostic fires.
        BytecodeFixtures.Source dup = new BytecodeFixtures.Source(
                "com.ex.Dup", "package com.ex; public class Dup {}");
        Path compiled = BytecodeFixtures.compile(dir.resolve("a"), dir.resolve("target/classes"), List.of(dup));
        Path exploded = BytecodeFixtures.compile(dir.resolve("b"), dir.resolve("WEB-INF/classes"), List.of(dup));
        assertThat(Files.exists(compiled.resolve("com/ex/Dup.class"))).isTrue();
        assertThat(Files.exists(exploded.resolve("com/ex/Dup.class"))).isTrue();

        List<Diagnostic> sink = new ArrayList<>();
        AsmBytecodeEnricher enricher = AsmBytecodeEnricher.forRun(
                BytecodeFixtures.context(dir, sink),
                new BytecodeRootResolver(),
                List.of(compiled, exploded), List.of());

        TypeFacts facts = enricher.resolveType(new TypeQuery("com.ex.Dup")).orElseThrow();
        // The chosen fact is from the compiled-dir root (higher precedence).
        assertThat(facts.provenance().bytecodePath().orElseThrow())
                .startsWith(compiled.toAbsolutePath().normalize().toString());

        List<Diagnostic> collisions = sink.stream()
                .filter(d -> JavaParseDiagnosticCodes.ASM_ROOT_COLLISION.equals(d.code())).toList();
        assertThat(collisions).hasSize(1);
        assertThat(collisions.get(0).details()).containsEntry("fqn", "com.ex.Dup");
    }
}
