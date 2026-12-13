package io.effective.retrieval.javaparse.enrich;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Glob expansion of {@code java-parse.bytecodeRoots}/{@code dependencyJars} entries
 * ({@link AsmBytecodeEnricher#resolvePaths}). An entry whose final segment is a glob (e.g.
 * {@code deps/*.jar} or {@code build/classes/java/*}) expands non-recursively and deterministically
 * against its concrete parent directory; literal entries pass through unchanged so external out-of-tree
 * roots need not be enumerated one jar at a time. This is the path-string convenience layer that sits in
 * front of the bounded {@link BytecodeRootResolver} (covered by {@link BytecodeRootDiscoveryTest}).
 */
class AsmBytecodeRootGlobTest {

    @Test
    void jarGlobExpandsToMatchingJarsAndExcludesNonJars(@TempDir Path dir) throws IOException {
        Path deps = Files.createDirectories(dir.resolve("deps"));
        Path a = Files.createFile(deps.resolve("a.jar"));
        Path b = Files.createFile(deps.resolve("b.jar"));
        Files.createFile(deps.resolve("notes.txt"));
        Files.createFile(deps.resolve("c.zip"));

        List<Path> resolved = AsmBytecodeEnricher.resolvePaths(dir, List.of("deps/*.jar"));

        assertThat(resolved).containsExactly(a, b); // sorted, non-jars excluded
    }

    @Test
    void directoryWildcardExpandsToChildEntries(@TempDir Path dir) throws IOException {
        Path base = Files.createDirectories(dir.resolve("build/classes/java"));
        Path main = Files.createDirectories(base.resolve("main"));
        Path test = Files.createDirectories(base.resolve("test"));

        List<Path> resolved = AsmBytecodeEnricher.resolvePaths(dir, List.of("build/classes/java/*"));

        assertThat(resolved).containsExactly(main, test);
    }

    @Test
    void literalPathIsKeptUnchangedEvenWhenItDoesNotExist(@TempDir Path dir) {
        List<Path> resolved = AsmBytecodeEnricher.resolvePaths(dir, List.of("deps/single-lib.jar"));

        // No glob meta-char => verbatim resolution (downstream emits corrupt-bytecode if truly missing).
        assertThat(resolved).containsExactly(dir.resolve("deps/single-lib.jar"));
    }

    @Test
    void absoluteGlobIsExpandedAndKeptAbsolute(@TempDir Path dir) throws IOException {
        Path deps = Files.createDirectories(dir.resolve("ext-deps"));
        Path jar = Files.createFile(deps.resolve("lib.jar"));

        // Absolute path with a glob final segment, project root is an unrelated dir.
        List<Path> resolved = AsmBytecodeEnricher.resolvePaths(
                dir.resolve("unrelated"), List.of(deps.toAbsolutePath() + "/*.jar"));

        assertThat(resolved).containsExactly(jar.toAbsolutePath());
    }

    @Test
    void globMatchingNothingContributesNoPaths(@TempDir Path dir) throws IOException {
        Files.createDirectories(dir.resolve("deps")); // empty dir, no jars

        assertThat(AsmBytecodeEnricher.resolvePaths(dir, List.of("deps/*.jar"))).isEmpty();
    }

    @Test
    void globWithMissingParentDirectoryContributesNoPaths(@TempDir Path dir) {
        assertThat(AsmBytecodeEnricher.resolvePaths(dir, List.of("nope/*.jar"))).isEmpty();
    }

    @Test
    void mixedLiteralAndGlobEntriesAreBothResolved(@TempDir Path dir) throws IOException {
        Path deps = Files.createDirectories(dir.resolve("deps"));
        Path globbed = Files.createFile(deps.resolve("framework.jar"));
        Path literal = dir.resolve("lib/pinned.jar");

        List<Path> resolved = AsmBytecodeEnricher.resolvePaths(
                dir, List.of("lib/pinned.jar", "deps/*.jar"));

        assertThat(resolved).containsExactly(literal, globbed);
    }

    @Test
    void expansionIsDeterministicallySortedByPath(@TempDir Path dir) throws IOException {
        Path deps = Files.createDirectories(dir.resolve("deps"));
        // Create out of lexical order to prove the resolver sorts.
        Files.createFile(deps.resolve("zebra.jar"));
        Files.createFile(deps.resolve("alpha.jar"));
        Files.createFile(deps.resolve("mike.jar"));

        List<Path> resolved = AsmBytecodeEnricher.resolvePaths(dir, List.of("deps/*.jar"));

        assertThat(resolved).extracting(p -> p.getFileName().toString())
                .containsExactly("alpha.jar", "mike.jar", "zebra.jar");
    }

    @Test
    void questionMarkGlobMatchesSingleCharacter(@TempDir Path dir) throws IOException {
        Path deps = Files.createDirectories(dir.resolve("deps"));
        Path v1 = Files.createFile(deps.resolve("lib1.jar"));
        Path v2 = Files.createFile(deps.resolve("lib2.jar"));
        Files.createFile(deps.resolve("lib12.jar")); // two chars: must NOT match lib?.jar

        List<Path> resolved = AsmBytecodeEnricher.resolvePaths(dir, List.of("deps/lib?.jar"));

        assertThat(resolved).containsExactly(v1, v2);
    }

    @Test
    void emptyAndNullInputsYieldEmpty(@TempDir Path dir) {
        assertThat(AsmBytecodeEnricher.resolvePaths(dir, List.of())).isEmpty();
        assertThat(AsmBytecodeEnricher.resolvePaths(dir, null)).isEmpty();
    }

    @Test
    void braceGroupGlobMatchesAlternatives(@TempDir Path dir) throws IOException {
        Path deps = Files.createDirectories(dir.resolve("deps"));
        Path alpha = Files.createFile(deps.resolve("alpha.jar"));
        Path zebra = Files.createFile(deps.resolve("zebra.jar"));
        Files.createFile(deps.resolve("mike.jar")); // not in the group => excluded

        List<Path> resolved = AsmBytecodeEnricher.resolvePaths(dir, List.of("deps/{alpha,zebra}.jar"));

        assertThat(resolved).containsExactly(alpha, zebra);
    }

    @Test
    void malformedGlobIsCaughtAndContributesNoPathsWithoutThrowing(@TempDir Path dir) throws IOException {
        Files.createDirectories(dir.resolve("deps")); // parent exists, so newDirectoryStream is reached
        // An unclosed '[' is a malformed glob: newDirectoryStream throws an UNCHECKED PatternSyntaxException.
        // The enricher must never throw out of the indexing run, so this resolves to empty, not an exception.
        assertThat(AsmBytecodeEnricher.resolvePaths(dir, List.of("deps/lib[.jar"))).isEmpty();
        // A second malformed form (unclosed brace) must be equally resilient.
        assertThat(AsmBytecodeEnricher.resolvePaths(dir, List.of("deps/lib{a,b.jar"))).isEmpty();
    }
}
