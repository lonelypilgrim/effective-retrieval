package io.effective.retrieval.core.api.plugin;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.DiagnosticSummary;
import io.effective.retrieval.core.api.model.ProjectProfile;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 533 (T015, research D6, FR-018): the skip tap sees every emission once, before the budget samples it,
 * and changes nothing the context reports.
 */
class ExtractionContextSkipObserverTest {

    private static final int LIMIT = 3;
    private static final int EMITTED = 50;

    @Test
    void aBudgetedCodeEmittedPastItsSampleLimitReachesTheObserverEveryTime() {
        ExtractionContext context = context();
        List<Diagnostic> seen = new ArrayList<>();
        context.setSkipObserver(seen::add);
        context.budgetDiagnostics("x.parse_failure", LIMIT);

        for (int i = 0; i < EMITTED; i++) {
            context.emitBudgeted(diagnostic("x.parse_failure", "f" + i));
        }
        context.flushDiagnosticBudgets();

        assertThat(seen).hasSize(EMITTED);
        assertThat(seen).extracting(d -> d.details().get("label"))
                .containsExactlyElementsOf(java.util.stream.IntStream.range(0, EMITTED).mapToObj(i -> "f" + i)
                        .toList());
        assertThat(context.diagnostics()).hasSize(LIMIT);
        assertThat(context.diagnosticSummaries())
                .containsExactly(new DiagnosticSummary("x.parse_failure", LIMIT, EMITTED - LIMIT, EMITTED));
    }

    @Test
    void anUnbudgetedEmissionThroughEitherEntryReachesTheObserverExactlyOnce() {
        ExtractionContext context = context();
        List<Diagnostic> seen = new ArrayList<>();
        context.setSkipObserver(seen::add);

        Diagnostic direct = diagnostic("a.read_failure", "direct");
        Diagnostic viaBudgetEntry = diagnostic("b.read_failure", "no budget declared");
        context.emit(direct);
        context.emitBudgeted(viaBudgetEntry);

        assertThat(seen).containsExactly(direct, viaBudgetEntry);
        assertThat(context.diagnostics()).containsExactly(direct, viaBudgetEntry);
    }

    @Test
    void theReportedDiagnosticsAndSummariesAreIdenticalWithAndWithoutAnObserver() {
        ExtractionContext observed = context();
        observed.setSkipObserver(d -> { });
        ExtractionContext plain = context();
        for (ExtractionContext context : List.of(observed, plain)) {
            context.budgetDiagnostics("x.file_too_large", 2);
            for (int i = 0; i < 7; i++) {
                context.emitBudgeted(diagnostic("x.file_too_large", "big" + i));
                context.emit(diagnostic("y.warning", "w" + i));
            }
            context.flushDiagnosticBudgets();
        }

        assertThat(observed.diagnostics()).isEqualTo(plain.diagnostics());
        assertThat(observed.diagnosticSummaries()).isEqualTo(plain.diagnosticSummaries());
    }

    @Test
    void noObserverIsHeadBehaviourAndClearingItStopsObservation() {
        ExtractionContext context = context();
        context.emit(diagnostic("a.parse_failure", "unobserved"));
        assertThat(context.diagnostics()).hasSize(1);

        List<Diagnostic> seen = new ArrayList<>();
        context.setSkipObserver(seen::add);
        context.emit(diagnostic("a.parse_failure", "observed"));
        context.setSkipObserver(null);
        context.emit(diagnostic("a.parse_failure", "after clearing"));

        assertThat(seen).extracting(d -> d.details().get("label")).containsExactly("observed");
        assertThat(context.diagnostics()).hasSize(3);
    }

    @Test
    void aLinkContextInheritsTheTap() {
        LinkContext link = new LinkContext(context().projectProfile(), query -> null, List.of(),
                io.effective.retrieval.core.api.model.LinkExtractionScope.PROJECT_WIDE);
        List<Diagnostic> seen = new ArrayList<>();
        link.setSkipObserver(seen::add);
        link.emit(diagnostic("link.parse_failure", "l"));
        assertThat(seen).hasSize(1);
    }

    private static ExtractionContext context() {
        ProjectProfile profile = new ProjectProfile("synthetic", Path.of("."), List.of(), List.of(), Map.of(),
                List.of(), Map.of(), "generation-533");
        return new ExtractionContext(profile, query -> null);
    }

    private static Diagnostic diagnostic(String code, String label) {
        return new Diagnostic(code, DiagnosticSeverity.WARN, "Synthetic " + label, List.of(),
                "src/" + label + ".java", List.of(), "Inspect.", "generation-533", "synthetic", Map.of("label", label));
    }
}
