package io.effective.retrieval.core.runtime.index;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.List;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 345 (T043, spec US2 AS3 / P14) — a file the OPERATOR excluded is not coverage loss.
 *
 * <p>The distinction is the whole point of publishing three separate counts: a file dropped by an
 * {@code exclude:} rule was never offered to any extractor, so counting it as "walked but not parsed"
 * would tell an operator their index is incomplete because of a decision they made on purpose. It is
 * reported as {@code excludedByRuleCount} and appears in NEITHER the denominator nor the unclaimed
 * count nor the per-extension breakdown.
 */
class CoverageCensusExcludedByRuleTest {

    private static final String JAVA_PLUGIN = "cov-java";

    private static CoverageCensus indexWithExtraExcludedFiles(Path root, int extraUnderVendor) {
        CoverageFixtures.copyFixture("mixed-extension", root);
        for (int i = 0; i < extraUnderVendor; i++) {
            CoverageFixtures.writeJava(root, "vendor/bundled/Excluded" + i + ".java");
        }
        return CoverageFixtures.coordinator(
                        CoverageFixtures.readingFrom(JAVA_PLUGIN, List.of("*.java"), "src/main/java"))
                .index(root).coverageCensus();
    }

    @Test
    void everyFileUnderTheExcludedDirectoryIsTalliedAsExcludedByRule(@TempDir Path root) {
        CoverageCensus census = indexWithExtraExcludedFiles(root, 4);

        // The fixture ships one file under vendor/ and this cell adds four more. A count that stayed at
        // 1 would mean the tally is counting the DIRECTORY, and a count of 0 would mean the reject is
        // being derived from the walk's result — where an excluded file never appears at all.
        assertThat(census.excludedByRuleCount()).isEqualTo(5);
    }

    @Test
    void excludedFilesAreNotCountedAsUnparsedCoverageLoss(@TempDir Path root) {
        CoverageCensus census = indexWithExtraExcludedFiles(root, 4);

        // Five .java files under vendor/ plus the three under src/main/java. If exclusion leaked into
        // the coverage counts the denominator would be 8 and the ratio 3/8 — an index reported as 37%
        // complete because the operator asked for exactly that content to be skipped.
        assertThat(census.completenessDenominator()).isEqualTo(3);
        assertThat(census.completenessNumerator()).isEqualTo(3);
        assertThat(census.completeness().value()).isEqualTo("1.0000");
        // .sql, .md, .txt and .yml: walked and accepted, claimed by no active type domain here (this
        // cell registers only the Java plugin).
        assertThat(census.unclaimedByAnyExtractorCount()).isEqualTo(4);
        assertThat(census.walkedFileCount()).isEqualTo(7);
    }

    @Test
    void excludedFilesAreAbsentFromThePerExtensionBreakdownToo(@TempDir Path root) {
        CoverageCensus census = indexWithExtraExcludedFiles(root, 4);

        // Same claim on the FR-001 list rather than only on the scalars: a projection that filtered
        // exclusions out of the denominator but left them in the breakdown would publish ".java: 8"
        // beside a denominator of 3 and let a reader draw the loss conclusion themselves.
        assertThat(census.extensionCounts().stream().collect(Collectors.toMap(
                CoverageCensus.ExtensionCount::extension, CoverageCensus.ExtensionCount::walkedFileCount)))
                .containsEntry(".java", 3);
    }
}
