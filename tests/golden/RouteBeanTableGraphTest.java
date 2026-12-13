package golden;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class RouteBeanTableGraphTest {
    @Test
    void tracesBeanToTableWithCyclesAndMaxHopBoundaries() {
        Evidence evidence = new Evidence("test", "fixture", 1, 1, "x", "fixture", Confidence.EXACT);
        Artifact bean = artifact("spring.bean:orderService", "spring.bean", evidence);
        Artifact dao = artifact("java.class:com.example.orders.OrderDao", "java.class", evidence);
        Artifact statement = artifact("mybatis.statement:com.example.orders.OrderMapper.selectOrder", "mybatis.statement", evidence);
        Artifact table = artifact("db.table:catalog=@missing;schema=@missing;table=u:ORDERS", "db.table", evidence);
        List<Link> links = List.of(
                link(bean.id(), dao.id(), "injects", evidence),
                link(dao.id(), statement.id(), "invokes", evidence),
                link(statement.id(), table.id(), "reads", evidence),
                link(table.id(), bean.id(), "documents", evidence));

        var snapshot = new GraphSnapshotStore().build("artifacts-1", "graph-1", List.of(bean, dao, statement, table), links);
        List<List<String>> paths = new GraphTraversalService().forwardPaths(snapshot, bean.id(), table.id(), 8);

        assertThat(paths).containsExactly(List.of(bean.id(), dao.id(), statement.id(), table.id()));
        assertThat(new GraphTraversalService().reversePaths(snapshot, table.id(), bean.id(), 8))
                .containsExactly(List.of(table.id(), statement.id(), dao.id(), bean.id()));
        assertThat(new GraphTraversalService().forwardPaths(snapshot, bean.id(), table.id(), 1)).isEmpty();
        assertThat(new GraphTraversalService().forwardPaths(snapshot, bean.id(), "missing", 8)).isEmpty();
    }

    private Artifact artifact(String id, String kind, Evidence evidence) {
        return new Artifact(id, kind, "root", id.substring(id.indexOf(':') + 1), id.substring(id.indexOf(':') + 1),
                "summary", id, "fixture", Map.of(), "test", "artifacts-1", List.of(evidence));
    }

    private Link link(String source, String target, String type, Evidence evidence) {
        return new Link(source + ":" + type + ":" + target, source, target, type, Confidence.EXACT,
                "fixture", Map.of(), "test", "graph-1", List.of(evidence));
    }
}
