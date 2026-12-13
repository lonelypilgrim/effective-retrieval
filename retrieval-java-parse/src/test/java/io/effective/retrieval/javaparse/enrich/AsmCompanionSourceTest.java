package io.effective.retrieval.javaparse.enrich;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Diagnostic;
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
 * Feature 241 (FR-008): the companion-source resolution + staleness branches NOT covered by
 * {@link AsmStalenessTest} (one top-level class, newer/older). Here: a class with NO companion source is
 * never stale and carries an empty sourcePath; and a NESTED class {@code Outer$Inner.class} resolves its
 * companion by stripping the {@code $Inner} suffix to find {@code Outer.java}, so a newer {@code Outer.java}
 * flags the nested class stale.
 */
class AsmCompanionSourceTest {

    @Test
    void classWithoutCompanionSourceIsNeverStale(@TempDir Path dir) throws IOException {
        // Compile to target/classes WITHOUT placing any .java beside the .class.
        BytecodeFixtures.compile(dir, dir.resolve("target/classes"), List.of(
                new BytecodeFixtures.Source("com.ex.Lonely", "package com.ex; public class Lonely {}")));

        List<Diagnostic> sink = new ArrayList<>();
        TypeFacts facts = AsmBytecodeEnricher.forRun(BytecodeFixtures.context(dir, sink))
                .resolveType(new TypeQuery("com.ex.Lonely")).orElseThrow();

        // No companion .java => not stale, no stale WARN.
        assertThat(facts.provenance().sourceNewerThanBytecode()).isFalse();
        assertThat(BytecodeFixtures.withCode(sink, JavaParseDiagnosticCodes.ASM_STALE)).isEmpty();
    }

    @Test
    void nestedClassResolvesCompanionByStrippingDollarSuffixAndFlagsStale(@TempDir Path dir)
            throws IOException {
        // Outer with a nested Inner: compilation produces Outer.class AND Outer$Inner.class.
        Path classes = BytecodeFixtures.compile(dir, dir.resolve("target/classes"), List.of(
                new BytecodeFixtures.Source("com.ex.Outer",
                        "package com.ex; public class Outer { public static class Inner {} }")));
        // Place a single companion Outer.java beside the classes and make it NEWER than the .class files.
        Path pkg = classes.resolve("com/ex");
        Path companion = pkg.resolve("Outer.java");
        Files.writeString(companion, "package com.ex; public class Outer { public static class Inner {} }");
        Files.setLastModifiedTime(pkg.resolve("Outer.class"), FileTime.fromMillis(1_000_000L));
        Files.setLastModifiedTime(pkg.resolve("Outer$Inner.class"), FileTime.fromMillis(1_000_000L));
        Files.setLastModifiedTime(companion, FileTime.fromMillis(2_000_000L));

        List<Diagnostic> sink = new ArrayList<>();
        AsmBytecodeEnricher enricher = AsmBytecodeEnricher.forRun(BytecodeFixtures.context(dir, sink));

        // The nested class's companion source is Outer.java (the $Inner suffix is stripped), which is
        // newer => Outer$Inner is flagged stale.
        TypeFacts inner = enricher.resolveType(new TypeQuery("com.ex.Outer$Inner")).orElseThrow();
        assertThat(inner.provenance().sourceNewerThanBytecode()).isTrue();
        // The outer class is likewise stale against the same newer Outer.java.
        TypeFacts outer = enricher.resolveType(new TypeQuery("com.ex.Outer")).orElseThrow();
        assertThat(outer.provenance().sourceNewerThanBytecode()).isTrue();

        List<Diagnostic> stale = BytecodeFixtures.withCode(sink, JavaParseDiagnosticCodes.ASM_STALE);
        // Both the outer and the nested class emit a stale WARN naming the shared companion source.
        assertThat(stale).hasSize(2);
        assertThat(stale).allSatisfy(d ->
                assertThat(String.valueOf(d.details().get("sourcePath"))).endsWith("Outer.java"));
    }
}
