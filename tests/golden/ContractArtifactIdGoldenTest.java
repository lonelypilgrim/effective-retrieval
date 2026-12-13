package golden;

import contract.ContractSnapshotSupport;
import fixtures.ContractStabilityFixtures;
import io.effective.retrieval.core.api.model.Artifact;
import java.util.Map;
import org.junit.jupiter.api.Test;

class ContractArtifactIdGoldenTest {
    @Test
    void representativeArtifactIdsAndKindsStayStable() {
        var snapshot = ContractSnapshotSupport.sortBy(
                ContractStabilityFixtures.representativeArtifacts().stream()
                        .map(this::artifactContract)
                        .toList(),
                "kind", "id");

        ContractSnapshotSupport.assertSnapshot("artifact ids and kinds", """
                [
                  {
                    id: "db.table:ORDERS",
                    kind: "db.table",
                    producer: "contract-fixture",
                    sourceLocation: "src/main/resources/schema.sql:L3"
                  },
                  {
                    id: "java.class:com.example.orders.OrderController",
                    kind: "java.class",
                    producer: "contract-fixture",
                    sourceLocation: "src/main/java/orders/OrderController.java:L12"
                  },
                  {
                    id: "jpa.entity:com.example.orders.OrderEntity",
                    kind: "jpa.entity",
                    producer: "contract-fixture",
                    sourceLocation: "src/main/java/orders/OrderEntity.java:L8"
                  },
                  {
                    id: "mybatis.statement:OrderMapper.selectOrder",
                    kind: "mybatis.statement",
                    producer: "contract-fixture",
                    sourceLocation: "src/main/resources/mappers/OrderMapper.xml:L17"
                  },
                  {
                    id: "spring.bean:orderService",
                    kind: "spring.bean",
                    producer: "contract-fixture",
                    sourceLocation: "src/main/resources/applicationContext.xml:L21"
                  },
                  {
                    id: "sql.table:ORDERS",
                    kind: "sql.table",
                    producer: "contract-fixture",
                    sourceLocation: "src/main/resources/schema.sql:L3"
                  }
                ]
                """, snapshot);
    }

    private Map<String, Object> artifactContract(Artifact artifact) {
        return ContractSnapshotSupport.orderedMap(
                "id", artifact.id(),
                "kind", artifact.kind(),
                "sourceLocation", artifact.sourceLocation(),
                "producer", artifact.producer());
    }
}
