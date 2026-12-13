package io.effective.retrieval.cli;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.cli.commands.SourceSearchCommand;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.SourceDiagnosticCodes;
import io.effective.retrieval.core.runtime.source.SourceSearchRequest;
import io.effective.retrieval.core.runtime.source.SourceSearchResult;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Feature 397 contracts C13 and C14 — the human rendering carries the whole diagnostic.
 *
 * <p>Goldens, deliberately: `SourceSearchCommand.render` dropped {@code recommendedAction} for every
 * {@code source.*} diagnostic, so this change is visible for three pre-existing codes as well as for
 * this feature's hint. Pinning the rendered text is how that consequence is owned rather than
 * discovered by a user.
 */
class SourceSearchFrontDoorRenderTest {

    private static final SourceSearchCommand COMMAND =
            new SourceSearchCommand(new SourceSearchRequest("PatientService"));

    private static SourceSearchResult resultWith(Diagnostic diagnostic) {
        return new SourceSearchResult(List.of(), 0, 0, false, List.of(), List.of(diagnostic));
    }

    private static Diagnostic diagnostic(String code, DiagnosticSeverity severity, String message,
            String action) {
        return new Diagnostic(code, severity, message, List.of(), null, List.of(), action,
                "source-search", SourceDiagnosticCodes.PRODUCER, Map.of());
    }

    @Test
    @DisplayName("C13: the hint renders its code, its message and its action line")
    void rendersTheFrontDoorHintInFull() {
        String rendered = COMMAND.render(resultWith(diagnostic(
                SourceDiagnosticCodes.IDENTIFIER_SHAPED_QUERY, DiagnosticSeverity.INFO,
                "The query is a code-shaped name.", "Call resolve_symbol with this query as name.")));

        assertThat(rendered).contains(
                "  [INFO] source.identifier_shaped_query: The query is a code-shaped name.\n"
                        + "      -> Call resolve_symbol with this query as name.\n");
    }

    @Test
    @DisplayName("C14: source.empty_query's own action line becomes visible for the first time")
    void rendersTheActionOfAPreExistingDiagnostic() {
        String rendered = COMMAND.render(resultWith(diagnostic(
                SourceDiagnosticCodes.EMPTY_QUERY, DiagnosticSeverity.WARN,
                "Source-content search requires a non-empty query.",
                "Provide a non-empty literal substring to search for.")));

        assertThat(rendered).contains(
                "  [WARN] source.empty_query: Source-content search requires a non-empty query.\n"
                        + "      -> Provide a non-empty literal substring to search for.\n");
    }

    @Test
    @DisplayName("C14: scope_empty and excluded_by_rule gain their remediation too")
    void rendersTheActionOfTheNarrowingDiagnostics() {
        String scopeEmpty = COMMAND.render(resultWith(diagnostic(
                SourceDiagnosticCodes.SCOPE_EMPTY, DiagnosticSeverity.INFO,
                "The narrowing matched no files.", "Widen or drop the narrowing.")));
        String excluded = COMMAND.render(resultWith(diagnostic(
                SourceDiagnosticCodes.EXCLUDED_BY_RULE, DiagnosticSeverity.WARN,
                "A selection rule rejected the target.", "Adjust the profile exclude glob.")));

        assertThat(scopeEmpty).contains("      -> Widen or drop the narrowing.\n");
        assertThat(excluded).contains("      -> Adjust the profile exclude glob.\n");
    }

    @Test
    @DisplayName("a diagnostic with no action renders exactly as it did before")
    void rendersNoExtraLineWhenThereIsNoAction() {
        String rendered = COMMAND.render(resultWith(diagnostic(
                SourceDiagnosticCodes.SCOPE_EMPTY, DiagnosticSeverity.INFO, "No action here.", null)));

        assertThat(rendered).contains("  [INFO] source.scope_empty: No action here.\n");
        assertThat(rendered).doesNotContain("      -> ");
    }
}
