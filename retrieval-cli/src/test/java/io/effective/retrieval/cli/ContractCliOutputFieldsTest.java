package io.effective.retrieval.cli;

import io.effective.retrieval.cli.commands.ExplainCommand;
import io.effective.retrieval.cli.commands.GetCommand;
import io.effective.retrieval.cli.commands.ImpactCommand;
import io.effective.retrieval.cli.commands.SearchCommand;
import io.effective.retrieval.core.api.contract.RetrievalEnvelope;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.FlowExplanationResult;
import io.effective.retrieval.core.api.model.GenerationFreshnessState;
import io.effective.retrieval.core.api.model.ImpactHop;
import io.effective.retrieval.core.api.model.ImpactResult;
import io.effective.retrieval.core.api.model.MatchPhase;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.ResponseConfidence;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class ContractCliOutputFieldsTest {
    @Test
    void searchOutputPreservesNavigationContractLabels() {
        RankedResult result = new RankedResult("java.class:OrderService", "java.class:OrderService",
                "OrderService", "com.example.OrderService", MatchPhase.EXACT, 1, 1.0,
                List.of("id"), "src/OrderService.java:L1-L5", true, "fixture", Confidence.EXACT);
        var response = new io.effective.retrieval.core.api.model.AgentNavigationResponse<>("generation-1",
                List.of(result), "1 ranked result(s)", List.of(result.artifactId()), false, 256,
                null, List.of(), new ResponseConfidence(Confidence.EXACT, Confidence.EXACT, Map.of("EXACT", 1)));

        String output = new SearchCommand("order", null, null, 0.0, 10, 4096).render(response);

        assertThat(output).contains("Confidence: highest=EXACT", "counts={EXACT=1}",
                "[1] java.class:OrderService", "confidence=EXACT");
    }

    @Test
    void getImpactAndExplainOutputsPreserveContractLabels() {
        Artifact artifact = new Artifact("java.class:OrderService", "java.class", "orders", "OrderService",
                "com.example.OrderService", "summary", "OrderService",
                "src/OrderService.java:L1-L5", Map.of(), "contract", "generation-1",
                List.of(new Evidence("contract", "src/OrderService.java", 1, 5, "class OrderService",
                        "fixture", Confidence.EXACT)));
        String get = new GetCommand(artifact.id(), false, false, 10).render(
                RetrievalEnvelope.success("generation-1", "graph-1", "CURRENT", artifact,
                        new ResponseConfidence(Confidence.EXACT, Confidence.EXACT, Map.of("EXACT", 1))));
        String impact = new ImpactCommand(artifact.id(), "", "", 8, 0.0, 10, 4096).render(
                new ImpactResult(artifact.id(), List.of(new ImpactHop("db.table:ORDERS", "db.table",
                        "ORDERS", 1, "reads", "schema.sql:L3", Confidence.EXACT)),
                        GenerationFreshnessState.CURRENT, null, List.of(),
                        new ResponseConfidence(Confidence.EXACT, Confidence.EXACT, Map.of("EXACT", 1))));
        String explain = new ExplainCommand(artifact.id(), 8, 0.0, 10, 4096).render(
                new FlowExplanationResult(artifact.id(), "generation-1", GenerationFreshnessState.CURRENT,
                        "0 flow step(s)", List.of(), null, List.of(),
                        new ResponseConfidence(null, null, Map.of())));

        assertThat(get).contains("Artifact: java.class:OrderService", "Confidence: highest=EXACT",
                "counts={EXACT=1}");
        assertThat(impact).contains("Impact analysis for: java.class:OrderService", "Freshness: CURRENT",
                "Confidence: highest=EXACT", "Dependents (1):", "db.table:ORDERS", "confidence=EXACT");
        assertThat(explain).contains("0 flow step(s)", "Confidence: highest=null", "counts={}");
    }
}
