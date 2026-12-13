package io.effective.retrieval.graph.snapshot;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

class PersistedGraphSnapshotStoreTest {
    @TempDir
    Path tempDir;

    @Test
    void persistsAndReloadsGraphSnapshotWithEvidence() {
        Evidence evidence = new Evidence("test", "src/OrderService.java", 1, 1, "link", "fixture",
                Confidence.EXACT);
        Artifact source = artifact("java.class:OrderService", "OrderService", evidence);
        Artifact target = artifact("db.table:ORDERS", "ORDERS", evidence);
        Link link = new Link("link-1", source.id(), target.id(), "java.reads", Confidence.EXACT,
                "reads table", Map.of(), "test", "graph-1", List.of(evidence));
        GraphSnapshotStore store = new GraphSnapshotStore();
        GraphSnapshot snapshot = store.build("artifacts-1", "graph-1", List.of(source, target), List.of(link));
        Path file = tempDir.resolve("graph.json");

        store.save(file, snapshot);
        GraphSnapshot reloaded = store.load(file);

        assertThat(reloaded.linksUnboundedScan()).extracting(Link::id).containsExactly("link-1");
        assertThat(reloaded.neighborsOut(source.id())).containsExactly(target.id());
    }

    private Artifact artifact(String id, String name, Evidence evidence) {
        return new Artifact(id, id.substring(0, id.indexOf(':')), "orders", name, name, "summary", name,
                "src/OrderService.java", Map.of(), "test", "artifacts-1", List.of(evidence));
    }
}
