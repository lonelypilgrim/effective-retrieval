package io.effective.retrieval.core.api.plugin;

import io.effective.retrieval.core.api.model.DiagnosticSummary;
import io.effective.retrieval.core.api.model.LinkExtractionScope;
import io.effective.retrieval.core.api.model.ProjectProfile;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class ExtractionContextDiagnosticSummaryTest {
    @Test
    void recordsDiagnosticSummariesWithoutMutatingDiagnostics() {
        ExtractionContext context = new ExtractionContext(profile(), query -> null);
        DiagnosticSummary summary = new DiagnosticSummary("java.call_resolution_fallback", 10, 90, 100);

        context.summarize(summary);

        assertThat(context.diagnostics()).isEmpty();
        assertThat(context.diagnosticSummaries()).containsExactly(summary);
    }

    @Test
    void returnsDefensiveCopiesOfDiagnosticSummaries() {
        ExtractionContext context = new ExtractionContext(profile(), query -> null);
        DiagnosticSummary summary = new DiagnosticSummary("java.call_resolution_fallback", 1, 2, 3);

        context.summarize(summary);

        assertThat(context.diagnosticSummaries()).containsExactly(summary);
        assertThat(context.diagnosticSummaries()).isNotSameAs(context.diagnosticSummaries());
    }

    @Test
    void linkContextInheritsDiagnosticSummaryRecording() {
        LinkContext context = new LinkContext(profile(), query -> null, List.of(), LinkExtractionScope.PROJECT_WIDE);
        DiagnosticSummary first = new DiagnosticSummary("java.call_resolution_fallback", 10, 90, 100);
        DiagnosticSummary second = new DiagnosticSummary("java.ambiguous_call_reference", 2, 0, 2);

        context.summarize(first);
        context.summarize(second);

        assertThat(context.diagnosticSummaries()).containsExactly(first, second);
        assertThat(context.artifacts()).isEmpty();
        assertThat(context.scope()).isEqualTo(LinkExtractionScope.PROJECT_WIDE);
    }

    private ProjectProfile profile() {
        return new ProjectProfile("test", Path.of("."), List.of(), List.of(), Map.of(), List.of(),
                Map.of(), "generation-test");
    }
}
