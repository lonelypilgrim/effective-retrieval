package io.effective.retrieval.index.lucene;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.cluster.api.ClusterRecord;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.apache.lucene.index.DirectoryReader;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 196 (T013, FR-006/plan D8) — the {@code LuceneClusterIndex} cached-reader rider:
 * byte-identical repeated searches off ONE reader instance, index-commit invalidation, load-swap
 * invalidation with close-exactly-once BEFORE the prior directory closes, and the empty-index
 * guard. (Honest expectation: ~0 measurable latency win — in-memory directory; the rider is for
 * uniformity of the reopen pattern.)
 */
class LuceneClusterIndexCachingTest {

    private static ClusterRecord cluster(String id, String primaryName, List<String> topTerms) {
        return new ClusterRecord(id, null, primaryName, List.of("artifact-" + id), List.of(), List.of(),
                Map.of(), topTerms, List.of(), List.of(), List.of(), List.of(), null, "gen-001", List.of());
    }

    @Test
    void repeatedSearchesAreIdenticalAndKeepTheSameReaderInstance() {
        LuceneClusterIndex index = new LuceneClusterIndex();
        index.index(List.of(cluster("c1", "Order Processing", List.of("orders", "payment")),
                cluster("c2", "Customer Service", List.of("customer", "profile"))), "gen-1");

        List<String> first = index.search("orders", 5);
        DirectoryReader reader = index.peekCachedReader();
        assertThat(reader).isNotNull();
        List<String> second = index.search("orders", 5);
        List<String> third = index.search("orders", 5);

        assertThat(first).containsExactly("c1");
        assertThat(second).containsExactlyElementsOf(first);
        assertThat(third).containsExactlyElementsOf(first);
        assertThat(index.peekCachedReader()).isSameAs(reader);
        assertThat(reader.getRefCount()).isEqualTo(1);
    }

    @Test
    void indexCommitInvalidatesTheCachedReaderAndServesTheNewClusters() {
        LuceneClusterIndex index = new LuceneClusterIndex();
        index.index(List.of(cluster("c1", "Order Processing", List.of("orders"))), "gen-1");
        assertThat(index.search("orders", 5)).containsExactly("c1");
        DirectoryReader before = index.peekCachedReader();

        index.index(List.of(cluster("c9", "Invoice Module", List.of("invoice"))), "gen-2");

        assertThat(index.search("invoice", 5)).containsExactly("c9");
        assertThat(index.search("orders", 5)).isEmpty();
        assertThat(before.getRefCount()).isZero();
        assertThat(index.peekCachedReader()).isNotSameAs(before);
    }

    @Test
    void loadSwapClosesTheCachedReaderBeforeThePriorDirectoryAndServesTheLoadedIndex(
            @TempDir Path workspace) {
        LuceneClusterIndex builder = new LuceneClusterIndex();
        builder.index(List.of(cluster("c7", "Shipping", List.of("shipping", "logistics"))), "gen-b");
        builder.save(workspace);

        LuceneClusterIndex index = new LuceneClusterIndex();
        index.index(List.of(cluster("c1", "Order Processing", List.of("orders"))), "gen-a");
        assertThat(index.search("orders", 5)).containsExactly("c1");
        DirectoryReader before = index.peekCachedReader();
        assertThat(before).isNotNull();

        index.load(workspace);

        assertThat(index.search("shipping", 5)).containsExactly("c7");
        assertThat(index.search("orders", 5)).isEmpty();
        assertThat(before.getRefCount()).isZero();
    }

    @Test
    void emptyIndexGuardServesEmptyWithoutOpeningAReader() {
        LuceneClusterIndex index = new LuceneClusterIndex();
        assertThat(index.search("anything", 5)).isEmpty();
        assertThat(index.peekCachedReader()).isNull();
        assertThat(index.search("anything", 0)).isEmpty();
    }
}
