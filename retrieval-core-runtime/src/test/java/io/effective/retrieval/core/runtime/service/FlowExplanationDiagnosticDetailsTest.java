package io.effective.retrieval.core.runtime.service;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.FlowDiagnosticCodes;
import io.effective.retrieval.core.api.model.FlowExplanationQuery;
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

class FlowExplanationDiagnosticDetailsTest {
    @TempDir
    Path projectRoot;

    @Test
    void noDownstreamDiagnosticIsActionableAndGenerationScoped() {
        var service = indexedService(projectRoot, "generation-1",
                List.of(artifact("artifact:Entry", "artifact", "Entry", "Entry", "role.entry")),
                List.of());

        var result = service.explainFlow(new FlowExplanationQuery("artifact:Entry"));

        assertThat(result.steps()).isEmpty();
        assertThat(result.diagnostics()).singleElement().satisfies(diagnostic -> {
            assertThat(diagnostic.code()).isEqualTo(FlowDiagnosticCodes.NO_DOWNSTREAM_FLOW);
            assertThat(diagnostic.affectedArtifactIds()).containsExactly("artifact:Entry");
            assertThat(diagnostic.generationId()).isEqualTo("generation-1");
            assertThat(diagnostic.producer()).isEqualTo("core-runtime");
            assertThat(diagnostic.recommendedAction()).contains("Inspect the flow request");
            assertThat(diagnostic.details()).isEmpty();
        });
    }

    @Test
    void truncationDiagnosticIncludesNextOffsetAndAcceptedCount() {
        var entry = artifact("artifact:Entry", "artifact", "Entry", "Entry", "role.entry");
        var targetOne = artifact("artifact:Target01", "artifact", "Target01", "Target01", "role.service");
        var targetTwo = artifact("artifact:Target02", "artifact", "Target02", "Target02", "role.service");
        var targetThree = artifact("artifact:Target03", "artifact", "Target03", "Target03", "role.service");
        var service = indexedService(projectRoot, "generation-1",
                List.of(entry, targetOne, targetTwo, targetThree),
                List.of(
                        link(entry.id(), targetOne.id(), "calls"),
                        link(entry.id(), targetTwo.id(), "calls"),
                        link(entry.id(), targetThree.id(), "calls")));
        RetrievalControls controls = new RetrievalControls(0.25, 2, 32768, 8, 8, 200, true,
                Set.of(), Set.of());

        var result = service.explainFlow(new FlowExplanationQuery(entry.id(), controls, null));

        assertThat(result.steps()).hasSize(2);
        Diagnostic diagnostic = onlyDiagnostic(result.diagnostics(), FlowDiagnosticCodes.RESPONSE_TRUNCATED);
        assertThat(diagnostic.details()).containsEntry("nextOffset", 2);
        assertThat(diagnostic.details()).containsEntry("acceptedCount", 3);
        assertThat(diagnostic.affectedArtifactIds()).containsExactly(entry.id());
        assertThat(result.continuation()).isNotNull();
        assertThat(result.continuation().diagnostics()).containsExactly(FlowDiagnosticCodes.RESPONSE_TRUNCATED);
    }

    @Test
    void confidenceFilteringDiagnosticReportsThresholdAndOmittedCount() {
        var entry = artifact("artifact:Entry", "artifact", "Entry", "Entry", "role.entry");
        var kept = artifact("artifact:Kept", "artifact", "Kept", "Kept", "role.service");
        var lowOne = artifact("artifact:LowOne", "artifact", "LowOne", "LowOne", "role.service");
        var lowTwo = artifact("artifact:LowTwo", "artifact", "LowTwo", "LowTwo", "role.service");
        var service = indexedService(projectRoot, "generation-1",
                List.of(entry, kept, lowOne, lowTwo),
                List.of(
                        link(entry.id(), kept.id(), "calls"),
                        link(entry.id(), lowOne.id(), "calls", io.effective.retrieval.core.api.model.Confidence.HEURISTIC),
                        link(entry.id(), lowTwo.id(), "reads", io.effective.retrieval.core.api.model.Confidence.HEURISTIC)));
        RetrievalControls controls = new RetrievalControls(0.75, 10, 32768, 8, 8, 200, true,
                Set.of(), Set.of());

        var result = service.explainFlow(new FlowExplanationQuery(entry.id(), controls, null));

        assertThat(result.steps()).extracting(step -> step.artifactId()).containsExactly(kept.id());
        Diagnostic diagnostic = onlyDiagnostic(result.diagnostics(), FlowDiagnosticCodes.CONFIDENCE_FILTERED);
        assertThat(diagnostic.details()).containsEntry("threshold", 0.75);
        assertThat(diagnostic.details()).containsEntry("omittedCount", 2);
        assertThat(diagnostic.affectedArtifactIds()).containsExactly(entry.id());
    }

    private Diagnostic onlyDiagnostic(List<Diagnostic> diagnostics, String code) {
        return diagnostics.stream()
                .filter(diagnostic -> diagnostic.code().equals(code))
                .reduce((first, second) -> {
                    throw new AssertionError("Expected one diagnostic with code " + code);
                })
                .orElseThrow(() -> new AssertionError("Missing diagnostic with code " + code));
    }
}
