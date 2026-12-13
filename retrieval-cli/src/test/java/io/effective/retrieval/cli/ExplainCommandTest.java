package io.effective.retrieval.cli;

import io.effective.retrieval.cli.commands.ExplainCommand;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.FlowExplanationQuery;
import io.effective.retrieval.core.api.model.FlowExplanationResult;
import io.effective.retrieval.core.api.model.FlowStep;
import io.effective.retrieval.core.api.model.GenerationFreshnessState;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class ExplainCommandTest {
    @Test
    void commandBuildsFlowQueryWithControlsCursorAndArtifactKindFilters() {
        ExplainCommand command = new ExplainCommand(" java.class:Entry ", 3, 0.55, 4, 4096,
                "cursor-1", Set.of("calls"), Set.of("java.class", "db.table"));

        FlowExplanationQuery query = command.toQuery();

        assertThat(query.entryArtifactId()).isEqualTo("java.class:Entry");
        assertThat(query.controls().maxDepth()).isEqualTo(3);
        assertThat(query.controls().minScore()).isEqualTo(0.55);
        assertThat(query.controls().maxResults()).isEqualTo(4);
        assertThat(query.controls().maxResponseSize()).isEqualTo(4096);
        assertThat(query.controls().allowedLinkTypes()).containsExactly("calls");
        assertThat(query.allowedArtifactKinds()).containsExactlyInAnyOrder("java.class", "db.table");
        assertThat(query.cursor()).isEqualTo("cursor-1");
    }

    @Test
    void commandPreservesLegacyDatabaseTableEntryForSharedServiceResolution() {
        ExplainCommand command = new ExplainCommand(" db.table:ORDERS ", 3, 0.55, 4, 4096,
                null, Set.of(), Set.of("db.table"));

        FlowExplanationQuery query = command.toQuery();

        assertThat(query.entryArtifactId()).isEqualTo("db.table:ORDERS");
        assertThat(query.allowedArtifactKinds()).containsExactly("db.table");
    }

    @Test
    void facadeDelegatesExplainFlowToSharedService() {
        CapturingRetrievalService service = new CapturingRetrievalService(result());
        RetrievalCliFacade facade = new RetrievalCliFacade(service);
        FlowExplanationQuery query = new FlowExplanationQuery("java.class:Entry");

        FlowExplanationResult result = facade.explainFlow(query);

        assertThat(result.steps()).extracting(FlowStep::artifactId).containsExactly("java.class:Service");
        assertThat(service.lastQuery).isSameAs(query);
    }

    @Test
    void rendersResponseConfidenceInTextOutput() {
        String output = new ExplainCommand("java.class:Entry", 8, 0.25, 20, 32768).render(result());

        assertThat(output).contains("Confidence: highest=EXACT, lowest=EXACT, counts={EXACT=1}");
        assertThat(output).contains("java.class:Service (calls, confidence=EXACT)");
    }

    private static FlowExplanationResult result() {
        return new FlowExplanationResult("java.class:Entry", "generation-1", GenerationFreshnessState.CURRENT,
                "1 flow step(s)", List.of(new FlowStep(1, 1, "java.class:Entry", "java.class:Service",
                "java.class", "Service", "Service", "role.service", "link-1", "calls", Confidence.EXACT,
                "fixture", "flow-test", "generation-1", null, List.of())), null, List.of());
    }

    private static final class CapturingRetrievalService extends RetrievalService {
        private final FlowExplanationResult result;
        private FlowExplanationQuery lastQuery;

        private CapturingRetrievalService(FlowExplanationResult result) {
            this.result = result;
        }

        @Override
        public FlowExplanationResult explainFlow(FlowExplanationQuery query) {
            lastQuery = query;
            return result;
        }
    }
}
