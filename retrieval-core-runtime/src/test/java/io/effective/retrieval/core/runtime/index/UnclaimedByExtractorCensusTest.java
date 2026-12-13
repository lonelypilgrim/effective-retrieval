package io.effective.retrieval.core.runtime.index;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.IndexDiagnosticCodes;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 345 (T049, spec edge case "a root full of files ER has no plugin for") — a project written in
 * a language nobody here has a plugin for is an honest empty index, not a broken one.
 *
 * <p>The census has to say that in a way an agent can act on: the files were seen
 * ({@code unclaimedByAnyExtractorCount}), no extractor claimed them, and the run is therefore not
 * demoted. Reporting zero artifacts with no explanation is the confident empty this feature exists to
 * replace; reporting {@code INVALID} would be the opposite error — calling a correct run a failure.
 */
class UnclaimedByExtractorCensusTest {

    private static final String JAVA_PLUGIN = "cov-java";

    private static void writeUnclaimedTree(Path root) {
        try {
            for (String name : List.of("main.rs", "lib.rs", "build.zig", "app.ex", "mix.exs")) {
                Files.writeString(root.resolve(name), "// " + name + "\n");
            }
            Files.createDirectories(root.resolve("nested"));
            Files.writeString(root.resolve("nested/deep.rs"), "// deep\n");
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
    }

    @Test
    void filesNoActiveExtractorClaimsAreCountedAndTheRunIsNotDemoted(@TempDir Path root) {
        writeUnclaimedTree(root);

        IndexingManifest manifest = CoverageFixtures.coordinator(
                CoverageFixtures.readingFrom(JAVA_PLUGIN, List.of("*.java"), "src/main/java")).index(root);
        CoverageCensus census = manifest.coverageCensus();

        assertThat(manifest.artifactCount()).isZero();
        assertThat(census.unclaimedByAnyExtractorCount()).isEqualTo(6);
        assertThat(census.completenessDenominator()).isZero();
        assertThat(census.completenessNumerator()).isZero();
        assertThat(census.walkedFileCount()).isEqualTo(6);

        CoverageVerdictEvaluator.Verdict verdict = CoverageVerdictEvaluator.evaluate(manifest);
        assertThat(verdict.demotesToInvalid()).isFalse();
        assertThat(CoverageVerdictEvaluator.aggregate("FRESH", verdict)).isEqualTo("FRESH");
    }

    @Test
    void aWhollyUnclaimedTreeIsReportedAsAnHonestZeroRatherThanACoverageViolation(@TempDir Path root) {
        writeUnclaimedTree(root);

        IndexingManifest manifest = CoverageFixtures.coordinator(
                CoverageFixtures.readingFrom(JAVA_PLUGIN, List.of("*.java"), "src/main/java")).index(root);
        CoverageVerdictEvaluator.Verdict verdict = CoverageVerdictEvaluator.evaluate(manifest);

        // FR-016's two conjuncts: zero artifacts AND a zero denominator. The plugin's *.java domain
        // matched nothing here, so FR-015's second conjunct is absent and there is no violation to
        // report — the INFO code plus the boolean is the whole honest answer.
        assertThat(manifest.coverageCensus().honestZero()).isTrue();
        assertThat(verdict.censusSummary().honestZero()).isTrue();
        assertThat(verdict.diagnostics().stream().map(d -> d.code()).toList())
                .containsExactly(IndexDiagnosticCodes.HONEST_ZERO);
        assertThat(verdict.completeness().value()).isEqualTo("UNKNOWN");
    }

    @Test
    void theUnclaimedCountDoesNotSwallowFilesAnExtractorDidClaim(@TempDir Path root) {
        writeUnclaimedTree(root);
        CoverageFixtures.writeJava(root, "src/main/java/Claimed.java");

        CoverageCensus census = CoverageFixtures.coordinator(
                        CoverageFixtures.readingFrom(JAVA_PLUGIN, List.of("*.java"), "src/main/java"))
                .index(root).coverageCensus();

        // One-variable control on the cell above: the same tree plus a single claimed file moves the
        // claimed/unclaimed split by exactly one in each direction and turns the honest zero off.
        assertThat(census.unclaimedByAnyExtractorCount()).isEqualTo(6);
        assertThat(census.completenessDenominator()).isEqualTo(1);
        assertThat(census.completenessNumerator()).isEqualTo(1);
        assertThat(census.honestZero()).isFalse();
        assertThat(census.walkedFileCount()).isEqualTo(7);
    }
}
