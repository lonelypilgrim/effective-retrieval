package io.effective.retrieval.core.api.plugin;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.DiagnosticSummary;
import io.effective.retrieval.core.api.model.ProjectProfile;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class DiagnosticBudgetTest {
    @Test
    void recordsSamplesAndSummarizesOmittedDiagnostics() {
        ExtractionContext context = context();
        context.budgetDiagnostics("synthetic.noisy", 2);

        context.emitBudgeted(diagnostic("synthetic.noisy", "first"));
        context.emitBudgeted(diagnostic("synthetic.noisy", "second"));
        context.emitBudgeted(diagnostic("synthetic.noisy", "third"));
        context.flushDiagnosticBudgets();

        assertThat(context.diagnostics())
                .extracting(diagnostic -> diagnostic.details().get("label"))
                .containsExactly("first", "second");
        assertThat(context.diagnosticSummaries()).containsExactly(
                new DiagnosticSummary("synthetic.noisy", 2, 1, 3));
    }

    @Test
    void theMeasurementSwitchIsOffUnlessTheLiteralTrueIsSet() {
        assertThat(DiagnosticBudget.unbudgetedSwitch(Map.<String, String>of()::get)).isFalse();
        assertThat(DiagnosticBudget.unbudgetedSwitch(
                Map.of(DiagnosticBudget.UNBUDGETED_PROPERTY, "false")::get)).isFalse();
        assertThat(DiagnosticBudget.unbudgetedSwitch(
                Map.of(DiagnosticBudget.UNBUDGETED_PROPERTY, "yes")::get)).isFalse();
        assertThat(DiagnosticBudget.unbudgetedSwitch(
                Map.of(DiagnosticBudget.UNBUDGETED_PROPERTY, "TRUE")::get)).isTrue();
        assertThat(DiagnosticBudget.UNBUDGETED_PROPERTY).isEqualTo("er.diagnostics.unbudgeted");
    }

    @Test
    void unbudgetedEmitsEveryDiagnosticAndOmitsNone() {
        DiagnosticBudget budget = new DiagnosticBudget("synthetic.noisy", 2, true);
        List<Diagnostic> sink = new java.util.ArrayList<>();

        budget.record(diagnostic("synthetic.noisy", "first"), sink::add);
        budget.record(diagnostic("synthetic.noisy", "second"), sink::add);
        budget.record(diagnostic("synthetic.noisy", "third"), sink::add);

        assertThat(sink).extracting(diagnostic -> diagnostic.details().get("label"))
                .containsExactly("first", "second", "third");
        assertThat(budget.summary()).contains(new DiagnosticSummary("synthetic.noisy", 3, 0, 3));
    }

    @Test
    void budgetedSamplesExactlyAsBeforeWhenTheSwitchIsOff() {
        DiagnosticBudget budget = new DiagnosticBudget("synthetic.noisy", 2, false);
        List<Diagnostic> sink = new java.util.ArrayList<>();

        budget.record(diagnostic("synthetic.noisy", "first"), sink::add);
        budget.record(diagnostic("synthetic.noisy", "second"), sink::add);
        budget.record(diagnostic("synthetic.noisy", "third"), sink::add);

        assertThat(sink).extracting(diagnostic -> diagnostic.details().get("label"))
                .containsExactly("first", "second");
        assertThat(budget.summary()).contains(new DiagnosticSummary("synthetic.noisy", 2, 1, 3));
    }

    @Test
    void keepsAllDiagnosticsWhenCountEqualsLimit() {
        ExtractionContext context = context();
        context.budgetDiagnostics("synthetic.exact", 2);

        context.emitBudgeted(diagnostic("synthetic.exact", "first"));
        context.emitBudgeted(diagnostic("synthetic.exact", "second"));
        context.flushDiagnosticBudgets();

        assertThat(context.diagnostics())
                .extracting(diagnostic -> diagnostic.details().get("label"))
                .containsExactly("first", "second");
        assertThat(context.diagnosticSummaries()).containsExactly(
                new DiagnosticSummary("synthetic.exact", 2, 0, 2));
    }

    @Test
    void leavesUnbudgetedDiagnosticsOnNormalEmissionPath() {
        ExtractionContext context = context();

        context.emitBudgeted(diagnostic("synthetic.unbudgeted", "visible"));
        context.flushDiagnosticBudgets();

        assertThat(context.diagnostics())
                .extracting(Diagnostic::code)
                .containsExactly("synthetic.unbudgeted");
        assertThat(context.diagnosticSummaries()).isEmpty();
    }

    @Test
    void repeatedRegistrationDoesNotResetExistingCounts() {
        ExtractionContext context = context();
        context.budgetDiagnostics("synthetic.repeat", 2);
        context.emitBudgeted(diagnostic("synthetic.repeat", "first"));

        context.budgetDiagnostics("synthetic.repeat", 2);
        context.emitBudgeted(diagnostic("synthetic.repeat", "second"));
        context.emitBudgeted(diagnostic("synthetic.repeat", "third"));
        context.flushDiagnosticBudgets();

        assertThat(context.diagnostics())
                .extracting(diagnostic -> diagnostic.details().get("label"))
                .containsExactly("first", "second");
        assertThat(context.diagnosticSummaries()).containsExactly(
                new DiagnosticSummary("synthetic.repeat", 2, 1, 3));
    }

    @Test
    void rejectsInvalidBudgetLimits() {
        ExtractionContext context = context();

        assertThatThrownBy(() -> context.budgetDiagnostics("synthetic.invalid", -1))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("sampleLimit");
    }

    @Test
    void rejectsConflictingBudgetLimitsForSameCode() {
        ExtractionContext context = context();
        context.budgetDiagnostics("synthetic.conflict", 2);

        assertThatThrownBy(() -> context.budgetDiagnostics("synthetic.conflict", 3))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("already exists");
    }

    private static ExtractionContext context() {
        ProjectProfile profile = new ProjectProfile("synthetic", Path.of("."), List.of(), List.of(), Map.of(),
                List.of(), Map.of(), "generation-budget");
        return new ExtractionContext(profile, query -> null);
    }

    private static Diagnostic diagnostic(String code, String label) {
        return new Diagnostic(code, DiagnosticSeverity.WARN, "Synthetic diagnostic " + label,
                List.of("java.class:synthetic.Source"), "src/main/java/synthetic/Source.java", List.of(),
                "Inspect synthetic source.", "generation-budget", "synthetic-producer", Map.of("label", label));
    }
}
