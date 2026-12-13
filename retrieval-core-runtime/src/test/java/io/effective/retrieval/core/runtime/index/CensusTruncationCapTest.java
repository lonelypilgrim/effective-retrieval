package io.effective.retrieval.core.runtime.index;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.CensusSummary;
import io.effective.retrieval.core.api.plugin.sdk.FileSelector;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 345 (T048, TQ-013 / SC-018 / FR-004) — truncating a breakdown list MUST NOT change the two
 * scalars.
 *
 * <p>The tempting implementation is to sum the per-extension list to get the walked total and the
 * per-extractor rows to get the denominator. It passes every small-tree test in this feature and then
 * silently under-reports on the first project with more than 100 file extensions — the completeness
 * ratio of a large monorepo computed from a list that was cut at 100. So the assertions below are
 * written the only way that can catch it: the scalars are compared against counts derived from the
 * TREE, and the bounded list plus its explicit {@code other} remainder is required to reconstruct the
 * untruncated total rather than to equal it.
 */
class CensusTruncationCapTest {

    private static final int DISTINCT_EXTENSIONS = 120;
    private static final String JAVA_PLUGIN = "cov-java";

    /** One file per distinct extension, plus three claimed {@code .java} files under the source root. */
    private static CoverageCensus indexWideTree(Path root) {
        try {
            Files.createDirectories(root.resolve("wide"));
            for (int i = 0; i < DISTINCT_EXTENSIONS; i++) {
                Files.writeString(root.resolve("wide/file" + i + ".ext" + i), "x\n");
            }
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
        CoverageFixtures.writeJava(root, "src/main/java/One.java");
        CoverageFixtures.writeJava(root, "src/main/java/Two.java");
        CoverageFixtures.writeJava(root, "src/main/java/Three.java");
        return CoverageFixtures.coordinator(
                        CoverageFixtures.readingFrom(JAVA_PLUGIN, List.of("*.java"), "src/main/java"))
                .index(root).coverageCensus();
    }

    @Test
    void theBreakdownIsCappedAtTheDocumentedBoundAndSaysSo(@TempDir Path root) {
        CoverageCensus census = indexWideTree(root);

        assertThat(CoverageCensus.MAX_ITEMS).isEqualTo(100);
        assertThat(census.extensionCounts()).hasSize(CoverageCensus.MAX_ITEMS);
        assertThat(census.extensionTruncation().maxItems()).isEqualTo(CoverageCensus.MAX_ITEMS);
        assertThat(census.extensionTruncation().returnedItems()).isEqualTo(CoverageCensus.MAX_ITEMS);
        // 120 one-off extensions + .java = 121 distinct extensions, 100 kept, 21 dropped.
        assertThat(census.extensionTruncation().originalItems()).isEqualTo(DISTINCT_EXTENSIONS + 1);
        assertThat(census.extensionTruncation().omittedItems()).isEqualTo(DISTINCT_EXTENSIONS + 1 - 100);
    }

    @Test
    void truncationDoesNotChangeTheUntruncatedScalars(@TempDir Path root) {
        CoverageCensus census = indexWideTree(root);

        // Derived from the tree, not from the census: 120 one-off files + 3 .java = 123 walked.
        assertThat(census.walkedFileCount()).isEqualTo(DISTINCT_EXTENSIONS + 3);
        assertThat(census.completenessDenominator()).isEqualTo(3);
        assertThat(census.completenessNumerator()).isEqualTo(3);
        assertThat(census.unclaimedByAnyExtractorCount()).isEqualTo(DISTINCT_EXTENSIONS);
        assertThat(census.completeness().value()).isEqualTo("1.0000");

        // The falsification: a projector that summed its own bounded list would report 100-ish here.
        int summedFromBoundedList = census.extensionCounts().stream()
                .mapToInt(CoverageCensus.ExtensionCount::walkedFileCount).sum();
        assertThat(summedFromBoundedList).isLessThan(census.walkedFileCount());
    }

    @Test
    void theBoundedListPlusItsOtherRemainderReconstructsTheUntruncatedTotal(@TempDir Path root) {
        CensusSummary summary = CoverageVerdictEvaluator.summarize(indexWideTree(root));

        CensusSummary.Remainder other = summary.extensionOther();
        assertThat(other).isNotNull();
        assertThat(other.entriesOmitted()).isEqualTo(DISTINCT_EXTENSIONS + 1 - 100);
        int summed = summary.extensionCounts().stream()
                .mapToInt(CensusSummary.ExtensionCount::walkedFileCount).sum();
        // FR-004: bounded list + remainder == the untruncated total. Without the remainder a reader
        // cannot tell 100 extensions from 121, and the two answers differ by real files.
        assertThat(other.walkedFileCountOmitted()).isNotNull();
        assertThat(summed + other.walkedFileCountOmitted()).isEqualTo(summary.walkedFileCount());
    }

    @Test
    void anUntruncatedListHasNoRemainderRatherThanAZeroOne(@TempDir Path root) {
        CoverageFixtures.copyFixture("mixed-extension", root);
        CoverageCensus census = CoverageFixtures.coordinator(
                        CoverageFixtures.readingFrom(JAVA_PLUGIN, List.of("*.java"), "src/main/java"))
                .index(root).coverageCensus();

        CensusSummary summary = CoverageVerdictEvaluator.summarize(census);

        // The one-variable control on the cell above. A zero remainder and an absent one are different
        // claims: "nothing was dropped" versus "something was dropped and it accounted for no files".
        assertThat(census.extensionTruncation().omittedItems()).isZero();
        assertThat(summary.extensionOther()).isNull();
        assertThat(summary.extractorOther()).isNull();
    }

    /**
     * FR-004 / FR-008 — an UNTRUNCATED list still has to state how many entries it has.
     *
     * <p>The cell above asserts only {@code omittedItems == 0}, which is the ONE field a
     * {@code (100, 0, 0, 0)} tuple gets right: {@code 0 == 0 - 0} holds whatever the list actually
     * contains. The two cells that do assert {@code originalItems} / {@code returnedItems} both run over
     * a list that was truncated, so between them the untruncated branch's counts were never read. A
     * packaged-jar run of a two-file Maven tree published 2 extension entries and 24 extractor rows under
     * {@code "originalItems": 0, "returnedItems": 0} — which reads as "nothing was there", the exact
     * confident-empty this feature exists to eliminate, and which a consumer cannot tell apart from a
     * genuinely complete census.
     *
     * <p>So the assertions here are tied to the OBSERVED list sizes rather than to literals: the counts
     * must describe the arrays that shipped beside them.
     */
    @Test
    void anUntruncatedListStatesItsRealItemCountsRatherThanZero(@TempDir Path root) {
        CoverageFixtures.copyFixture("mixed-extension", root);
        CoverageCensus census = CoverageFixtures.coordinator(
                        CoverageFixtures.readingFrom(JAVA_PLUGIN, List.of("*.java"), "src/main/java"),
                        CoverageFixtures.readingFrom("cov-sql", List.of("*.sql"), "src/main/resources"))
                .index(root).coverageCensus();

        // Non-empty AND under the cap: the case that shipped wrong, not the empty-census degenerate one.
        assertThat(census.extensionCounts()).isNotEmpty().hasSizeLessThan(CoverageCensus.MAX_ITEMS);
        assertThat(census.extractorRows()).hasSize(2);

        assertThat(census.extensionTruncation().originalItems())
                .isEqualTo(census.extensionCounts().size());
        assertThat(census.extensionTruncation().returnedItems())
                .isEqualTo(census.extensionCounts().size());
        assertThat(census.extensionTruncation().omittedItems()).isZero();
        assertThat(census.extensionTruncation().reason()).isNull();

        assertThat(census.extractorTruncation().originalItems()).isEqualTo(2);
        assertThat(census.extractorTruncation().returnedItems()).isEqualTo(2);
        assertThat(census.extractorTruncation().omittedItems()).isZero();
        assertThat(census.extractorTruncation().reason()).isNull();

        // The wire projection carries the census's metadata verbatim; a summary that re-derived it would
        // be a second place for the same claim to go wrong.
        CensusSummary summary = CoverageVerdictEvaluator.summarize(census);
        assertThat(summary.extensionTruncation().originalItems())
                .isEqualTo(summary.extensionCounts().size());
        assertThat(summary.extractorTruncation().originalItems())
                .isEqualTo(summary.extractorRows().size());
    }

    /**
     * The extractor list's bounded branch, exercised where it is reachable — the pure projector.
     *
     * <p>{@code extractorRows} is one row per ACTIVE plugin, so with the shipped catalog (a packaged-jar
     * run loads 24) the 100-item cap cannot fire in production; it would take a 101st plugin. That makes
     * an end-to-end truncated-extractor fixture impossible to write honestly, and this cell is deliberately
     * NOT one: it calls {@link CoverageCensusProjector#project} with a synthetic status list, which is
     * exactly the reachability the cap has today. The extension cap, by contrast, fires on any tree with
     * more than 100 distinct extensions and is covered end-to-end by the cells above.
     */
    @Test
    void anExtractorListOverTheCapReportsItsRealOriginalCount() {
        int statusCount = CoverageCensus.MAX_ITEMS + 21;
        List<PluginStatus> statuses = new ArrayList<>();
        Map<String, FileSelector> domains = new LinkedHashMap<>();
        for (int i = 0; i < statusCount; i++) {
            String pluginId = String.format("cov-%03d", i);
            statuses.add(new PluginStatus(pluginId, "0.1.0", PluginRunStatus.COMPLETED, 0, 0, List.of()));
            domains.put(pluginId, FileSelector.of(List.of("*.java"), List.of()));
        }

        CoverageCensus census = CoverageCensusProjector.project("gen-wide",
                new CoverageCensusProjector.WalkInventory(Set.of("app/Alpha.java"), 0, false),
                statuses, domains, List.of(), 0);

        assertThat(census.extractorRows()).hasSize(CoverageCensus.MAX_ITEMS);
        assertThat(census.extractorTruncation().originalItems()).isEqualTo(statusCount);
        assertThat(census.extractorTruncation().returnedItems()).isEqualTo(CoverageCensus.MAX_ITEMS);
        assertThat(census.extractorTruncation().omittedItems())
                .isEqualTo(statusCount - CoverageCensus.MAX_ITEMS);
        assertThat(census.extractorTruncation().reason()).isNotBlank();

        // FR-004(b): the dropped extractor rows get an entries-only remainder. The per-extractor lists
        // OVERLAP (one file can be claimed by several extractors), so there is no walked-file total for
        // them to sum to and the file-count half stays ABSENT rather than zero.
        CensusSummary.Remainder other = CoverageVerdictEvaluator.summarize(census).extractorOther();
        assertThat(other).isNotNull();
        assertThat(other.entriesOmitted()).isEqualTo(statusCount - CoverageCensus.MAX_ITEMS);
        assertThat(other.walkedFileCountOmitted()).isNull();
    }
}
