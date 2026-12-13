package golden;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.plugin.java.JavaSourceArtifactExtractor;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class JavaExtractorGoldenFixtureTest {
    @Test
    void sampleEnterpriseAppJavaArtifactsAreSourceBackedAndDeterministic() {
        List<Artifact> artifacts = new JavaSourceArtifactExtractor().extract(Path.of("samples/sample-enterprise-app"));

        assertThat(artifacts).extracting(Artifact::id).containsExactly(
                "java.class:com.example.orders.OrderController",
                "java.field:com.example.orders.OrderController#orderService",
                "java.constructor:com.example.orders.OrderController#<init>(OrderServiceImpl)",
                "java.method:com.example.orders.OrderController#showOrder(String)",
                "java.class:com.example.orders.OrderDao",
                "java.method:com.example.orders.OrderDao#findOrder(String)",
                "java.class:com.example.orders.OrderEntity",
                "java.field:com.example.orders.OrderEntity#id",
                "java.class:com.example.orders.OrderRoute",
                "java.field:com.example.orders.OrderRoute#orderService",
                "java.method:com.example.orders.OrderRoute#getOrder(String)",
                "java.class:com.example.orders.OrderService",
                "java.field:com.example.orders.OrderService#orderDao",
                "java.constructor:com.example.orders.OrderService#<init>(OrderDao)",
                "java.method:com.example.orders.OrderService#loadOrder(String)",
                "java.class:com.example.orders.OrderServiceImpl",
                "java.field:com.example.orders.OrderServiceImpl#orderDao",
                "java.constructor:com.example.orders.OrderServiceImpl#<init>(OrderDao)",
                "java.method:com.example.orders.OrderServiceImpl#loadOrder(String)",
                "java.class:com.example.orders.ambiguous.PrimaryOrderDao",
                "java.class:com.example.orders.ambiguous.SecondaryOrderDao"
        );
        assertThat(renderEvidence(artifact(artifacts, "java.class:com.example.orders.OrderController")))
                .isEqualTo("src/main/java/com/example/orders/OrderController.java:L3-L13");
        assertThat(renderEvidence(artifact(artifacts, "java.class:com.example.orders.OrderService")))
                .isEqualTo("src/main/java/com/example/orders/OrderService.java:L4-L14");
        assertThat(renderEvidence(artifact(artifacts, "java.class:com.example.orders.OrderServiceImpl")))
                .isEqualTo("src/main/java/com/example/orders/OrderServiceImpl.java:L3-L13");
        assertThat(renderEvidence(artifact(artifacts, "java.method:com.example.orders.OrderDao#findOrder(String)")))
                .isEqualTo("src/main/java/com/example/orders/OrderDao.java:L4-L7");
        assertThat(renderEvidence(artifact(artifacts, "java.field:com.example.orders.OrderEntity#id")))
                .isEqualTo("src/main/java/com/example/orders/OrderEntity.java:L5-L5");
    }

    private String renderEvidence(Artifact artifact) {
        var evidence = artifact.evidence().getFirst();
        return evidence.sourcePath() + ":L" + evidence.lineStart() + "-L" + evidence.lineEnd();
    }

    private Artifact artifact(List<Artifact> artifacts, String id) {
        return artifacts.stream()
                .filter(artifact -> artifact.id().equals(id))
                .findFirst()
                .orElseThrow(() -> new AssertionError("Missing artifact " + id));
    }
}
