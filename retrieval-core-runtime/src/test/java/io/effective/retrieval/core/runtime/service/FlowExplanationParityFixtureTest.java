package io.effective.retrieval.core.runtime.service;

import io.effective.retrieval.core.api.model.FlowExplanationQuery;
import io.effective.retrieval.core.api.model.FlowStep;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static io.effective.retrieval.core.runtime.service.FlowExplanationTestSupport.artifact;
import static io.effective.retrieval.core.runtime.service.FlowExplanationTestSupport.indexedService;
import static io.effective.retrieval.core.runtime.service.FlowExplanationTestSupport.link;
import static org.assertj.core.api.Assertions.assertThat;

class FlowExplanationParityFixtureTest {
    @TempDir
    Path projectRoot;

    @Test
    void sharedServiceResultContainsFieldsRequiredByMcpAndCliSurfaces() {
        var entry = artifact("java.class:Entry", "java.class", "Entry", "Entry", "role.entry");
        var target = artifact("java.class:Service", "java.class", "Service", "Service", "role.service");
        RetrievalService service = indexedService(projectRoot, "generation-1", List.of(entry, target),
                List.of(link(entry.id(), target.id(), "calls")));

        var result = service.explainFlow(new FlowExplanationQuery(entry.id()));
        FlowStep step = result.steps().getFirst();

        assertThat(result.entryArtifactId()).isEqualTo(entry.id());
        assertThat(result.generationId()).isEqualTo("generation-1");
        assertThat(result.summary()).isEqualTo("1 flow step(s)");
        assertThat(result.continuation()).isNull();
        assertThat(result.diagnostics()).isEmpty();
        assertThat(List.of(step.order(), step.distance(), step.sourceArtifactId(), step.artifactId(),
                step.artifactKind(), step.displayName(), step.qualifiedName(), step.architecturalRole(),
                step.linkId(), step.linkType(), step.confidence(), step.confidenceWeight(), step.reason(),
                step.producer(), step.generationId(), step.sourceLocation(), step.evidence()))
                .hasSize(17);
    }
}
