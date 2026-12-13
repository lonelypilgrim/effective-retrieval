package io.effective.retrieval.javaparse.enrich;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.javaparse.JavaParseDiagnosticCodes;
import io.effective.retrieval.javaparse.spi.CallSiteQuery;
import io.effective.retrieval.javaparse.spi.TypeQuery;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Jar and exploded {@code WEB-INF/classes} roots catalog zip/class entry NAMES; type facts and call
 * bodies both load on first query. Compiled {@code target/classes} does the same.
 *
 * <p><b>This class previously asserted that jar and exploded roots return NO call facts</b> — it came
 * from the source branch, where making those roots catalogs dropped their method bodies outright, and
 * the assertion pinned that regression as the expected answer. A review caught it: before this
 * feature both lanes fed the call index eagerly, so the change silently switched off ASM call
 * retargeting and minting for anything hosted in a jar or a WAR, and FR-028's "identical facts for
 * every query" was false. The heap win never required losing the facts — only moving them off the
 * eager index — so they are loaded per owner now, and this class asserts they are PRESENT.
 */
class AsmJarSkipCodeTest {

    private static final BytecodeFixtures.Source BASE = new BytecodeFixtures.Source(
            "com.ex.Base", "package com.ex; public class Base { public void greet() {} }");
    private static final BytecodeFixtures.Source CHILD = new BytecodeFixtures.Source(
            "com.ex.Child", "package com.ex; public class Child extends Base {}");
    private static final BytecodeFixtures.Source CALLER = new BytecodeFixtures.Source(
            "com.ex.InheritedCaller",
            "package com.ex; public class InheritedCaller { void run(Child c) { c.greet(); } }");
    private static final BytecodeFixtures.Source NESTED_CALLER = new BytecodeFixtures.Source(
            "com.ex.Outer",
            "package com.ex; public class Outer { public static class Inner "
                    + "{ void run(Child c) { c.greet(); } } }");

    @Test
    void jarRootKeepsTypeFactsAndLoadsCallBodiesOnDemand(@TempDir Path dir) throws IOException {
        Path jar = BytecodeFixtures.jar(dir.resolve("j"), dir.resolve("lib/dep.jar"),
                List.of(BASE, CHILD, CALLER));
        List<Diagnostic> sink = new ArrayList<>();
        AsmBytecodeEnricher enricher = AsmBytecodeEnricher.forRun(
                BytecodeFixtures.context(dir, sink), new BytecodeRootResolver(), List.of(), List.of(jar));

        assertThat(enricher.resolveType(new TypeQuery("com.ex.Child"))).isPresent();
        assertThat(enricher.resolveType(new TypeQuery("com.ex.Child")).orElseThrow().superType())
                .contains("com.ex.Base");
        assertThat(enricher.resolveCallSite(
                new CallSiteQuery("com.ex.InheritedCaller", "run", 1, "greet", 0)))
                .as("a jar-hosted owner's call site resolves — loaded from the jar entry on demand, "
                        + "not held in an eager index (FR-028)")
                .isPresent();
    }

    @Test
    void explodedArchiveCatalogsTypesAndLoadsCallBodiesOnDemand(@TempDir Path dir) throws IOException {
        Path exploded = BytecodeFixtures.compile(dir, dir.resolve("WEB-INF/classes"),
                List.of(BASE, CHILD, CALLER));
        List<Diagnostic> sink = new ArrayList<>();
        AsmBytecodeEnricher enricher = AsmBytecodeEnricher.forRun(
                BytecodeFixtures.context(dir, sink), new BytecodeRootResolver(), List.of(exploded), List.of());

        assertThat(enricher.resolveType(new TypeQuery("com.ex.Child"))).isPresent();
        assertThat(enricher.resolveCallSite(
                new CallSiteQuery("com.ex.InheritedCaller", "run", 1, "greet", 0)))
                .as("an exploded-archive owner's call site resolves too — this lane fed the call "
                        + "index eagerly before 347 and must not lose facts to the catalog change")
                .isPresent();
    }

    /**
     * Round-4 review C-1: every case above uses only TOP-LEVEL classes, which is precisely why they
     * passed while nested callers were broken. A nested class's bytecode name keeps {@code $}
     * ({@code com.ex.Outer$Inner}) and that is how the jar and exploded catalogs are keyed, but
     * {@code callIndexFor} is queried in the SOURCE form ({@code com.ex.Outer.Inner}, the form
     * {@code JavaCallLinkExtractor.qualifiedTypeName} builds) and canonicalizes {@code $} to
     * {@code .} before looking up. Only the compiled-directory lane stored canonical keys, so the
     * two lanes the earlier fold was written for still missed — silently, with no diagnostic. All
     * three lanes are asserted together here: the defect was a DIVERGENCE between them, and a test
     * that exercises one lane cannot see it.
     */
    @Test
    void nestedClassCallersResolveInEveryRootKind(@TempDir Path dir) throws IOException {
        CallSiteQuery nested = new CallSiteQuery("com.ex.Outer.Inner", "run", 1, "greet", 0);

        Path jarDir = dir.resolve("jar-case");
        Path jar = BytecodeFixtures.jar(jarDir.resolve("j"), jarDir.resolve("lib/dep.jar"),
                List.of(BASE, CHILD, NESTED_CALLER));
        AsmBytecodeEnricher jarEnricher = AsmBytecodeEnricher.forRun(
                BytecodeFixtures.context(jarDir, new ArrayList<>()), new BytecodeRootResolver(),
                List.of(), List.of(jar));
        assertThat(jarEnricher.resolveCallSite(nested))
                .as("nested caller in a JAR root")
                .isPresent();

        Path warDir = dir.resolve("war-case");
        Path exploded = BytecodeFixtures.compile(warDir, warDir.resolve("WEB-INF/classes"),
                List.of(BASE, CHILD, NESTED_CALLER));
        AsmBytecodeEnricher warEnricher = AsmBytecodeEnricher.forRun(
                BytecodeFixtures.context(warDir, new ArrayList<>()), new BytecodeRootResolver(),
                List.of(exploded), List.of());
        assertThat(warEnricher.resolveCallSite(nested))
                .as("nested caller in an EXPLODED_ARCHIVE root")
                .isPresent();

        Path dirCase = dir.resolve("dir-case");
        BytecodeFixtures.compile(dirCase, dirCase.resolve("target/classes"),
                List.of(BASE, CHILD, NESTED_CALLER));
        AsmBytecodeEnricher dirEnricher =
                AsmBytecodeEnricher.forRun(BytecodeFixtures.context(dirCase, new ArrayList<>()));
        assertThat(dirEnricher.resolveCallSite(nested))
                .as("nested caller in a compiled directory root — the lane that already worked, "
                        + "asserted here so the three lanes are compared, not just spot-checked")
                .isPresent();
    }

    /**
     * Round-4 review I-1. Versioned entries under {@code META-INF/versions/N/} are not catalogued —
     * {@code classEntryToFqn} drops the whole {@code META-INF/} namespace — where the pre-347 eager
     * index read them, so a versioned variant could supply the enriched supertype and collide with
     * its own base class. Not cataloguing them is the answer a source-level graph wants, but it is
     * a real difference from the implementation FR-028 claims parity with, so it must be PUBLISHED.
     * This asserts the disclosure fires with an honest count, and that a plain jar stays silent.
     */
    @Test
    void multiReleaseEntriesAreSkippedAndSaidSo(@TempDir Path dir) throws IOException {
        Path plain = BytecodeFixtures.jar(dir.resolve("p"), dir.resolve("lib/plain.jar"),
                List.of(BASE, CHILD));
        List<Diagnostic> plainSink = new ArrayList<>();
        AsmBytecodeEnricher.forRun(BytecodeFixtures.context(dir, plainSink),
                new BytecodeRootResolver(), List.of(), List.of(plain));
        assertThat(BytecodeFixtures.withCode(
                plainSink, JavaParseDiagnosticCodes.ASM_MULTI_RELEASE_SKIPPED))
                .as("a jar with no versioned entries must not emit the disclosure")
                .isEmpty();

        Path mr = dir.resolve("lib/mr.jar");
        Files.copy(plain, mr);
        addVersionedCopies(plain, mr, List.of("com/ex/Base.class", "com/ex/Child.class"), 9);

        List<Diagnostic> sink = new ArrayList<>();
        AsmBytecodeEnricher.forRun(
                BytecodeFixtures.context(dir, sink), new BytecodeRootResolver(), List.of(), List.of(mr));
        List<Diagnostic> disclosed =
                BytecodeFixtures.withCode(sink, JavaParseDiagnosticCodes.ASM_MULTI_RELEASE_SKIPPED);
        assertThat(disclosed).as("exactly one disclosure per root").hasSize(1);
        assertThat(disclosed.get(0).severity()).isEqualTo(DiagnosticSeverity.INFO);
        assertThat(disclosed.get(0).details())
                .as("the count is the number of versioned entries actually skipped, not a flag")
                .containsEntry("skippedEntries", "2");
    }

    /** Rewrite {@code source} into {@code target}, adding a {@code META-INF/versions/N/} copy of each named entry. */
    private static void addVersionedCopies(Path source, Path target, List<String> entries, int version)
            throws IOException {
        java.util.Map<String, byte[]> all = new java.util.LinkedHashMap<>();
        try (java.util.zip.ZipInputStream in =
                new java.util.zip.ZipInputStream(Files.newInputStream(source))) {
            for (java.util.zip.ZipEntry e = in.getNextEntry(); e != null; e = in.getNextEntry()) {
                all.put(e.getName(), in.readAllBytes());
            }
        }
        for (String entry : entries) {
            byte[] bytes = all.get(entry);
            assertThat(bytes).as("fixture entry %s exists", entry).isNotNull();
            all.put("META-INF/versions/" + version + "/" + entry, bytes);
        }
        try (java.util.zip.ZipOutputStream out =
                new java.util.zip.ZipOutputStream(Files.newOutputStream(target))) {
            for (java.util.Map.Entry<String, byte[]> e : all.entrySet()) {
                out.putNextEntry(new java.util.zip.ZipEntry(e.getKey()));
                out.write(e.getValue());
                out.closeEntry();
            }
        }
    }

    @Test
    void directoryRootStillIndexesCallBodies(@TempDir Path dir) throws IOException {
        BytecodeFixtures.compile(dir, dir.resolve("target/classes"), List.of(BASE, CHILD, CALLER));
        List<Diagnostic> sink = new ArrayList<>();
        AsmBytecodeEnricher enricher = AsmBytecodeEnricher.forRun(BytecodeFixtures.context(dir, sink));

        assertThat(enricher.resolveCallSite(
                new CallSiteQuery("com.ex.InheritedCaller", "run", 1, "greet", 0))).isPresent();
    }
}
