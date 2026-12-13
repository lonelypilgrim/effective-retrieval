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

class FlowExplanationPruningEdgeTest {
    @TempDir
    Path projectRoot;

    @Test
    void allowedLinkTypesPruneTraversalWithoutConsumingResultSlots() {
        var entry = artifact("artifact:Entry", "artifact", "Entry", "Entry", "role.entry");
        var service = artifact("java.class:Service", "java.class", "Service", "Service", "role.service");
        var table = artifact("db.table:ORDERS", "db.table", "ORDERS", "ORDERS", "role.data");
        RetrievalService retrieval = indexedService(projectRoot, "generation-1", List.of(entry, service, table),
                List.of(link(entry.id(), service.id(), "calls"), link(entry.id(), table.id(), "writes"),
                        link(service.id(), table.id(), "reads")));
        RetrievalControls controls = new RetrievalControls(0.25, 10, 32768, 8, 8, 200, true,
                Set.of("writes"), Set.of());

        var result = retrieval.explainFlow(new FlowExplanationQuery(entry.id(), controls, null));

        assertThat(result.steps()).extracting(FlowStep::artifactId).containsExactly(table.id());
        assertThat(result.steps()).extracting(FlowStep::linkType).containsExactly("writes");
        assertThat(result.diagnostics()).isEmpty();
    }

    @Test
    void allowedArtifactKindsPruneTargetsAndTheirDownstreamBranches() {
        var entry = artifact("artifact:Entry", "artifact", "Entry", "Entry", "role.entry");
        var service = artifact("java.class:Service", "java.class", "Service", "Service", "role.service");
        var table = artifact("db.table:ORDERS", "db.table", "ORDERS", "ORDERS", "role.data");
        RetrievalService retrieval = indexedService(projectRoot, "generation-1", List.of(entry, service, table),
                List.of(link(entry.id(), service.id(), "calls"), link(service.id(), table.id(), "reads")));

        var result = retrieval.explainFlow(new FlowExplanationQuery(entry.id(), RetrievalControls.defaults(),
                Set.of("db.table"), null));

        assertThat(result.steps()).isEmpty();
        assertThat(result.diagnostics()).extracting(Diagnostic::code)
                .containsExactly(FlowDiagnosticCodes.NO_DOWNSTREAM_FLOW);
    }

    @Test
    void maxDepthPreventsExpansionBeyondRequestedDistance() {
        var entry = artifact("artifact:Entry", "artifact", "Entry", "Entry", "role.entry");
        var service = artifact("java.class:Service", "java.class", "Service", "Service", "role.service");
        var table = artifact("db.table:ORDERS", "db.table", "ORDERS", "ORDERS", "role.data");
        RetrievalService retrieval = indexedService(projectRoot, "generation-1", List.of(entry, service, table),
                List.of(link(entry.id(), service.id(), "calls"), link(service.id(), table.id(), "reads")));
        RetrievalControls controls = new RetrievalControls(0.25, 10, 32768, 8, 1, 200, true,
                Set.of(), Set.of());

        var result = retrieval.explainFlow(new FlowExplanationQuery(entry.id(), controls, null));

        assertThat(result.steps()).extracting(FlowStep::artifactId).containsExactly(service.id());
        assertThat(result.steps()).extracting(FlowStep::distance).containsExactly(1);
        assertThat(result.steps()).extracting(FlowStep::artifactId).doesNotContain(table.id());
    }

    @Test
    void confidenceAtThresholdIsAcceptedButBelowThresholdIsPruned() {
        var entry = artifact("artifact:Entry", "artifact", "Entry", "Entry", "role.entry");
        var inferred = artifact("artifact:Inferred", "artifact", "Inferred", "Inferred", "role.service");
        var heuristic = artifact("artifact:Heuristic", "artifact", "Heuristic", "Heuristic", "role.service");
        RetrievalService retrieval = indexedService(projectRoot, "generation-1", List.of(entry, inferred, heuristic),
                List.of(link(entry.id(), inferred.id(), "calls", Confidence.INFERRED),
                        link(entry.id(), heuristic.id(), "calls", Confidence.HEURISTIC)));
        RetrievalControls controls = new RetrievalControls(0.85, 10, 32768, 8, 8, 200, true,
                Set.of(), Set.of());

        var result = retrieval.explainFlow(new FlowExplanationQuery(entry.id(), controls, null));

        assertThat(result.steps()).extracting(FlowStep::artifactId).containsExactly(inferred.id());
        assertThat(result.steps()).extracting(FlowStep::confidence).containsExactly(Confidence.INFERRED);
        assertThat(result.diagnostics()).extracting(Diagnostic::code)
                .containsExactly(FlowDiagnosticCodes.CONFIDENCE_FILTERED);
    }
}
