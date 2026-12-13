package io.effective.retrieval.distribution;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 291 (AC-002/FR-007): the shaded-jar resolver must fail fast — never {@code assumeTrue}/skip —
 * when the jar is missing or ambiguous. Deliberately a plain surefire {@code *Test} (NOT the {@code *IT}),
 * so these cases run fast and in isolation from the shade + failsafe lifecycle.
 */
class SubprocessRunnerTest {

    @Test
    void throwsWhenNoJarMatches(@TempDir Path targetDir) {
        assertThatThrownBy(() -> SubprocessRunner.resolveShadedJar(targetDir))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("not found");
    }

    @Test
    void throwsNamingTheAmbiguousMatchesWhenTwoJarsMatch(@TempDir Path targetDir) throws IOException {
        Path first = Files.createFile(targetDir.resolve("retrieval-distribution-0.1.0-SNAPSHOT.jar"));
        Path second = Files.createFile(targetDir.resolve("retrieval-distribution-0.2.0-SNAPSHOT.jar"));

        assertThatThrownBy(() -> SubprocessRunner.resolveShadedJar(targetDir))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("ambiguous")
                .hasMessageContaining(first.getFileName().toString())
                .hasMessageContaining(second.getFileName().toString());
    }

    @Test
    void resolvesTheUniqueNonClassifierJarExcludingSourcesAndJavadoc(@TempDir Path targetDir) throws IOException {
        Path expected = Files.createFile(targetDir.resolve("retrieval-distribution-0.1.0-SNAPSHOT.jar"));
        Files.createFile(targetDir.resolve("retrieval-distribution-0.1.0-SNAPSHOT-sources.jar"));
        Files.createFile(targetDir.resolve("retrieval-distribution-0.1.0-SNAPSHOT-javadoc.jar"));

        assertThat(SubprocessRunner.resolveShadedJar(targetDir)).isEqualTo(expected);
    }

    @Test
    void resolvesJavaLauncherToAnExistingAbsoluteExecutable() {
        Path javaLauncher = SubprocessRunner.resolveJavaLauncher();

        assertThat(javaLauncher.isAbsolute()).isTrue();
        assertThat(Files.isExecutable(javaLauncher)).isTrue();
    }
}
