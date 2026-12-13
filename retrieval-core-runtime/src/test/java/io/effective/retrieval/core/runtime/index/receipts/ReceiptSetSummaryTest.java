package io.effective.retrieval.core.runtime.index.receipts;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.core.api.plugin.skip.SkipCategory;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;

/**
 * Feature 533 (data model, FR-012a): the receipt set's invariants and the census summary derived from it. The
 * summary's maps reach the manifest bytes, so their order is pinned. `Map.copyOf` order changes from one JVM to the
 * next, and that once made two identical runs publish different manifests.
 */
class ReceiptSetSummaryTest {

    private static SkipReceipt receipt(String plugin, String path, String code, SkipCategory category) {
        return new SkipReceipt(plugin, path, code, category, Map.of());
    }

    private static ReceiptSet set(List<SkipReceipt> receipts, Map<String, Map<SkipCategory, Long>> unattributed) {
        return new ReceiptSet(new TreeSet<>(), new TreeMap<>(), receipts, unattributed);
    }

    @Test
    void receiptsAreSortedByPathThenPluginThenCodeWhateverTheInputOrder() {
        ReceiptSet set = set(List.of(
                receipt("b", "x", "b.parse_failure", SkipCategory.PARSE_FAILED),
                receipt("a", "y", "a.file_too_large", SkipCategory.TOO_LARGE),
                receipt("a", "x", "a.read_failure", SkipCategory.UNREADABLE),
                receipt("a", "x", "a.file_too_large", SkipCategory.TOO_LARGE)), Map.of());

        assertThat(set.receipts()).extracting(r -> r.path() + "|" + r.pluginId() + "|" + r.code()).containsExactly(
                "x|a|a.file_too_large", "x|a|a.read_failure", "x|b|b.parse_failure", "y|a|a.file_too_large");
    }

    @Test
    void twoReceiptsWithOneIdentityAreRefused() {
        assertThatThrownBy(() -> set(List.of(
                receipt("a", "x", "a.parse_failure", SkipCategory.PARSE_FAILED),
                new SkipReceipt("a", "x", "a.parse_failure", SkipCategory.PARSE_FAILED, Map.of("n", 2))), Map.of()))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("duplicate receipt");
    }

    @Test
    void everyReceiptPathHasAnInventoryRowAndZeroCountsAreDropped() {
        Map<SkipCategory, Long> zeros = new LinkedHashMap<>();
        zeros.put(SkipCategory.OTHER, 0L);
        Map<SkipCategory, Long> mixed = new LinkedHashMap<>();
        mixed.put(SkipCategory.TOO_LARGE, 0L);
        mixed.put(SkipCategory.UNREADABLE, 2L);
        ReceiptSet set = set(List.of(receipt("a", "only-a-receipt", "a.read_failure", SkipCategory.UNREADABLE)),
                Map.of("zero", zeros, "mixed", mixed));

        assertThat(set.inventory()).containsOnlyKeys("only-a-receipt");
        assertThat(set.inventory().get("only-a-receipt").producedBy()).isEmpty();
        assertThat(set.unattributedByPlugin()).isEqualTo(Map.of("mixed", Map.of(SkipCategory.UNREADABLE, 2L)));
        assertThat(set.plugins()).as("the index table names every plugin the set mentions")
                .containsExactly("a", "mixed");
        assertThat(set.unattributedTotals()).containsExactly(Map.entry(SkipCategory.TOO_LARGE, 0L),
                Map.entry(SkipCategory.PARSE_FAILED, 0L), Map.entry(SkipCategory.UNREADABLE, 2L),
                Map.entry(SkipCategory.OTHER, 0L));
    }

    @Test
    void aLinkShareLargerThanTheTotalItIsAShareOfIsRefused() {
        Map<String, Map<SkipCategory, Long>> total = Map.of("a", Map.of(SkipCategory.OTHER, 1L));
        assertThatThrownBy(() -> new ReceiptSet(new TreeSet<>(), new TreeMap<>(), List.of(), total,
                Map.of("a", Map.of(SkipCategory.OTHER, 2L)))).isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("exceeds the total");
        assertThat(new ReceiptSet(new TreeSet<>(), new TreeMap<>(), List.of(), total, total)
                .linkUnattributedByPlugin()).isEqualTo(total);
    }

    @Test
    void skippedFileCountIsDistinctPathsPerPluginNotRows() {
        ReceiptSet set = set(List.of(
                receipt("a", "x", "a.parse_failure", SkipCategory.PARSE_FAILED),
                receipt("a", "x", "a.read_failure", SkipCategory.UNREADABLE),
                receipt("a", "y", "a.parse_failure", SkipCategory.PARSE_FAILED),
                receipt("b", "x", "b.parse_failure", SkipCategory.PARSE_FAILED)), Map.of());

        assertThat(set.skippedFileCountByPlugin()).isEqualTo(Map.of("a", 2, "b", 1));
    }

    @Test
    void theSummaryCountsRowsFilesCategoriesPluginsAndUnattributed() {
        ReceiptSet set = set(List.of(
                receipt("a", "x", "a.parse_failure", SkipCategory.PARSE_FAILED),
                receipt("b", "x", "b.file_too_large", SkipCategory.TOO_LARGE),
                receipt("a", "y", "a.parse_failure", SkipCategory.PARSE_FAILED)),
                Map.of("b", Map.of(SkipCategory.OTHER, 3L)));

        ReceiptSummary summary = ReceiptSummary.of(set, "abc");

        assertThat(summary.available()).isTrue();
        assertThat(summary.sidecarSha256()).isEqualTo("abc");
        assertThat(summary.rowCount()).isEqualTo(3);
        assertThat(summary.distinctFileCount()).isEqualTo(2);
        assertThat(summary.rowsByCategory()).containsExactly(Map.entry("too_large", 1), Map.entry("parse_failed", 2),
                Map.entry("unreadable", 0), Map.entry("other", 0));
        assertThat(summary.rowsByPlugin()).containsExactly(Map.entry("a", 2), Map.entry("b", 1));
        assertThat(summary.unattributedByCategory()).containsExactly(Map.entry("too_large", 0),
                Map.entry("parse_failed", 0), Map.entry("unreadable", 0), Map.entry("other", 3));
    }

    @Test
    void theSummaryMapsSerialiseInCategoryOrderWhateverTheInputMapOrder() throws Exception {
        Map<String, Integer> scrambled = new LinkedHashMap<>();
        scrambled.put("other", 4);
        scrambled.put("zz-unknown", 9);
        scrambled.put("unreadable", 3);
        scrambled.put("parse_failed", 2);
        scrambled.put("too_large", 1);
        Map<String, Integer> plugins = new LinkedHashMap<>();
        plugins.put("z", 1);
        plugins.put("a", 2);

        ReceiptSummary summary = new ReceiptSummary(1, null, "s", 3, 2, scrambled, plugins, Map.copyOf(scrambled));

        String json = new ObjectMapper().writeValueAsString(summary);
        String categories = "{\"too_large\":1,\"parse_failed\":2,\"unreadable\":3,\"other\":4,\"zz-unknown\":9}";
        assertThat(json).contains("\"rowsByCategory\":" + categories)
                .contains("\"unattributedByCategory\":" + categories)
                .contains("\"rowsByPlugin\":{\"a\":2,\"z\":1}");
    }

    @Test
    void anUnavailableSummaryCarriesOnlyItsReasonAndAMixedOneIsRefused() {
        ReceiptSummary unavailable = ReceiptSummary.unavailable(ReceiptSummary.CARRY_FORWARD_UNAVAILABLE);
        assertThat(unavailable.available()).isFalse();
        assertThat(unavailable.unavailableReason()).isEqualTo("carry_forward_unavailable");
        assertThat(unavailable.sidecarSha256()).isNull();
        assertThat(unavailable.rowCount()).isNull();

        assertThatThrownBy(() -> new ReceiptSummary(1, "carry_forward_unavailable", "s", null, null, null, null,
                null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ReceiptSummary(1, null, "s", 1, 1, Map.of(), Map.of(), null))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void aCategoryReadsFromItsWireNameOnly() {
        for (SkipCategory category : SkipCategory.values()) {
            assertThat(SkipCategory.fromWire(category.wire())).contains(category);
        }
        assertThat(SkipCategory.fromWire("TOO_LARGE")).as("the wire form is lower case").isEmpty();
        assertThat(SkipCategory.fromWire("too-large")).isEmpty();
        assertThat(SkipCategory.fromWire(null)).isEmpty();
    }
}
