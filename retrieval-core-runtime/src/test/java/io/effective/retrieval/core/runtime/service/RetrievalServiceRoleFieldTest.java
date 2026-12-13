package io.effective.retrieval.core.runtime.service;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.ArchitecturalRole;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class RetrievalServiceRoleFieldTest {
    @Test
    void artifactDetailPathExposesStructuredArchitecturalRoleField() {
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        Artifact artifact = artifact();
        search.index(List.of(artifact), "gen-1");
        RetrievalService service = new RetrievalService(null, search, null, new GraphSnapshotStore(), null, null);

        assertThat(service.getArtifact(artifact.id()).orElseThrow().fields())
                .containsEntry(ArchitecturalRole.FIELD, ArchitecturalRole.SERVICE);
    }

    private Artifact artifact() {
        Evidence evidence = new Evidence("spring-beans", "src/Order.java", 1, 2, "Order", "fixture",
                Confidence.EXACT);
        return new Artifact("spring.bean:orderService", "spring.bean", "orders", "orderService",
                "com.acme.OrderService", "summary", "order service", "src/Order.java",
                Map.of(ArchitecturalRole.FIELD, ArchitecturalRole.SERVICE), "spring-beans", "gen-1",
                List.of(evidence));
    }
}
