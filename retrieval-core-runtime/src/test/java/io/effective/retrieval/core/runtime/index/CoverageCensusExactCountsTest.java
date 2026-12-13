package io.effective.retrieval.core.runtime.index;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 345 (T042, US2 Independent Test) — "ER parsed 3 of 4 files here" is only an improvement on a
 * confident empty if the numbers are RIGHT. Every assertion below is an exact equality against the
 * hand-counted {@code mixed-extension} tree; "a census was emitted" is not an assertion.
 *
 * <h2>The tree, counted by hand</h2>
 *
 * <pre>
 *   src/main/java/com/example/{Alpha,Beta,Gamma}.java   3 x .java   claimed by cov-java, all 3 read
 *   src/main/resources/schema.sql                       1 x .sql    claimed by cov-sql, none read
 *   docs/design.md                                      1 x .md     unclaimed
 *   notes/handover.txt                                  1 x .txt    unclaimed
 *   retrieval-profile.yml                               1 x .yml    unclaimed (it is inside the walk too)
 *   vendor/bundled/BundledHelper.java                   EXCLUDED by the profile's vendor/** rule
 * </pre>
 *
 * <h2>Why the tool's own workspace is not in these numbers</h2>
 *
 * <p>{@code .effective-retrieval/} exists on disk by the time the walk runs (the Lucene commit and the
 * graph-snapshot save both precede {@code writeFactCache}), and this fixture declares {@code exclude:},
 * which DISABLES the default generated-dir excludes — so those files are ACCEPTED by the selector. They
 * are excluded from the census by {@link CoverageCensusProjector#isOwnWorkspacePath}, not by the
 * profile. Without that the census would report ER's own Lucene segment files as walked project files
 * nothing covered, and the count would move with the segment layout of whatever Lucene ships.
 */
class CoverageCensusExactCountsTest {

    private static final String JAVA_PLUGIN = "cov-java";
    private static final String SQL_PLUGIN = "cov-sql";

    private static IndexingManifest indexMixed(Path root) {
        CoverageFixtures.copyFixture("mixed-extension", root);
        return CoverageFixtures.coordinator(
                        CoverageFixtures.readingFrom(JAVA_PLUGIN, List.of("*.java"), "src/main/java"),
                        CoverageFixtures.readingFrom(SQL_PLUGIN, List.of("*.sql"), "src/main/resources"))
                .index(root);
    }

    private static Map<String, Integer> extensions(CoverageCensus census) {
        return census.extensionCounts().stream().collect(Collectors.toMap(
                CoverageCensus.ExtensionCount::extension, CoverageCensus.ExtensionCount::walkedFileCount));
    }

    private static Map<String, CoverageCensus.ExtractorRow> rows(CoverageCensus census) {
        return census.extractorRows().stream()
                .collect(Collectors.toMap(CoverageCensus.ExtractorRow::pluginId, Function.identity()));
    }

    @Test
    void theCensusPublishesTheExactPerExtensionWalkedCounts(@TempDir Path root) {
        CoverageCensus census = indexMixed(root).coverageCensus();

        // Exact map equality, not containsEntry: an extra key here is ER's own workspace leaking into a
        // per-extension breakdown of the PROJECT, which is the specific failure this fixture exists for.
        assertThat(extensions(census)).containsExactlyInAnyOrderEntriesOf(
                Map.of(".java", 3, ".sql", 1, ".md", 1, ".txt", 1, ".yml", 1));
        // FR-001's list is a partition of the accepted walk, so it sums to the walked total exactly.
        assertThat(extensions(census).values().stream().mapToInt(Integer::intValue).sum())
                .isEqualTo(census.walkedFileCount())
                .isEqualTo(7);
    }

    @Test
    void theCensusPublishesTheExactPerExtractorMatchedArtifactAndRunStatusRows(@TempDir Path root) {
        CoverageCensus census = indexMixed(root).coverageCensus();

        Map<String, CoverageCensus.ExtractorRow> byId = rows(census);
        assertThat(byId).containsOnlyKeys(JAVA_PLUGIN, SQL_PLUGIN);

        CoverageCensus.ExtractorRow java = byId.get(JAVA_PLUGIN);
        assertThat(java.matchedFileCount()).isEqualTo(3);
        assertThat(java.artifactCount()).isEqualTo(3);
        assertThat(java.runStatus()).isEqualTo(PluginRunStatus.COMPLETED);
        assertThat(java.domainState()).isEqualTo(CoverageCensus.DOMAIN_MATCHED_NONZERO);

        // The SQL plugin's declared *.sql domain matches schema.sql, but its extractor only emits for
        // .java files — the FR-009 observation shape. matched 1, produced 0, and NOT a failure.
        CoverageCensus.ExtractorRow sql = byId.get(SQL_PLUGIN);
        assertThat(sql.matchedFileCount()).isEqualTo(1);
        assertThat(sql.artifactCount()).isZero();
        assertThat(sql.runStatus()).isEqualTo(PluginRunStatus.COMPLETED);
        assertThat(sql.domainState()).isEqualTo(CoverageCensus.DOMAIN_MATCHED_NONZERO);
    }

    @Test
    void theThreeFileCountsAreDisjointAndTheScalarsFollowFromThem(@TempDir Path root) {
        CoverageCensus census = indexMixed(root).coverageCensus();

        // vendor/bundled/BundledHelper.java — one file, dropped by the profile selector, so it never
        // entered the walk's result and had to be tallied ON the walk.
        assertThat(census.excludedByRuleCount()).isEqualTo(1);
        // .md, .txt, .yml — walked, accepted, claimed by no active type domain.
        assertThat(census.unclaimedByAnyExtractorCount()).isEqualTo(3);
        // 3 .java + 1 .sql, counted ONCE each even though .java is claimed by one extractor and could be
        // claimed by several: the denominator is over distinct files, not (file, extractor) pairs.
        assertThat(census.completenessDenominator()).isEqualTo(4);
        assertThat(census.completenessNumerator()).isEqualTo(3);
        assertThat(census.walkedFileCount()).isEqualTo(7);
        assertThat(census.artifactPathsOutsideWalkCount()).isZero();
        assertThat(census.honestZero()).isFalse();
        assertThat(census.partialWalk()).isFalse();
        assertThat(census.completeness().value()).isEqualTo("0.7500");
    }

    @Test
    void theCensusIsReadBackFromDiskWithoutReIndexing(@TempDir Path root) {
        CoverageCensus fromRun = indexMixed(root).coverageCensus();

        CoverageCensus reloaded = new IndexingManifestStore()
                .load(IndexingCoordinator.manifestPath(root)).orElseThrow().coverageCensus();

        // FR-017: the US2 Independent Test reads the census for that generation WITHOUT re-indexing, and
        // the persisted answer has to be the same one — element order included, since a re-derived
        // breakdown could come back in a different order and still "contain" the same rows.
        assertThat(reloaded.extensionCounts()).isEqualTo(fromRun.extensionCounts());
        assertThat(reloaded.extractorRows()).isEqualTo(fromRun.extractorRows());
        assertThat(reloaded.completenessNumerator()).isEqualTo(fromRun.completenessNumerator());
        assertThat(reloaded.completenessDenominator()).isEqualTo(fromRun.completenessDenominator());
        assertThat(reloaded.excludedByRuleCount()).isEqualTo(fromRun.excludedByRuleCount());
        assertThat(reloaded.unclaimedByAnyExtractorCount())
                .isEqualTo(fromRun.unclaimedByAnyExtractorCount());
    }
}
