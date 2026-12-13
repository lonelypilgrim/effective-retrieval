package io.effective.retrieval.core.runtime.service;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.FlowDiagnosticCodes;
import io.effective.retrieval.core.api.model.FlowExplanationQuery;
import io.effective.retrieval.core.api.model.FlowStep;
import io.effective.retrieval.core.api.model.RetrievalControls;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static io.effective.retrieval.core.runtime.service.FlowExplanationTestSupport.artifact;
import static io.effective.retrieval.core.runtime.service.FlowExplanationTestSupport.indexedService;
import static io.effective.retrieval.core.runtime.service.FlowExplanationTestSupport.link;
import static org.assertj.core.api.Assertions.assertThat;

class FlowExplanationCursorTest {
    @TempDir
    Path projectRoot;

    @Test
    void cursorResumesAcceptedStepsAndRejectsControlMismatch() {
        RetrievalService service = broadService(4, "generation-1");
        RetrievalControls controls = new RetrievalControls(0.25, 2, 32768, 8, 8, 200, true,
                Set.of(), Set.of());

        var first = service.explainFlow(new FlowExplanationQuery("artifact:Entry", controls, null));
        var second = service.explainFlow(new FlowExplanationQuery("artifact:Entry", controls,
                first.continuation().cursor()));
        RetrievalControls changed = new RetrievalControls(0.25, 3, 32768, 8, 8, 200, true,
                Set.of(), Set.of());
        var mismatch = service.explainFlow(new FlowExplanationQuery("artifact:Entry", changed,
                first.continuation().cursor()));

        assertThat(first.steps()).extracting(FlowStep::artifactId)
                .containsExactly("artifact:Target01", "artifact:Target02");
        assertThat(second.steps()).extracting(FlowStep::artifactId)
                .containsExactly("artifact:Target03", "artifact:Target04");
        assertThat(mismatch.steps()).extracting(FlowStep::artifactId)
                .containsExactly("artifact:Target01", "artifact:Target02", "artifact:Target03");
        assertThat(mismatch.diagnostics()).extracting(Diagnostic::code)
                .containsExactly(FlowDiagnosticCodes.INVALID_CURSOR, FlowDiagnosticCodes.RESPONSE_TRUNCATED);
    }

    @Test
    void malformedCursorReturnsFirstPageWithDiagnostic() {
        RetrievalControls controls = new RetrievalControls(0.25, 2, 32768, 8, 8, 200, true,
                Set.of(), Set.of());

        var result = broadService(3, "generation-1")
                .explainFlow(new FlowExplanationQuery("artifact:Entry", controls, Set.of(), "not-base64"));

        assertThat(result.steps()).extracting(FlowStep::artifactId)
                .containsExactly("artifact:Target01", "artifact:Target02");
        assertThat(result.diagnostics()).extracting(Diagnostic::code)
                .containsExactly(FlowDiagnosticCodes.INVALID_CURSOR, FlowDiagnosticCodes.RESPONSE_TRUNCATED);
    }

    private RetrievalService broadService(int count, String generation) {
        var entry = artifact("artifact:Entry", "artifact", "Entry", "Entry", "role.entry");
        List<io.effective.retrieval.core.api.model.Artifact> artifacts = new ArrayList<>(List.of(entry));
        List<io.effective.retrieval.core.api.model.Link> links = new ArrayList<>();
        for (int index = 1; index <= count; index++) {
            String suffix = "%02d".formatted(index);
            var target = artifact("artifact:Target" + suffix, "artifact", "Target" + suffix,
                    "Target" + suffix, "role.service");
            artifacts.add(target);
            links.add(link(entry.id(), target.id(), "calls"));
        }
        return indexedService(projectRoot, generation, artifacts, links);
    }
}
