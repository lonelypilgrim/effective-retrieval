package golden;

import contract.ContractSnapshotSupport;
import fixtures.ContractStabilityFixtures;
import io.effective.retrieval.core.api.model.Link;
import java.util.Map;
import org.junit.jupiter.api.Test;

class ContractLinkFieldGoldenTest {
    @Test
    void representativeLinkFieldsStayStable() {
        var snapshot = ContractSnapshotSupport.sortBy(
                ContractStabilityFixtures.representativeLinks().stream()
                        .map(this::linkContract)
                        .toList(),
                "sourceId", "type", "targetId");

        ContractSnapshotSupport.assertSnapshot("link fields", """
                [
                  {
                    confidence: "EXACT",
                    producer: "contract-fixture",
                    sourceId: "java.class:com.example.orders.OrderController",
                    targetId: "java.method:OrderService.find",
                    type: "calls"
                  },
                  {
                    confidence: "EXACT",
                    producer: "contract-fixture",
                    sourceId: "java.method:OrderController.get",
                    targetId: "spring.bean:orderService",
                    type: "flow.next"
                  },
                  {
                    confidence: "EXACT",
                    producer: "contract-fixture",
                    sourceId: "jpa.entity:com.example.orders.OrderEntity",
                    targetId: "db.table:ORDERS",
                    type: "maps_to"
                  },
                  {
                    confidence: "EXACT",
                    producer: "contract-fixture",
                    sourceId: "mybatis.statement:OrderMapper.selectOrder",
                    targetId: "db.table:ORDERS",
                    type: "reads"
                  },
                  {
                    confidence: "EXACT",
                    producer: "contract-fixture",
                    sourceId: "spring.bean:orderController",
                    targetId: "spring.bean:orderService",
                    type: "injects"
                  },
                  {
                    confidence: "EXACT",
                    producer: "contract-fixture",
                    sourceId: "spring.bean:orderService",
                    targetId: "db.table:ORDERS",
                    type: "impact.depends_on"
                  }
                ]
                """, snapshot);
    }

    private Map<String, Object> linkContract(Link link) {
        return ContractSnapshotSupport.orderedMap(
                "sourceId", link.sourceId(),
                "targetId", link.targetId(),
                "type", link.type(),
                "confidence", link.confidence().name(),
                "producer", link.producer());
    }
}
