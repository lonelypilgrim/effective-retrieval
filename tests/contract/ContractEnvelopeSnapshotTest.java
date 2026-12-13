package contract;

import fixtures.ContractStabilityFixtures;
import io.effective.retrieval.core.api.contract.RetrievalEnvelope;
import io.effective.retrieval.core.api.model.AgentNavigationResponse;
import io.effective.retrieval.core.api.model.RankedResult;
import java.util.Map;
import org.junit.jupiter.api.Test;

class ContractEnvelopeSnapshotTest {
    @Test
    void sharedEnvelopeFieldsStayStable() {
        RetrievalEnvelope<Map<String, Object>> envelope = ContractStabilityFixtures.sharedEnvelope();

        Map<String, Object> snapshot = ContractSnapshotSupport.orderedMap(
                "generation", ContractSnapshotSupport.orderedMap(
                        "artifactGenerationId", envelope.generation().artifactGenerationId(),
                        "graphGenerationId", envelope.generation().graphGenerationId(),
                        "freshness", envelope.generation().freshness()),
                "truncated", envelope.truncated(),
                "truncation", ContractSnapshotSupport.orderedMap(
                        "droppedResults", envelope.truncation().droppedResults(),
                        "reason", envelope.truncation().reason()),
                "responseConfidence", envelope.responseConfidence().countsByBand(),
                "result", envelope.result());

        ContractSnapshotSupport.assertSnapshot("shared response envelope", """
                {
                  generation: {
                    artifactGenerationId: "generation-<ID>",
                    freshness: "CURRENT",
                    graphGenerationId: "graph-contract-022"
                  },
                  responseConfidence: {
                    EXACT: 1
                  },
                  result: {
                    items: [
                      "java.class:com.example.orders.OrderController"
                    ]
                  },
                  truncated: false,
                  truncation: {
                    droppedResults: 0,
                    reason: null
                  }
                }
                """, snapshot);
    }

    @Test
    void agentNavigationEnvelopeFieldsStayStable() {
        AgentNavigationResponse<RankedResult> response = ContractStabilityFixtures.searchEnvelope();

        Map<String, Object> snapshot = ContractSnapshotSupport.orderedMap(
                "generationId", response.generationId(),
                "data", response.data().stream().map(result -> ContractSnapshotSupport.orderedMap(
                        "artifactId", result.artifactId(),
                        "rank", result.rank(),
                        "score", result.score(),
                        "confidence", result.confidence().name(),
                        "evidenceAvailable", result.evidenceAvailable())).toList(),
                "followupHandles", response.followupHandles(),
                "truncated", response.truncated(),
                "continuation", response.continuation(),
                "diagnostics", response.diagnostics(),
                "responseConfidence", response.responseConfidence().countsByBand(),
                "refinementHints", response.refinementHints().stream().map(hint -> ContractSnapshotSupport.orderedMap(
                        "reason", hint.reason(),
                        "expectedEffect", hint.expectedEffect())).toList());

        ContractSnapshotSupport.assertSnapshot("agent navigation envelope", """
                {
                  continuation: null,
                  data: [
                    {
                      artifactId: "java.class:com.example.orders.OrderController",
                      confidence: "EXACT",
                      evidenceAvailable: true,
                      rank: 1,
                      score: 1.0
                    }
                  ],
                  diagnostics: [
                  ],
                  followupHandles: [
                    "get_artifact:java.class:com.example.orders.OrderController"
                  ],
                  generationId: "generation-<ID>",
                  refinementHints: [
                    {
                      expectedEffect: "Narrow to Java classes",
                      reason: "search.too_many_results"
                    }
                  ],
                  responseConfidence: {
                    EXACT: 1
                  },
                  truncated: false
                }
                """, snapshot);
    }
}
