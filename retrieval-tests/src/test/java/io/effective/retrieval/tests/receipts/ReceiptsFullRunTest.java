package io.effective.retrieval.tests.receipts;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.runtime.index.PluginStatus;
import io.effective.retrieval.core.api.plugin.skip.SkipCategory;
import io.effective.retrieval.core.runtime.index.CoverageCensus;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.receipts.ReceiptSet;
import io.effective.retrieval.core.runtime.index.receipts.ReceiptSummary;
import io.effective.retrieval.core.runtime.index.receipts.SkipReceipt;
import io.effective.retrieval.tests.fixtures.ReceiptFixtures;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import static io.effective.retrieval.tests.fixtures.ReceiptFixtures.ALPHA;
import static io.effective.retrieval.tests.fixtures.ReceiptFixtures.BETA;
import static io.effective.retrieval.tests.fixtures.ReceiptFixtures.GAMMA;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 533 (T019, FR-017 to FR-020, SC-004): one real full index run over a tree whose every skip is known in
 * advance. The receipts are compared row for row with the hand-written ground truth, never with themselves.
 */
class ReceiptsFullRunTest {

    /** The ground truth: (plugin, path, code, category), in the published order (path, plugin, code). */
    static final List<List<String>> EXPECTED = List.of(
            List.of(ALPHA, "src/bad1.alpha", "alpha.parse_failure", "parse_failed"),
            List.of(ALPHA, "src/bad2.alpha", "alpha.parse_failure", "parse_failed"),
            List.of(ALPHA, "src/bad3.alpha", "alpha.parse_failure", "parse_failed"),
            List.of(ALPHA, "src/big.alpha", "alpha.file_too_large", "too_large"),
            List.of(ALPHA, "src/both.alpha", "alpha.parse_failure", "parse_failed"),
            List.of(BETA, "src/both.alpha", "beta.file_too_large", "too_large"),
            List.of(ALPHA, "src/noread.alpha", "alpha.read_failure", "unreadable"),
            List.of(BETA, "src/shared.alpha", "beta.parse_error", "parse_failed"));

    @TempDir
    Path dir;

    static List<List<String>> rows(ReceiptSet set) {
        return set.receipts().stream()
                .map(r -> List.of(r.pluginId(), r.path(), r.code(), r.category().wire()))
                .toList();
    }

    @Test
    void everyKnownSkipIsOneReceiptAndNothingElseIs() {
        Path root = ReceiptFixtures.tree(dir.resolve("project"));
        // FR-017: eight receipts are evidence about the run, never a degraded cause.
        assertThat(ReceiptFixtures.index(root, true).freshness()).isEqualTo("FRESH");

        ReceiptSet set = ReceiptFixtures.receipts(root).orElseThrow();
        assertThat(rows(set)).containsExactlyElementsOf(EXPECTED);
        assertThat(set.unattributedByPlugin())
                .as("the pathless parse failure is counted, under its plugin, and never invents a path")
                .isEqualTo(Map.of(ALPHA, Map.of(SkipCategory.PARSE_FAILED, 1L)));
        assertThat(set.undeterminedDomainPlugins()).containsExactly(GAMMA);
        // D7: a path in details wins, else sourceLocation; both shapes land on the project-relative path.
        assertThat(set.receipts()).filteredOn(r -> r.path().equals("src/big.alpha"))
                .extracting(SkipReceipt::details).containsExactly(Map.of("path", "src/big.alpha", "size", 999));
        assertThat(set.receipts()).filteredOn(r -> r.path().equals("src/noread.alpha"))
                .extracting(SkipReceipt::details).containsExactly(Map.of());
    }

    @Test
    void theInventoryRecordsWhoProducedAndWhoMatchedEachWalkedFile() {
        Path root = ReceiptFixtures.tree(dir.resolve("project"));
        ReceiptFixtures.index(root, true);

        ReceiptSet set = ReceiptFixtures.receipts(root).orElseThrow();
        Map<String, List<List<String>>> expected = new TreeMap<>();
        expected.put("src/ok1.alpha", List.of(List.of(ALPHA), List.of(ALPHA)));
        expected.put("src/empty.alpha", List.of(List.of(), List.of(ALPHA)));
        expected.put("src/shared.alpha", List.of(List.of(ALPHA), List.of(ALPHA, BETA)));
        expected.put("src/both.alpha", List.of(List.of(), List.of(ALPHA, BETA)));
        expected.put("src/thing.beta", List.of(List.of(BETA), List.of(BETA)));
        expected.put("notes.txt", List.of(List.of(), List.of()));
        expected.forEach((path, row) -> {
            ReceiptSet.InventoryRow actual = set.inventory().get(path);
            assertThat(actual).as(path).isNotNull();
            assertThat(List.copyOf(actual.producedBy())).as(path + " producedBy").isEqualTo(row.get(0));
            assertThat(List.copyOf(actual.matchedBy())).as(path + " matchedBy").isEqualTo(row.get(1));
        });
        assertThat(set.inventory()).as("the profile excludes skipme/**").doesNotContainKey("skipme/hidden.alpha");
        assertThat(set.inventory().keySet()).as("every tree file outside skipme/ was walked")
                .containsAll(ReceiptFixtures.TREE.keySet().stream().filter(p -> !p.startsWith("skipme/")).toList());
    }

    @Test
    void theCensusSummaryCountsTheSidecarAndTheBudgetKeepsOnlyItsSample() {
        Path root = ReceiptFixtures.tree(dir.resolve("project"));
        ReceiptFixtures.index(root, true);

        ReceiptSummary summary = ReceiptFixtures.summary(root);
        assertThat(summary.available()).isTrue();
        assertThat(summary.rowCount()).isEqualTo(8);
        assertThat(summary.distinctFileCount()).isEqualTo(7);
        assertThat(summary.rowsByCategory())
                .isEqualTo(Map.of("too_large", 2, "parse_failed", 5, "unreadable", 1, "other", 0));
        assertThat(summary.rowsByPlugin()).isEqualTo(Map.of(ALPHA, 6, BETA, 2));
        assertThat(summary.unattributedByCategory())
                .isEqualTo(Map.of("too_large", 0, "parse_failed", 1, "unreadable", 0, "other", 0));

        IndexingManifest manifest = ReceiptFixtures.manifest(root);
        CoverageCensus census = manifest.coverageCensus();
        Map<String, Integer> skipped = new TreeMap<>();
        census.extractorRows().forEach(row -> skipped.put(row.pluginId(), row.skippedFileCount()));
        assertThat(skipped).isEqualTo(Map.of(ALPHA, 6, BETA, 2, GAMMA, 0));

        // FR-018: the budget kept one sample of five budgeted parse failures (four attributed, one pathless);
        // the receipts kept every attributed one.
        List<Diagnostic> alphaDiagnostics = manifest.pluginStatuses().stream()
                .filter(status -> status.pluginId().equals(ALPHA))
                .map(PluginStatus::diagnostics).findFirst().orElseThrow();
        assertThat(alphaDiagnostics).filteredOn(d -> d.code().equals("alpha.parse_failure")).hasSize(1);
    }
}
