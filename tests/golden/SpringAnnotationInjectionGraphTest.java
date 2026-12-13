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

class SpringAnnotationInjectionGraphTest {
    @Test
    void traversesAnnotationBeanInjectionPathThroughGraphSnapshot() {
        Evidence evidence = new Evidence("spring-beans", "src/main/java/com/acme/orders/OrderBeans.java",
                21, 21, "Spring constructor injection", "Spring explicit constructor injection", Confidence.EXACT);
        Artifact service = artifact("spring.bean:orderService", "spring.bean", evidence);
        Artifact repository = artifact("spring.bean:orderRepository", "spring.bean", evidence);
        Link injects = new Link("spring.bean:orderService:injects:spring.bean:orderRepository:L21",
                service.id(), repository.id(), "injects", Confidence.EXACT,
                "Spring explicit constructor injection", Map.of("injectionKind", "constructor"),
                "spring-beans", "graph-1", List.of(evidence));

        var snapshot = new GraphSnapshotStore().build("artifacts-1", "graph-1", List.of(service, repository),
                List.of(injects));

        assertThat(new GraphTraversalService().forwardPaths(snapshot, service.id(), repository.id(), 2))
                .containsExactly(List.of(service.id(), repository.id()));
        assertThat(new GraphTraversalService().reversePaths(snapshot, repository.id(), service.id(), 2))
                .containsExactly(List.of(repository.id(), service.id()));
    }

    private Artifact artifact(String id, String kind, Evidence evidence) {
        return new Artifact(id, kind, "root", id.substring(id.indexOf(':') + 1),
                id.substring(id.indexOf(':') + 1), "summary", id,
                evidence.sourcePath(), Map.of(), "spring-beans", "artifacts-1", List.of(evidence));
    }
}
