package golden;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import java.util.List;
import java.util.Map;
import java.util.stream.StreamSupport;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 055 migration (T024): {@code snapshot.forwardAdjacency()} →
 * {@code snapshot.neighborsOut(id)}; {@code snapshot.links()} →
 * {@code snapshot.linksUnboundedScan()}.
 */
class EnterpriseRouteToTableGraphTest {
    @Test
    void routeBeanDaoAndTablePathKeepsEvidence() {
        Evidence evidence = new Evidence("golden", "src/main/resources/applicationContext.xml", 2, 2,
                "orderService", "fixture", Confidence.EXACT);
        Artifact route = artifact("servlet.mapping:/orders/*", "servlet.mapping", evidence);
        Artifact bean = artifact("spring.bean:orderService", "spring.bean", evidence);
        Artifact table = artifact("db.table:catalog=@missing;schema=@missing;table=u:ORDERS", "db.table", evidence);
        Link one = link("l1", route.id(), bean.id(), "servlet.dispatches", evidence);
        Link two = link("l2", bean.id(), table.id(), "dao.writes", evidence);

        GraphSnapshot snapshot = new GraphSnapshotStore().build("artifacts-1", "graph-1", List.of(route, bean, table),
                List.of(one, two));

        // 055 migration: forwardAdjacency().containsEntry(src, targets) →
        // neighborsOut(src).containsExactly(targets)
        assertThat(snapshot.neighborsOut(route.id())).containsExactly(bean.id());
        assertThat(snapshot.neighborsOut(bean.id())).containsExactly(table.id());
        // links() → linksUnboundedScan()
        assertThat(snapshot.linksUnboundedScan())
                .allSatisfy(link -> assertThat(link.evidence()).containsExactly(evidence));
    }

    private Artifact artifact(String id, String kind, Evidence evidence) {
        return new Artifact(id, kind, "orders", id.substring(id.indexOf(':') + 1), id, "summary", id,
                evidence.sourcePath(), Map.of(), "golden", "artifacts-1", List.of(evidence));
    }

    private Link link(String id, String source, String target, String type, Evidence evidence) {
        return new Link(id, source, target, type, Confidence.EXACT, "flow", Map.of(), "golden", "graph-1",
                List.of(evidence));
    }
}
