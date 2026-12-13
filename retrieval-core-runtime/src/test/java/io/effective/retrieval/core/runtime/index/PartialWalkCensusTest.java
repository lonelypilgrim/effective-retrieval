package io.effective.retrieval.core.runtime.index;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Real permission controls for census publication when discovery cannot verify the inventory. */
class PartialWalkCensusTest {

    private static final String JAVA_PLUGIN = "cov-java";

    private Path locked;

    @AfterEach
    void restorePermissions() throws IOException {
        // Restore before @TempDir cleanup, or JUnit cannot delete the tree and the FAILURE surfaces on
        // an unrelated later test.
        if (locked != null && Files.exists(locked)) {
            Files.setPosixFilePermissions(locked, PosixFilePermissions.fromString("rwxr-xr-x"));
        }
        locked = null;
    }

    /** Three readable {@code .java} files, plus two more inside a directory the walk cannot open. */
    private Path buildTreeWithAnUnreadableSubdirectory(Path root) throws IOException {
        CoverageFixtures.writeJava(root, "src/main/java/Alpha.java");
        CoverageFixtures.writeJava(root, "src/main/java/Beta.java");
        CoverageFixtures.writeJava(root, "src/main/java/Gamma.java");
        CoverageFixtures.writeJava(root, "restricted/Hidden.java");
        CoverageFixtures.writeJava(root, "restricted/AlsoHidden.java");
        Path restricted = root.resolve("restricted");
        Files.setPosixFilePermissions(restricted, PosixFilePermissions.fromString("-w-------"));
        locked = restricted;
        return restricted;
    }

    private static boolean walkActuallyFails(Path root) {
        try (Stream<Path> walk = Files.walk(root)) {
            walk.filter(Files::isRegularFile).forEach(path -> { });
            return false;
        } catch (IOException | RuntimeException ex) {
            return true;
        }
    }

    @Test
    void unreadableSubtreeCannotPublishAnUnverifiableCensus(@TempDir Path root) throws IOException {
        buildTreeWithAnUnreadableSubdirectory(root);
        assumeTrue(walkActuallyFails(root), "this platform ignores the permission change");
        var coordinator = CoverageFixtures.coordinator(
                CoverageFixtures.readingFrom(JAVA_PLUGIN, List.of("*.java"), "src/main/java"));

        assertThat(org.junit.jupiter.api.Assertions.assertThrows(IndexAttemptFailure.class,
                () -> coordinator.index(root)).diagnostic()).satisfies(diagnostic -> {
                    assertThat(diagnostic.code()).isEqualTo("index.input_unreadable");
                    assertThat(diagnostic.details()).containsEntry("operation", "enumerate")
                            .containsEntry("path", "restricted");
                });
        assertThat(IndexingCoordinator.manifestPath(root)).doesNotExist();
    }

    @Test
    void unreadableRefreshCannotReplaceThePreviouslyVerifiedDenominator(@TempDir Path root) throws IOException {
        Path restricted = buildTreeWithAnUnreadableSubdirectory(root);
        assumeTrue(walkActuallyFails(root), "this platform ignores the permission change");
        restorePermissions();
        var coordinator = CoverageFixtures.coordinator(
                CoverageFixtures.readingFrom(JAVA_PLUGIN, List.of("*.java"), "src/main/java"));
        var first = coordinator.index(root);
        assertThat(first.coverageCensus().completenessDenominator()).isEqualTo(5);
        Files.setPosixFilePermissions(restricted, PosixFilePermissions.fromString("-w-------"));
        locked = restricted;

        var refused = org.junit.jupiter.api.Assertions.assertThrows(IndexAttemptFailure.class, () -> coordinator.index(root));
        assertThat(refused.diagnostic().code()).isEqualTo("index.input_unreadable");
        var prior = new IndexingManifestStore().load(IndexingCoordinator.manifestPath(root)).orElseThrow();
        assertThat(prior.generationId()).isEqualTo(first.generationId());
        assertThat(prior.coverageCensus()).isEqualTo(first.coverageCensus());

        restorePermissions();
        var recovered = coordinator.index(root);
        assertThat(recovered.generationId()).isNotEqualTo(first.generationId());
        assertThat(recovered.coverageCensus().completenessDenominator()).isEqualTo(5);
    }

    @Test
    void aFullyReadableTreeLeavesTheFlagOff(@TempDir Path root) {
        CoverageFixtures.writeJava(root, "src/main/java/Alpha.java");
        CoverageFixtures.writeJava(root, "src/main/java/Beta.java");

        CoverageCensus census = CoverageFixtures.coordinator(
                        CoverageFixtures.readingFrom(JAVA_PLUGIN, List.of("*.java"), "src/main/java"))
                .index(root).coverageCensus();

        // The one-variable control: without it the cells above prove only that SOMETHING sets the flag.
        assertThat(census.partialWalk()).isFalse();
        assertThat(census.completenessDenominator()).isEqualTo(2);
    }
}
