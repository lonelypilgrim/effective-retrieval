package io.effective.retrieval.graph.snapshot;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.ArchitecturalRole;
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

class PersistedGraphSnapshotRoleFieldsTest {
    @TempDir
    Path tempDir;

    @Test
    void saveLoadPreservesLinkArchitecturalRoleFields() {
        GraphSnapshotStore store = new GraphSnapshotStore();
        Link link = link("jpa.entity:Order:maps_to:db.table:ORDERS", "jpa.entity:Order", "db.table:ORDERS");
        GraphSnapshot snapshot = store.build("artifacts-1", "graph-1",
                List.of(artifact("jpa.entity:Order"), artifactDbTable("db.table:ORDERS")),
                List.of(link));

        Path file = tempDir.resolve("graph-snapshot.json");
        store.save(file, snapshot);
        GraphSnapshot loaded = store.load(file);

        assertThat(loaded.linksUnboundedScan().iterator().next().fields())
                .containsEntry(ArchitecturalRole.FIELD, ArchitecturalRole.DATA_STORE)
                .containsEntry("role", "legacy-link-role");
    }

    private Artifact artifact(String id) {
        return new Artifact(id, "jpa.entity", "orders", "Order", id, "summary", id,
                "src/Order.java", Map.of(), "jpa-hibernate", "gen-1", List.of(evidence()));
    }

    private Artifact artifactDbTable(String id) {
        return new Artifact(id, "db.table", "orders", "ORDERS", id, "summary", id,
                "src/Order.java", Map.of(), "jpa-hibernate", "gen-1", List.of(evidence()));
    }

    private Link link(String id, String sourceId, String targetId) {
        return new Link(id, sourceId, targetId, "maps_to", Confidence.EXACT, "maps to table",
                Map.of(ArchitecturalRole.FIELD, ArchitecturalRole.DATA_STORE, "role", "legacy-link-role"),
                "jpa-hibernate", "gen-1",
                List.of(evidence()));
    }

    private Evidence evidence() {
        return new Evidence("jpa-hibernate", "src/Order.java", 1, 2, "Order", "fixture", Confidence.EXACT);
    }
}
