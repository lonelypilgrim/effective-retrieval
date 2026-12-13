package io.effective.retrieval.core.runtime.service;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.FlowDiagnosticCodes;
import io.effective.retrieval.core.api.model.FlowExplanationQuery;
import io.effective.retrieval.core.api.model.FlowStep;
import io.effective.retrieval.core.api.model.RetrievalControls;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static io.effective.retrieval.core.runtime.service.FlowExplanationTestSupport.artifact;
import static io.effective.retrieval.core.runtime.service.FlowExplanationTestSupport.indexedService;
import static io.effective.retrieval.core.runtime.service.FlowExplanationTestSupport.link;
import static org.assertj.core.api.Assertions.assertThat;

class FlowExplanationCursorEdgeTest {
    @TempDir
    Path projectRoot;

    @Test
    void cursorAtTotalReturnsEmptyPageWithoutContinuation() {
        RetrievalControls controls = new RetrievalControls(0.25, 2, 32768, 8, 8, 200, true,
                Set.of(), Set.of());
        RetrievalService service = broadService(4);
        var first = service.explainFlow(new FlowExplanationQuery("artifact:Entry", controls, null));
        var end = service.explainFlow(new FlowExplanationQuery("artifact:Entry", controls,
                cursorAtOffset(first.continuation().cursor(), 4)));

        assertThat(first.steps()).extracting(FlowStep::artifactId)
                .containsExactly("artifact:Target01", "artifact:Target02");
        assertThat(end.steps()).isEmpty();
        assertThat(end.continuation()).isNull();
        assertThat(end.diagnostics()).isEmpty();
    }

    @Test
    void cursorWithNegativeOffsetReturnsFirstPageWithDiagnostic() {
        String cursor = Base64.getEncoder().encodeToString("generation-1|wrong|-1".getBytes(StandardCharsets.UTF_8));
        RetrievalControls controls = new RetrievalControls(0.25, 2, 32768, 8, 8, 200, true,
                Set.of(), Set.of());

        var result = broadService(3).explainFlow(new FlowExplanationQuery("artifact:Entry", controls,
                Set.of(), cursor));

        assertThat(result.steps()).extracting(FlowStep::artifactId)
                .containsExactly("artifact:Target01", "artifact:Target02");
        assertThat(result.diagnostics()).extracting(Diagnostic::code)
                .containsExactly(FlowDiagnosticCodes.INVALID_CURSOR, FlowDiagnosticCodes.RESPONSE_TRUNCATED);
    }

    @Test
    void cursorFromDifferentGenerationReturnsFirstPageWithDiagnostic() {
        RetrievalControls controls = new RetrievalControls(0.25, 2, 32768, 8, 8, 200, true,
                Set.of(), Set.of());
        var oldPage = broadService(3, "generation-old")
                .explainFlow(new FlowExplanationQuery("artifact:Entry", controls, null));

        var result = broadService(3, "generation-new")
                .explainFlow(new FlowExplanationQuery("artifact:Entry", controls, oldPage.continuation().cursor()));

        assertThat(result.steps()).extracting(FlowStep::artifactId)
                .containsExactly("artifact:Target01", "artifact:Target02");
        assertThat(result.diagnostics()).extracting(Diagnostic::code)
                .containsExactly(FlowDiagnosticCodes.INVALID_CURSOR, FlowDiagnosticCodes.RESPONSE_TRUNCATED);
    }

    private RetrievalService broadService(int count) {
        return broadService(count, "generation-1");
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

    private String cursorAtOffset(String cursor, int offset) {
        String decoded = new String(Base64.getDecoder().decode(cursor), StandardCharsets.UTF_8);
        String[] parts = decoded.split("\\|", 3);
        return Base64.getEncoder().encodeToString((parts[0] + "|" + parts[1] + "|" + offset)
                .getBytes(StandardCharsets.UTF_8));
    }
}
