package io.effective.retrieval.javaparse.enrich;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.javaparse.JavaParseDiagnosticCodes;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 241 (FR-018): the bounded bytecode-root auto-discovery + explicit-override + cap-boundary
 * branches. Distinct from {@link BytecodeRootResolverTest} (full 3-kind ordering, the &gt;cap case, and
 * the multi-root collision): here each conventional root TYPE is discovered in isolation, explicit roots
 * suppress auto-discovery, classification of WEB-INF, the at-cap (not over) boundary, and the empty
 * project-root cases.
 */
class BytecodeRootDiscoveryTest {

    private final BytecodeRootResolver resolver = new BytecodeRootResolver();

    private List<BytecodeRootResolver.Root> discover(Path projectRoot) {
        return resolver.resolve(projectRoot, List.of(), List.of(), "gen-1", new ArrayList<Diagnostic>()::add);
    }

    @Test
    void autoDiscoversTargetClassesAsCompiledDir(@TempDir Path dir) throws IOException {
        Path compiled = Files.createDirectories(dir.resolve("target/classes"));
        List<BytecodeRootResolver.Root> roots = discover(dir);
        assertThat(roots).singleElement().satisfies(r -> {
            assertThat(r.kind()).isEqualTo(BytecodeRootResolver.RootKind.COMPILED_DIR);
            assertThat(r.path()).isEqualTo(compiled.toAbsolutePath().normalize());
        });
    }

    @Test
    void autoDiscoversBuildClassesAsCompiledDir(@TempDir Path dir) throws IOException {
        Path compiled = Files.createDirectories(dir.resolve("build/classes"));
        List<BytecodeRootResolver.Root> roots = discover(dir);
        assertThat(roots).singleElement().satisfies(r -> {
            assertThat(r.kind()).isEqualTo(BytecodeRootResolver.RootKind.COMPILED_DIR);
            assertThat(r.path()).isEqualTo(compiled.toAbsolutePath().normalize());
        });
    }

    @Test
    void autoDiscoversWebInfClassesAsExplodedArchive(@TempDir Path dir) throws IOException {
        Path exploded = Files.createDirectories(dir.resolve("src/main/webapp/WEB-INF/classes"));
        List<BytecodeRootResolver.Root> roots = discover(dir);
        assertThat(roots).singleElement().satisfies(r -> {
            assertThat(r.kind()).isEqualTo(BytecodeRootResolver.RootKind.EXPLODED_ARCHIVE);
            assertThat(r.path()).isEqualTo(exploded.toAbsolutePath().normalize());
        });
    }

    @Test
    void autoDiscoversJarAsJarRoot(@TempDir Path dir) throws IOException {
        Path jar = Files.createFile(dir.resolve("libs-dep.jar"));
        List<BytecodeRootResolver.Root> roots = discover(dir);
        assertThat(roots).singleElement().satisfies(r -> {
            assertThat(r.kind()).isEqualTo(BytecodeRootResolver.RootKind.JAR);
            assertThat(r.path()).isEqualTo(jar.toAbsolutePath().normalize());
        });
    }

    @Test
    void nonConventionalDirectoriesAreNotDiscovered(@TempDir Path dir) throws IOException {
        // A dir named "classes" whose parent is NOT target/build, and an unrelated "out/bin" dir.
        Files.createDirectories(dir.resolve("random/classes"));
        Files.createDirectories(dir.resolve("out/bin"));
        assertThat(discover(dir)).isEmpty();
    }

    @Test
    void explicitRootsAndJarsSuppressAutoDiscovery(@TempDir Path dir) throws IOException {
        // A conventional target/classes EXISTS, but explicit roots are given => auto-discovery is skipped
        // entirely and ONLY the explicit inputs are returned.
        Files.createDirectories(dir.resolve("target/classes"));
        Path explicitDir = Files.createDirectories(dir.resolve("custom/out"));
        Path explicitJar = Files.createFile(dir.resolve("custom/lib.jar"));

        List<BytecodeRootResolver.Root> roots = resolver.resolve(dir,
                List.of(explicitDir), List.of(explicitJar), "gen-1", new ArrayList<Diagnostic>()::add);

        assertThat(roots).extracting(BytecodeRootResolver.Root::path)
                .containsExactlyInAnyOrder(
                        explicitDir.toAbsolutePath().normalize(),
                        explicitJar.toAbsolutePath().normalize());
        // The conventional target/classes is NOT included.
        assertThat(roots).extracting(BytecodeRootResolver.Root::path)
                .doesNotContain(dir.resolve("target/classes").toAbsolutePath().normalize());
    }

    @Test
    void explicitWebInfRootIsClassifiedAsExplodedArchive(@TempDir Path dir) throws IOException {
        Path webInf = Files.createDirectories(dir.resolve("any/WEB-INF/classes"));
        List<BytecodeRootResolver.Root> roots = resolver.resolve(dir,
                List.of(webInf), List.of(), "gen-1", new ArrayList<Diagnostic>()::add);
        assertThat(roots).singleElement().satisfies(r ->
                assertThat(r.kind()).isEqualTo(BytecodeRootResolver.RootKind.EXPLODED_ARCHIVE));
    }

    @Test
    void duplicateExplicitRootIsDedupedKeepingHighestPrecedence(@TempDir Path dir) throws IOException {
        // The SAME path supplied both as a root and (impossibly) re-listed: dedupe collapses to one entry.
        Path root = Files.createDirectories(dir.resolve("target/classes"));
        List<BytecodeRootResolver.Root> roots = resolver.resolve(dir,
                List.of(root, root), List.of(), "gen-1", new ArrayList<Diagnostic>()::add);
        assertThat(roots).hasSize(1);
    }

    @Test
    void countExactlyAtCapIsNotTruncatedAndEmitsNoCappedDiagnostic(@TempDir Path dir) throws IOException {
        List<Path> jars = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            jars.add(Files.createFile(dir.resolve("lib" + i + ".jar")));
        }
        List<Diagnostic> sink = new ArrayList<>();
        // cap = 3, exactly 3 jars => no truncation, no roots-capped WARN (boundary opposite of >cap test).
        List<BytecodeRootResolver.Root> roots = new BytecodeRootResolver(3)
                .resolve(dir, List.of(), jars, "gen-1", sink::add);

        assertThat(roots).hasSize(3);
        assertThat(sink.stream().filter(d ->
                JavaParseDiagnosticCodes.ASM_ROOTS_CAPPED.equals(d.code())).toList()).isEmpty();
    }

    @Test
    void nullProjectRootYieldsNoAutoDiscoveredRoots() {
        assertThat(resolver.resolve(null, List.of(), List.of(), "gen-1",
                new ArrayList<Diagnostic>()::add)).isEmpty();
    }

    @Test
    void missingProjectRootDirectoryYieldsNoRoots(@TempDir Path dir) {
        assertThat(resolver.resolve(dir.resolve("does-not-exist"), List.of(), List.of(), "gen-1",
                new ArrayList<Diagnostic>()::add)).isEmpty();
    }

    // ---- Feature 286 (U1): layout coverage + WEB-INF regression guard --------------------------------

    @Test
    void allFiveCompiledOutputLayoutsPlusWebInfAreDiscoveredAndNonMatchingDirsAreNot(@TempDir Path dir)
            throws IOException {
        Path targetClasses = Files.createDirectories(dir.resolve("target/classes"));
        Path targetTestClasses = Files.createDirectories(dir.resolve("target/test-classes"));
        Path buildClasses = Files.createDirectories(dir.resolve("build/classes"));
        Path outProduction = Files.createDirectories(dir.resolve("out/production/modA"));
        Path outTest = Files.createDirectories(dir.resolve("out/test/modA"));
        Path webInf = Files.createDirectories(dir.resolve("src/main/webapp/WEB-INF/classes"));
        // Non-matching: must NOT be discovered.
        Files.createDirectories(dir.resolve("out/bin"));
        Files.createDirectories(dir.resolve("random/classes"));

        List<BytecodeRootResolver.Root> roots = discover(dir);

        assertThat(roots).extracting(BytecodeRootResolver.Root::path)
                .containsExactlyInAnyOrder(
                        targetClasses.toAbsolutePath().normalize(),
                        targetTestClasses.toAbsolutePath().normalize(),
                        buildClasses.toAbsolutePath().normalize(),
                        outProduction.getParent().toAbsolutePath().normalize(),
                        outTest.getParent().toAbsolutePath().normalize(),
                        webInf.toAbsolutePath().normalize());
        assertThat(roots).filteredOn(r -> !r.path().equals(webInf.toAbsolutePath().normalize()))
                .extracting(BytecodeRootResolver.Root::kind)
                .containsOnly(BytecodeRootResolver.RootKind.COMPILED_DIR);
        assertThat(roots).filteredOn(r -> r.path().equals(webInf.toAbsolutePath().normalize()))
                .extracting(BytecodeRootResolver.Root::kind)
                .containsExactly(BytecodeRootResolver.RootKind.EXPLODED_ARCHIVE);
        assertThat(roots).extracting(BytecodeRootResolver.Root::path)
                .doesNotContain(dir.resolve("out/bin").toAbsolutePath().normalize(),
                        dir.resolve("random/classes").toAbsolutePath().normalize());
    }

    // ---- Feature 286 (U4): additive with in-tree jar auto-discovery ----------------------------------

    @Test
    void outProductionCompiledDirAndInTreeJarAreBothDiscovered(@TempDir Path dir) throws IOException {
        Path outProduction = Files.createDirectories(dir.resolve("out/production/modA"));
        Path jar = Files.createFile(dir.resolve("dep.jar"));

        List<BytecodeRootResolver.Root> roots = discover(dir);

        assertThat(roots).extracting(BytecodeRootResolver.Root::path)
                .containsExactlyInAnyOrder(
                        outProduction.getParent().toAbsolutePath().normalize(),
                        jar.toAbsolutePath().normalize());
        assertThat(roots).extracting(BytecodeRootResolver.Root::kind)
                .containsExactlyInAnyOrder(BytecodeRootResolver.RootKind.COMPILED_DIR,
                        BytecodeRootResolver.RootKind.JAR);
    }
}
