package io.effective.retrieval.core.runtime.index;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.effective.retrieval.core.runtime.index.receipts.ReceiptSummary;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 533 (T018, FR-021): the census's receipt fields are additive. Without them the census is the pre-feature
 * census byte for byte, a pre-feature census reads with no summary, and nothing feature 345 derives from the census
 * moves when they are added.
 */
class CoverageCensusReceiptTest {

    private static final ObjectMapper MAPPER = new ObjectMapper().findAndRegisterModules();

    @TempDir
    Path dir;

    private CoverageCensus indexedCensus() throws Exception {
        Path root = dir.resolve("project");
        CoverageFixtures.writeJava(root, "src/app/A.java");
        IndexingCoordinator coordinator = CoverageFixtures.coordinator(
                CoverageFixtures.readingFrom("p", List.of("*.java"), "src"));
        coordinator.index(root);
        return new IndexingManifestStore().load(IndexingCoordinator.manifestPath(root)).orElseThrow()
                .coverageCensus();
    }

    @Test
    void withoutReceiptsTheCensusSerialisesWithNeitherKey() throws Exception {
        CoverageCensus census = indexedCensus();
        CoverageCensus bare = census.withReceipts(null, Map.of());

        String json = MAPPER.writeValueAsString(bare);
        assertThat(json).doesNotContain("receiptSummary").doesNotContain("skippedFileCount");
        CoverageCensus legacy = MAPPER.readValue(json, CoverageCensus.class);
        assertThat(legacy.receiptSummary()).isNull();
        assertThat(legacy.extractorRows()).allSatisfy(row -> assertThat(row.skippedFileCount()).isNull());
        assertThat(MAPPER.writeValueAsString(legacy)).as("a pre-feature census round-trips byte for byte")
                .isEqualTo(json);
    }

    @Test
    void addingReceiptsChangesOnlyTheReceiptFields() throws Exception {
        CoverageCensus census = indexedCensus();
        assertThat(census.receiptSummary()).as("a real run publishes a summary").isNotNull();
        CoverageCensus bare = census.withReceipts(null, Map.of());

        ObjectNode with = MAPPER.valueToTree(census);
        ObjectNode without = MAPPER.valueToTree(bare);
        with.remove("receiptSummary");
        with.withArray("extractorRows").forEach(row -> ((ObjectNode) row).remove("skippedFileCount"));
        assertThat(with).as("verdict, completeness and every 345 field unchanged").isEqualTo(without);
        assertThat(census.receiptSummary().rowCount()).isZero();
        assertThat(census.extractorRows()).allSatisfy(row -> assertThat(row.skippedFileCount()).isZero());
    }

    @Test
    void anUnavailableSummaryCarriesOnlyItsReason() throws Exception {
        ReceiptSummary unavailable = ReceiptSummary.unavailable(ReceiptSummary.CARRY_FORWARD_UNAVAILABLE);
        assertThat(MAPPER.writeValueAsString(unavailable))
                .isEqualTo("{\"schemaVersion\":1,\"unavailableReason\":\"carry_forward_unavailable\"}");
        assertThatThrownBy(() -> new ReceiptSummary(1, "x", "sha", null, null, null, null, null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ReceiptSummary(1, null, "sha", 1, null, null, null, null))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
