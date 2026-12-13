package io.effective.retrieval.core.runtime.service;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.FlowDiagnosticCodes;
import io.effective.retrieval.core.api.model.FlowExplanationQuery;
import io.effective.retrieval.core.api.model.FlowStep;
import io.effective.retrieval.core.api.model.RetrievalControls;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static io.effective.retrieval.core.runtime.service.FlowExplanationTestSupport.artifact;
import static io.effective.retrieval.core.runtime.service.FlowExplanationTestSupport.indexedService;
import static io.effective.retrieval.core.runtime.service.FlowExplanationTestSupport.link;
import static org.assertj.core.api.Assertions.assertThat;

class FlowExplanationConfidenceTest {
    @TempDir
    Path projectRoot;

    @Test
    void belowThresholdLinksAreNotReturnedOrExpanded() {
        var entry = artifact("artifact:Entry", "artifact", "Entry", "Entry", "role.entry");
        var heuristic = artifact("artifact:Heuristic", "artifact", "Heuristic", "Heuristic", "role.service");
        var exact = artifact("artifact:Exact", "artifact", "Exact", "Exact", "role.service");
        var hidden = artifact("artifact:Hidden", "artifact", "Hidden", "Hidden", "role.data");
        var service = indexedService(projectRoot, "generation-1", List.of(entry, heuristic, exact, hidden),
                List.of(link(entry.id(), heuristic.id(), "calls", Confidence.HEURISTIC),
                        link(heuristic.id(), hidden.id(), "calls", Confidence.EXACT),
                        link(entry.id(), exact.id(), "calls", Confidence.EXACT)));
        RetrievalControls controls = new RetrievalControls(0.85, 10, 32768, 8, 8, 200, true,
                Set.of(), Set.of());

        var result = service.explainFlow(new FlowExplanationQuery(entry.id(), controls, null));

        assertThat(result.steps()).extracting(FlowStep::artifactId).containsExactly(exact.id());
        assertThat(result.diagnostics()).extracting(Diagnostic::code)
                .containsExactly(FlowDiagnosticCodes.CONFIDENCE_FILTERED);
        assertThat(result.diagnostics().getFirst().details()).containsEntry("threshold", 0.85)
                .containsEntry("omittedCount", 1);
    }
}
