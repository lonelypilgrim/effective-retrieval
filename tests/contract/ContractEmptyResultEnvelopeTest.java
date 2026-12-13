package contract;

import fixtures.ContractStabilityFixtures;
import java.util.Map;
import org.junit.jupiter.api.Test;

class ContractEmptyResultEnvelopeTest {
    @Test
    void searchEmptyResultEnvelopeStaysSuccessfulAndExplicit() {
        var response = ContractStabilityFixtures.emptySearchEnvelope();

        Map<String, Object> snapshot = ContractSnapshotSupport.orderedMap(
                "generationId", response.generationId(),
                "data", response.data(),
                "diagnostics", response.diagnostics(),
                "truncated", response.truncated(),
                "responseConfidence", ContractSnapshotSupport.orderedMap(
                        "highest", response.responseConfidence().highest(),
                        "lowest", response.responseConfidence().lowest(),
                        "countsByBand", response.responseConfidence().countsByBand()),
                "refinementHints", response.refinementHints());

        ContractSnapshotSupport.assertSnapshot("empty search envelope", """
                {
                  data: [
                  ],
                  diagnostics: [
                    "search.no_results"
                  ],
                  generationId: "generation-<ID>",
                  refinementHints: [
                  ],
                  responseConfidence: {
                    countsByBand: {
                    },
                    highest: null,
                    lowest: null
                  },
                  truncated: false
                }
                """, snapshot);
    }

    @Test
    void impactEmptyResultEnvelopeStaysSuccessfulAndExplicit() {
        var response = ContractStabilityFixtures.emptyImpact();

        Map<String, Object> snapshot = ContractSnapshotSupport.orderedMap(
                "originArtifactId", response.originArtifactId(),
                "impacted", response.impacted(),
                "freshnessState", response.freshnessState().name(),
                "diagnostics", response.diagnostics().stream().map(diagnostic -> diagnostic.code()).toList(),
                "responseConfidence", response.responseConfidence().countsByBand());

        ContractSnapshotSupport.assertSnapshot("empty impact envelope", """
                {
                  diagnostics: [
                    "impact.no_impacted_artifacts"
                  ],
                  freshnessState: "CURRENT",
                  impacted: [
                  ],
                  originArtifactId: "java.class:Missing",
                  responseConfidence: {
                  }
                }
                """, snapshot);
    }

    @Test
    void traceAndExplainFlowEmptyResultEnvelopeStaysSuccessfulAndExplicit() {
        var response = ContractStabilityFixtures.emptyFlow();

        Map<String, Object> snapshot = ContractSnapshotSupport.orderedMap(
                "entryArtifactId", response.entryArtifactId(),
                "generationId", response.generationId(),
                "freshnessState", response.freshnessState().name(),
                "steps", response.steps(),
                "continuation", ContractSnapshotSupport.orderedMap(
                        "hasMore", response.continuation().hasMore(),
                        "offset", response.continuation().offset(),
                        "diagnostics", response.continuation().diagnostics()),
                "diagnostics", response.diagnostics().stream().map(diagnostic -> diagnostic.code()).toList(),
                "responseConfidence", response.responseConfidence().countsByBand());

        ContractSnapshotSupport.assertSnapshot("empty trace/path and explain-flow envelope", """
                {
                  continuation: {
                    diagnostics: [
                    ],
                    hasMore: false,
                    offset: 0
                  },
                  diagnostics: [
                    "flow.no_downstream_flow"
                  ],
                  entryArtifactId: "java.class:Missing",
                  freshnessState: "CURRENT",
                  generationId: "generation-<ID>",
                  responseConfidence: {
                  },
                  steps: [
                  ]
                }
                """, snapshot);
    }
}
