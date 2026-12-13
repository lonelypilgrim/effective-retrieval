package io.effective.retrieval.core.runtime.service;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.FlowDiagnosticCodes;
import io.effective.retrieval.core.api.model.FlowStep;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static io.effective.retrieval.core.runtime.service.FlowExplanationTestSupport.artifact;
import static io.effective.retrieval.core.runtime.service.FlowExplanationTestSupport.indexedService;
import static io.effective.retrieval.core.runtime.service.FlowExplanationTestSupport.link;
import static org.assertj.core.api.Assertions.assertThat;

class FlowExplanationCycleTest {
    @TempDir
    Path projectRoot;

    @Test
    void diamondsAreNotCyclesButPathLocalAncestorRevisitsAreCycles() {
        var a = artifact("artifact:A", "artifact", "A", "A", "role.entry");
        var b = artifact("artifact:B", "artifact", "B", "B", "role.service");
        var c = artifact("artifact:C", "artifact", "C", "C", "role.service");
        var d = artifact("artifact:D", "artifact", "D", "D", "role.data");
        var service = indexedService(projectRoot, "generation-1", List.of(a, b, c, d),
                List.of(link(a.id(), b.id(), "calls"), link(a.id(), c.id(), "calls"),
                        link(b.id(), d.id(), "calls"), link(c.id(), d.id(), "calls")));

        var result = service.explainFlow(a.id());

        assertThat(result.steps()).extracting(FlowStep::artifactId)
                .containsExactly(b.id(), c.id(), d.id(), d.id());
        assertThat(result.diagnostics()).extracting(Diagnostic::code)
                .doesNotContain(FlowDiagnosticCodes.CYCLE_DETECTED);

        var cyclic = indexedService(projectRoot, "generation-2", List.of(a, b),
                List.of(link(a.id(), b.id(), "calls"), link(b.id(), a.id(), "calls")));
        assertThat(cyclic.explainFlow(a.id()).diagnostics()).extracting(Diagnostic::code)
                .containsExactly(FlowDiagnosticCodes.CYCLE_DETECTED);
    }
}
