package io.effective.retrieval.javaparse.enrich;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Diagnostic;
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
 * Feature 347 (T073, FR-028) — the bytecode catalog's ON-DEMAND paths.
 *
 * <p>The catalog enumerates names eagerly and loads detail lazily: type facts on the first
 * {@code resolveType} for a class, call bodies on the first call query for an owner. That laziness is
 * the heap win, and it is also where a fact can go missing without anything failing — a lazy load
 * that quietly returns nothing looks exactly like a class that was never there. These tests drive
 * each lazy path, including the ones that must return empty, so "empty" is a checked outcome rather
 * than an unexamined default.
 */
class AsmCatalogLazyLoadTest {

    private static final BytecodeFixtures.Source BASE = new BytecodeFixtures.Source(
            "com.ex.Base", "package com.ex; public class Base { public void greet() {} }");
    private static final BytecodeFixtures.Source CHILD = new BytecodeFixtures.Source(
            "com.ex.Child", "package com.ex; public class Child extends Base { public void go() { greet(); } }");

    @Test
    void aTypeAbsentFromAJarCatalogResolvesToEmpty(@TempDir Path dir) throws IOException {
        Path jar = BytecodeFixtures.jar(dir.resolve("j"), dir.resolve("lib/dep.jar"), List.of(BASE, CHILD));
        AsmBytecodeEnricher enricher = enricher(dir, List.of(), List.of(jar));

        assertThat(enricher.resolveType(new TypeQuery("com.ex.NotInTheJar")))
                .as("a name the catalog never enumerated is empty, and does not attempt a load")
                .isEmpty();
    }

    @Test
    void repeatedResolutionOfTheSameJarTypeIsStableAndCached(@TempDir Path dir) throws IOException {
        Path jar = BytecodeFixtures.jar(dir.resolve("j"), dir.resolve("lib/dep.jar"), List.of(BASE, CHILD));
        AsmBytecodeEnricher enricher = enricher(dir, List.of(), List.of(jar));

        var first = enricher.resolveType(new TypeQuery("com.ex.Child"));
        var second = enricher.resolveType(new TypeQuery("com.ex.Child"));

        assertThat(first).isPresent();
        assertThat(second.orElseThrow().superType())
                .as("the second resolution comes from the loaded-facts cache and must agree with the "
                        + "first — a lazy load that differs on the second call is a fact that depends "
                        + "on call order")
                .isEqualTo(first.orElseThrow().superType());
    }

    @Test
    void aJarWhoseEntryHasVanishedResolvesToEmptyRatherThanThrowing(@TempDir Path dir) throws IOException {
        // The catalog holds names; the bytes live on disk. If the jar is replaced between
        // enumeration and load, the load must fail closed — an exception here would abort an index
        // over a detail that is, by construction, optional enrichment.
        Path jar = BytecodeFixtures.jar(dir.resolve("j"), dir.resolve("lib/dep.jar"), List.of(BASE, CHILD));
        AsmBytecodeEnricher enricher = enricher(dir, List.of(), List.of(jar));
        Files.write(jar, "not a jar any more".getBytes(java.nio.charset.StandardCharsets.UTF_8));

        assertThat(enricher.resolveType(new TypeQuery("com.ex.Child")))
                .as("a corrupt or replaced jar yields no facts and no exception")
                .isEmpty();
    }

    @Test
    void aCompiledClassesRootLoadsTypeFactsAndCallBodiesOnDemand(@TempDir Path dir) throws IOException {
        BytecodeFixtures.compile(dir, dir.resolve("target/classes"), List.of(BASE, CHILD));
        AsmBytecodeEnricher enricher = enricher(dir, List.of(dir.resolve("target/classes")), List.of());

        assertThat(enricher.resolveType(new TypeQuery("com.ex.Child")))
                .as("type facts load from the .class file on first request")
                .isPresent();
        assertThat(enricher.callsFrom(new io.effective.retrieval.javaparse.spi.CallerQuery("com.ex.Child", "go", 0)))
                .as("and the call index for that owner loads on the first call query")
                .isNotEmpty();
    }

    @Test
    void callsFromAnUnknownOwnerIsEmpty(@TempDir Path dir) throws IOException {
        BytecodeFixtures.compile(dir, dir.resolve("target/classes"), List.of(BASE, CHILD));
        AsmBytecodeEnricher enricher = enricher(dir, List.of(dir.resolve("target/classes")), List.of());

        assertThat(enricher.callsFrom(new io.effective.retrieval.javaparse.spi.CallerQuery("com.ex.NeverCompiled", "run", 0))).isEmpty();
    }

    @Test
    void aClassFileDeletedAfterCatalogingYieldsNoCallsRatherThanThrowing(@TempDir Path dir)
            throws IOException {
        BytecodeFixtures.compile(dir, dir.resolve("target/classes"), List.of(BASE, CHILD));
        AsmBytecodeEnricher enricher = enricher(dir, List.of(dir.resolve("target/classes")), List.of());
        Files.delete(dir.resolve("target/classes/com/ex/Child.class"));

        assertThat(enricher.callsFrom(new io.effective.retrieval.javaparse.spi.CallerQuery("com.ex.Child", "go", 0)))
                .as("the disk tier is the store; if it disappears the answer is 'no facts', not a "
                        + "failed index")
                .isEmpty();
        assertThat(enricher.resolveCallSite(new CallSiteQuery("com.ex.Child", "go", 1, "greet", 0)))
                .isEmpty();
    }

    @Test
    void releasingTheRunStateEmptiesTheCatalogAndLeavesItSafeToRead(@TempDir Path dir) throws IOException {
        // FR-016 for the bytecode side. Unbinding the slot is not enough: this enricher holds a field
        // pointing at the index, so the catalog would survive the copy phase the release exists to
        // shrink. The owner therefore supplies a release action.
        //
        // This test also exists because the first version of that action CRASHED every index: it
        // called clear() on catalogs built with Map.copyOf, which are immutable. The module suite did
        // not catch it (nothing here drove the release path) and a corpus run did. So the path is
        // driven here now, and the assertion covers both halves — emptied, and still answerable.
        Path jar = BytecodeFixtures.jar(dir.resolve("j"), dir.resolve("lib/dep.jar"), List.of(BASE, CHILD));
        List<Diagnostic> sink = new ArrayList<>();
        io.effective.retrieval.javaparse.spi.EnricherContext context =
                BytecodeFixtures.context(dir, sink);
        AsmBytecodeEnricher enricher = AsmBytecodeEnricher.forRun(context, new BytecodeRootResolver(),
                List.of(), List.of(jar));

        assertThat(enricher.resolveType(new TypeQuery("com.ex.Child")))
                .as("precondition: the catalog answers before release")
                .isPresent();

        context.runState().releaseTransient();

        assertThat(enricher.resolveType(new TypeQuery("com.ex.Child")))
                .as("after release the catalog is empty, so the honest answer is 'no bytecode facts' "
                        + "— the same answer an unconfigured root gives")
                .isEmpty();
        assertThat(enricher.callsFrom(
                new io.effective.retrieval.javaparse.spi.CallerQuery("com.ex.Child", "go", 0)))
                .as("and a call query after release answers empty rather than throwing")
                .isEmpty();
    }

    @Test
    void releasingTwiceIsSafe(@TempDir Path dir) throws IOException {
        Path jar = BytecodeFixtures.jar(dir.resolve("j"), dir.resolve("lib/dep.jar"), List.of(BASE, CHILD));
        List<Diagnostic> sink = new ArrayList<>();
        io.effective.retrieval.javaparse.spi.EnricherContext context =
                BytecodeFixtures.context(dir, sink);
        AsmBytecodeEnricher.forRun(context, new BytecodeRootResolver(), List.of(), List.of(jar));

        context.runState().releaseTransient();
        context.runState().releaseTransient();

        // The enricher's own setup INFO is expected; what must not appear is anything new from the
        // release itself, which is a bookkeeping operation with nothing to report.
        assertThat(sink).extracting(Diagnostic::code)
                .containsExactly("java.parse.asm.enabled");
    }

    @Test
    void anInnerClassDoesNotInheritItsOuterClassFacts(@TempDir Path dir) throws IOException {
        // A .class file can yield more than one TypeFacts, and the lazy loaders used to return the
        // FIRST one when the requested FQN was not among them. That attaches one type's supertype and
        // annotations to another type's name — a wrong fact, which is worse than a missing one. The
        // jar path was fixed first and the disk path was missed until the diff gate caught it.
        BytecodeFixtures.Source outer = new BytecodeFixtures.Source("com.ex.Outer",
                "package com.ex; public class Outer { public static class Inner extends Base {} }");
        BytecodeFixtures.compile(dir, dir.resolve("target/classes"), List.of(BASE, outer));
        AsmBytecodeEnricher enricher = enricher(dir, List.of(dir.resolve("target/classes")), List.of());

        var outerFacts = enricher.resolveType(new TypeQuery("com.ex.Outer"));
        assertThat(outerFacts).isPresent();
        // `superType()` is an Optional. This asserted `.isNotEqualTo("com.ex.Base")` on it, which is
        // satisfied unconditionally — an Optional never equals a String — so the regression test for
        // the wrong-facts defect above could not detect that defect returning. Proven by making the
        // fixture's Outer genuinely extend Base: it still passed. Compare the CONTENTS.
        assertThat(outerFacts.orElseThrow().superType().orElse(null))
                .as("Outer extends nothing; if it reports Base it has been handed Inner's facts")
                .isNotEqualTo("com.ex.Base");
        // Positive control. Without it, "Outer does not report Base" is also satisfied by a fixture
        // where NOTHING reports Base — an enricher that resolved no supertypes at all would pass.
        assertThat(enricher.resolveType(new TypeQuery("com.ex.Outer$Inner")).orElseThrow()
                .superType().orElse(null))
                .as("Inner genuinely does extend Base, so the fact this test guards against is "
                        + "available to be mis-attributed")
                .isEqualTo("com.ex.Base");
    }

    @Test
    void theSameClassInTwoJarsStillReportsARootCollision(@TempDir Path dir) throws IOException {
        // Feature 347 made jar roots a name catalog, which left `facts` empty on a jar-only run — and
        // the collision check keyed on `facts`. Measured on camel: java.parse.asm.root-collision went
        // 10 -> 0. The catalog's own maps are the collision record now.
        Path first = BytecodeFixtures.jar(dir.resolve("j1"), dir.resolve("lib/a.jar"), List.of(BASE));
        Path second = BytecodeFixtures.jar(dir.resolve("j2"), dir.resolve("lib/b.jar"), List.of(BASE));
        List<Diagnostic> sink = new ArrayList<>();

        AsmBytecodeEnricher.forRun(BytecodeFixtures.context(dir, sink), new BytecodeRootResolver(),
                List.of(), List.of(first, second));

        assertThat(sink)
                .filteredOn(d -> "java.parse.asm.root-collision".equals(d.code()))
                .as("the same class in two jars is a collision an operator should see")
                .hasSize(1)
                .first()
                .satisfies(d -> {
                    assertThat(d.details()).containsEntry("fqn", "com.ex.Base");
                    assertThat(String.valueOf(d.details().get("chosen")))
                            .as("the winner's path comes from the catalog, not from eagerly loaded "
                                    + "facts — reading facts there NPEs on this exact case")
                            .contains("a.jar");
                });
    }

    @Test
    void aClassUnderAnArchiveClassPrefixIsCataloguedByItsRealFqn(@TempDir Path dir) throws IOException {
        // Feature 347's catalog derives the FQN from the ENTRY NAME, where the eager reader took it
        // from the class bytes. For a Spring Boot fat jar or a WAR that difference matters: the entry
        // is BOOT-INF/classes/com/ex/Base.class, and mapping it verbatim catalogues
        // "BOOT-INF.classes.com.ex.Base" — a name no project reference resolves to, so the root
        // enriches nothing and says nothing about it.
        Path jar = dir.resolve("lib/boot.jar");
        Files.createDirectories(jar.getParent());
        Path staging = BytecodeFixtures.compile(dir, dir.resolve("staging"), List.of(BASE));
        try (var out = new java.util.zip.ZipOutputStream(Files.newOutputStream(jar))) {
            Path entry = staging.resolve("com/ex/Base.class");
            out.putNextEntry(new java.util.zip.ZipEntry("BOOT-INF/classes/com/ex/Base.class"));
            out.write(Files.readAllBytes(entry));
            out.closeEntry();
        }

        AsmBytecodeEnricher enricher = enricher(dir, List.of(), List.of(jar));

        assertThat(enricher.resolveType(new TypeQuery("com.ex.Base")))
                .as("the class is catalogued under the FQN a project reference actually uses")
                .isPresent();
    }

    @Test
    void aJarHostedOwnersCallIndexLoadsAndIsCached(@TempDir Path dir) throws IOException {
        // The lazy jar call-body path added when FR-028's "identical facts" claim was restored.
        BytecodeFixtures.Source caller = new BytecodeFixtures.Source("com.ex.Caller",
                "package com.ex; public class Caller { void run(Base b) { b.greet(); } }");
        Path jar = BytecodeFixtures.jar(dir.resolve("j"), dir.resolve("lib/dep.jar"),
                List.of(BASE, CHILD, caller));
        AsmBytecodeEnricher enricher = enricher(dir, List.of(), List.of(jar));

        var query = new io.effective.retrieval.javaparse.spi.CallerQuery("com.ex.Caller", "run", 1);
        assertThat(enricher.callsFrom(query))
                .as("an owner inside a jar has its invokes loaded from the jar entry on demand")
                .isNotEmpty();
        // Capture the first answer and compare the SECOND to it. Comparing two fresh invocations to
        // each other, as this did, catches non-determinism but not a stale or wrong cache entry —
        // both sides would be equally wrong.
        var first = enricher.callsFrom(query);
        assertThat(enricher.callsFrom(query))
                .as("and the second query is served from the bounded owner cache, identically")
                .isEqualTo(first);
    }

    @Test
    void aJarOwnerWhoseEntryVanishesYieldsNoCallsRatherThanThrowing(@TempDir Path dir) throws IOException {
        BytecodeFixtures.Source caller = new BytecodeFixtures.Source("com.ex.Caller",
                "package com.ex; public class Caller { void run(Base b) { b.greet(); } }");
        Path jar = BytecodeFixtures.jar(dir.resolve("j"), dir.resolve("lib/dep.jar"),
                List.of(BASE, caller));
        AsmBytecodeEnricher enricher = enricher(dir, List.of(), List.of(jar));
        Files.write(jar, "not a jar".getBytes(java.nio.charset.StandardCharsets.UTF_8));

        assertThat(enricher.callsFrom(
                new io.effective.retrieval.javaparse.spi.CallerQuery("com.ex.Caller", "run", 1)))
                .as("the disk tier is the store; if it disappears the answer is 'no facts', not a "
                        + "failed index")
                .isEmpty();
    }

    private static AsmBytecodeEnricher enricher(Path dir, List<Path> roots, List<Path> jars) {
        List<Diagnostic> sink = new ArrayList<>();
        return AsmBytecodeEnricher.forRun(BytecodeFixtures.context(dir, sink),
                new BytecodeRootResolver(), roots, jars);
    }
}
