package io.effective.retrieval.index.lucene;

import io.effective.retrieval.cluster.api.ClusterRecord;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

class ClusterLuceneIndexTest {

    private static ClusterRecord cluster(String id, String primaryName, List<String> topTerms,
            List<String> tableNames, List<String> memberArtifactIds) {
        return new ClusterRecord(
                id,
                null,
                primaryName,
                memberArtifactIds,
                List.of(),
                List.of(),
                Map.of(),
                topTerms,
                tableNames,
                List.of(),
                List.of(),
                List.of(),
                null,
                "gen-001",
                List.of()
        );
    }

    private static final ClusterRecord CLUSTER1 = cluster(
            "cluster-1",
            "Order Processing",
            List.of("orders", "payment"),
            List.of("orders_tbl"),
            List.of("artifact-a", "artifact-b")
    );

    private static final ClusterRecord CLUSTER2 = cluster(
            "cluster-2",
            "Customer Service",
            List.of("customer", "profile"),
            List.of("customer_tbl"),
            List.of("artifact-c")
    );

    private static final ClusterRecord CLUSTER3 = cluster(
            "cluster-3",
            "Invoice Module",
            List.of("invoice", "billing"),
            List.of("invoice_tbl"),
            List.of("artifact-d", "artifact-e")
    );

    @Test
    void indexAndSearchByTerm() {
        LuceneClusterIndex index = new LuceneClusterIndex();
        index.index(List.of(CLUSTER1, CLUSTER2, CLUSTER3), "gen-001");

        List<String> results = index.search("customer", 10);

        assertThat(results).isNotEmpty();
        assertThat(results.get(0)).isEqualTo("cluster-2");
    }

    @Test
    void searchByTableName() {
        LuceneClusterIndex index = new LuceneClusterIndex();
        index.index(List.of(CLUSTER1, CLUSTER2, CLUSTER3), "gen-001");

        List<String> results = index.search("invoice_tbl", 10);

        assertThat(results.get(0)).isEqualTo("cluster-3");
    }

    @Test
    void absentTermReturnsEmpty() {
        LuceneClusterIndex index = new LuceneClusterIndex();
        index.index(List.of(CLUSTER1, CLUSTER2, CLUSTER3), "gen-001");

        List<String> results = index.search("zzznomatch", 10);

        assertThat(results).isEmpty();
    }

    @Test
    void saveAndLoadRoundTrip(@TempDir Path tempDir) {
        LuceneClusterIndex original = new LuceneClusterIndex();
        original.index(List.of(CLUSTER1), "gen-001");
        original.save(tempDir);

        LuceneClusterIndex loaded = new LuceneClusterIndex();
        loaded.load(tempDir);
        List<String> results = loaded.search("orders", 10);

        assertThat(results).contains("cluster-1");
    }
}
