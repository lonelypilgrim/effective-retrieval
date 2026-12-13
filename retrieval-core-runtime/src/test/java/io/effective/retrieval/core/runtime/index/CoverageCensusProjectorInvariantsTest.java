package io.effective.retrieval.core.runtime.index;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.plugin.sdk.FileSelector;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * Feature 345 (T019) — the projector's own arithmetic invariants, as a pure function.
 *
 * <p>Deliberately narrow: the fixture-level projection tests belong to US1 and US2, and this file does
 * not duplicate them. What it pins is the handful of properties that are the PROJECTOR's to guarantee
 * and that no fixture can distinguish once they are wrong in the same direction — chiefly the R4
 * intersection, whose absence is invisible on every tree where the artifact source paths happen to be
 * a subset of the walk.
 */
class CoverageCensusProjectorInvariantsTest {

    private static final String GENERATION = "gen-proj";

    private static FileSelector endingIn(String suffix) {
        return FileSelector.matching(path -> path.endsWith(suffix));
    }

    private static PluginStatus status(String pluginId, PluginRunStatus runStatus, int artifactCount) {
        return new PluginStatus(pluginId, "1.0.0", runStatus, artifactCount, 0, List.of());
    }

    private static Set<String> walked(String... paths) {
        return new LinkedHashSet<>(List.of(paths));
    }

    @Test
    void theNumeratorIsIntersectedWithTheDenominatorSet() {
        // R4 is an INVARIANT, not an accident. fileOf(artifact) returns an evidence source path, and
        // writeFactCache documents library-resolved logical names with no on-disk file — so without the
        // intersection the numerator can exceed the denominator and Completeness would refuse to
        // construct at all. The two library paths below are exactly that shape.
        CoverageCensus census = CoverageCensusProjector.project(GENERATION,
                new CoverageCensusProjector.WalkInventory(
                        walked("src/A.java", "src/B.java", "src/C.java", "notes/readme.txt"), 0, false),
                List.of(status("java", PluginRunStatus.COMPLETED, 5)),
                Map.of("java", endingIn(".java")),
                List.of("src/A.java", "src/B.java", "lib://changelog-master", "generated/logical-entity"),
                5);

        assertThat(census.completenessDenominator()).isEqualTo(3);
        assertThat(census.completenessNumerator()).isEqualTo(2);
        assertThat(census.artifactPathsOutsideWalkCount()).isEqualTo(2);
        assertThat(census.completeness().value()).isEqualTo("0.6667");
    }

    @Test
    void aFileClaimedByTwoExtractorsCountsOnceTowardTheDenominator() {
        // The denominator is over DISTINCT FILES, not over (file, extractor) pairs. A per-pair sum
        // would exceed the walked-file total on any tree with overlapping domains, and the ratio would
        // silently understate coverage on precisely the multi-extractor corpora this feature targets.
        CoverageCensus census = CoverageCensusProjector.project(GENERATION,
                new CoverageCensusProjector.WalkInventory(walked("src/A.java", "src/B.java"), 0, false),
                List.of(status("java", PluginRunStatus.COMPLETED, 2),
                        status("junit", PluginRunStatus.COMPLETED, 1)),
                Map.of("java", endingIn(".java"), "junit", endingIn(".java")),
                List.of("src/A.java"), 3);

        assertThat(census.completenessDenominator()).isEqualTo(2);
        assertThat(census.completenessNumerator()).isEqualTo(1);
        assertThat(census.extractorRows()).extracting(CoverageCensus.ExtractorRow::matchedFileCount)
                .containsExactly(2, 2);
    }

    @Test
    void theThreeWalkCountsAreDisjointAndCover() {
        // FR-005: every walked path is excluded by rule (never entered the set), claimed by some active
        // type domain, or claimed by none. The excluded count is an INPUT because such a path is
        // invisible in the walk's result and cannot be derived from it.
        CoverageCensus census = CoverageCensusProjector.project(GENERATION,
                new CoverageCensusProjector.WalkInventory(
                        walked("src/A.java", "db/schema.sql", "notes/a.txt", "notes/b.txt"), 7, false),
                List.of(status("java", PluginRunStatus.COMPLETED, 1)),
                Map.of("java", endingIn(".java")),
                List.of("src/A.java"), 1);

        assertThat(census.completenessDenominator()).isEqualTo(1);
        assertThat(census.unclaimedByAnyExtractorCount()).isEqualTo(3);
        assertThat(census.walkedFileCount()).isEqualTo(4);
        assertThat(census.excludedByRuleCount()).isEqualTo(7);
    }

    @Test
    void anUndeterminableDomainContributesToNeitherSideAndCarriesNoCount() {
        // FR-013: an absent type domain cannot be asked, so its row publishes NO matched count and it
        // adds nothing to either side of the ratio. A 0 there would read as FR-012's matched-zero.
        CoverageCensus census = CoverageCensusProjector.project(GENERATION,
                new CoverageCensusProjector.WalkInventory(walked("src/A.java", "notes/a.txt"), 0, false),
                List.of(status("java", PluginRunStatus.COMPLETED, 1),
                        status("opaque", PluginRunStatus.COMPLETED, 0)),
                Map.of("java", endingIn(".java")),
                List.of("src/A.java"), 1);

        CoverageCensus.ExtractorRow opaque = census.extractorRows().stream()
                .filter(row -> "opaque".equals(row.pluginId())).findFirst().orElseThrow();
        assertThat(opaque.matchedFileCount()).isNull();
        assertThat(opaque.domainState()).isEqualTo(CoverageCensus.DOMAIN_UNKNOWN);
        assertThat(census.domainUnknownExtractors()).containsExactly("opaque");
        assertThat(census.completenessDenominator()).isEqualTo(1);
        assertThat(census.unclaimedByAnyExtractorCount()).isEqualTo(1);
    }

    @Test
    void thePathSampleIsBoundedAtTwentyFiveInWalkOrder() {
        // R9. The sample is PERSISTED rather than re-derived, so its contents cannot vary with a later
        // walk order — which is why the order it is captured in has to be the walk's.
        Set<String> paths = new LinkedHashSet<>();
        for (int i = 0; i < 40; i++) {
            paths.add("src/File" + i + ".java");
        }
        CoverageCensus census = CoverageCensusProjector.project(GENERATION,
                new CoverageCensusProjector.WalkInventory(paths, 0, false),
                List.of(status("java", PluginRunStatus.COMPLETED, 0)),
                Map.of("java", endingIn(".java")), List.of(), 0);

        assertThat(census.samplePathsFor("java")).hasSize(CoverageCensus.PATH_SAMPLE_LIMIT);
        assertThat(census.samplePathsFor("java").get(0)).isEqualTo("src/File0.java");
        assertThat(census.samplePathsFor("java").get(24)).isEqualTo("src/File24.java");
        // The count itself is NOT capped — truncating the sample must never truncate the denominator.
        assertThat(census.completenessDenominator()).isEqualTo(40);
    }

    @Test
    void anHonestZeroNeedsBothConjuncts() {
        // FR-016: zero artifacts AND nothing claimed. A tree with a claimed file and zero artifacts is
        // FR-015's violation, not an honest zero, and the two must not be confusable.
        CoverageCensus honest = CoverageCensusProjector.project(GENERATION,
                new CoverageCensusProjector.WalkInventory(walked("notes/a.dat", "notes/b.dat"), 0, false),
                List.of(status("java", PluginRunStatus.COMPLETED, 0)),
                Map.of("java", endingIn(".java")), List.of(), 0);
        assertThat(honest.honestZero()).isTrue();
        assertThat(honest.completenessDenominator()).isZero();

        CoverageCensus violating = CoverageCensusProjector.project(GENERATION,
                new CoverageCensusProjector.WalkInventory(walked("src/A.java"), 0, false),
                List.of(status("java", PluginRunStatus.COMPLETED, 0)),
                Map.of("java", endingIn(".java")), List.of(), 0);
        assertThat(violating.honestZero()).isFalse();

        CoverageCensus produced = CoverageCensusProjector.project(GENERATION,
                new CoverageCensusProjector.WalkInventory(walked("notes/a.dat"), 0, false),
                List.of(status("java", PluginRunStatus.COMPLETED, 3)),
                Map.of("java", endingIn(".java")), List.of("lib://x"), 3);
        assertThat(produced.honestZero()).isFalse();
    }

    @Test
    void thePartialWalkFlagRidesThroughTheProjection() {
        // FR-008: without it, an IOException-truncated inventory is indistinguishable from a small
        // project, and every count above silently understates.
        CoverageCensus census = CoverageCensusProjector.project(GENERATION,
                new CoverageCensusProjector.WalkInventory(walked("src/A.java"), 0, true),
                List.of(status("java", PluginRunStatus.COMPLETED, 1)),
                Map.of("java", endingIn(".java")), List.of("src/A.java"), 1);

        assertThat(census.partialWalk()).isTrue();
        assertThat(census.completeness().partialWalk()).isTrue();
    }

    @Test
    void theProjectionIsDeterministic() {
        // FR-017 / SC-007: identical field values AND identical element order for identical inputs.
        CoverageCensusProjector.WalkInventory inventory = new CoverageCensusProjector.WalkInventory(
                walked("src/B.java", "src/A.java", "db/schema.sql"), 2, false);
        List<PluginStatus> statuses = List.of(status("java", PluginRunStatus.COMPLETED, 2),
                status("sql", PluginRunStatus.COMPLETED, 1));
        Map<String, FileSelector> domains = Map.of("java", endingIn(".java"), "sql", endingIn(".sql"));

        assertThat(CoverageCensusProjector.project(GENERATION, inventory, statuses, domains,
                        List.of("src/A.java", "db/schema.sql"), 3))
                .isEqualTo(CoverageCensusProjector.project(GENERATION, inventory, statuses, domains,
                        List.of("src/A.java", "db/schema.sql"), 3));
    }
}
