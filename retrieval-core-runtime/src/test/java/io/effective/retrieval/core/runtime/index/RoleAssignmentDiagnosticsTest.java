package io.effective.retrieval.core.runtime.index;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.RoleClassificationDiagnosticCodes;
import java.util.List;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

class RoleAssignmentDiagnosticsTest {
    @Test
    void aggregatesUnknownDiagnosticsWithSortedSamplesCappedAtFive() {
        List<io.effective.retrieval.core.api.model.Artifact> artifacts = IntStream.rangeClosed(1, 6)
                .mapToObj(index -> RoleAssignmentServiceTest.artifact(
                        "java.class:Sample" + index, "java.class", "java-source"))
                .sorted(java.util.Comparator.comparing(io.effective.retrieval.core.api.model.Artifact::id).reversed())
                .toList();

        RoleAssignmentService.Result result = new RoleAssignmentService().assign(RoleAssignmentServiceTest.profile(),
                "gen-1", List.of(RoleAssignmentServiceTest.plugin("java-source")), artifacts, List.of());

        assertThat(result.diagnostics()).hasSize(1);
        Diagnostic diagnostic = result.diagnostics().getFirst();
        assertThat(diagnostic.code()).isEqualTo(RoleClassificationDiagnosticCodes.UNKNOWN);
        assertThat(diagnostic.severity()).isEqualTo(DiagnosticSeverity.INFO);
        assertThat(diagnostic.recommendedAction()).isEqualTo(
                "Inspect whether the producer plugin has an applicable role classifier or the record lacks enough metadata.");
        assertThat(diagnostic.details())
                .containsEntry("producer", "java-source")
                .containsEntry("recordKind", "artifact")
                .containsEntry("category", "java.class")
                .containsEntry("count", 6)
                .containsEntry("sampleIds", List.of(
                        "java.class:Sample1",
                        "java.class:Sample2",
                        "java.class:Sample3",
                        "java.class:Sample4",
                        "java.class:Sample5"));
    }

    @Test
    void exactFiveUnknownRecordsKeepsAllFiveSamples() {
        List<io.effective.retrieval.core.api.model.Artifact> artifacts = IntStream.rangeClosed(1, 5)
                .mapToObj(index -> RoleAssignmentServiceTest.artifact(
                        "java.class:Sample" + index, "java.class", "java-source"))
                .toList();

        Diagnostic diagnostic = new RoleAssignmentService().assign(RoleAssignmentServiceTest.profile(), "gen-1",
                List.of(RoleAssignmentServiceTest.plugin("java-source")), artifacts, List.of())
                .diagnostics().getFirst();

        assertThat(diagnostic.details().get("count")).isEqualTo(5);
        assertThat(diagnostic.details().get("sampleIds")).asList().hasSize(5);
    }

    @Test
    void oneHundredUnknownRecordsStillCapsSampleIdsAtFive() {
        List<io.effective.retrieval.core.api.model.Artifact> artifacts = IntStream.rangeClosed(1, 100)
                .mapToObj(index -> RoleAssignmentServiceTest.artifact(
                        "java.class:Sample" + String.format("%03d", index), "java.class", "java-source"))
                .toList();

        Diagnostic diagnostic = new RoleAssignmentService().assign(RoleAssignmentServiceTest.profile(), "gen-1",
                List.of(RoleAssignmentServiceTest.plugin("java-source")), artifacts, List.of())
                .diagnostics().getFirst();

        assertThat(diagnostic.details().get("count")).isEqualTo(100);
        assertThat(diagnostic.details().get("sampleIds")).asList().hasSize(5);
    }
}
