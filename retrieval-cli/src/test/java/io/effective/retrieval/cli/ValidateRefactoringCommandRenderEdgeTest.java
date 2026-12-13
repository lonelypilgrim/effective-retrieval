package io.effective.retrieval.cli;

import io.effective.retrieval.cli.commands.ValidateRefactoringCommand;
import io.effective.retrieval.core.runtime.validate.Finding;
import io.effective.retrieval.core.runtime.validate.Severity;
import io.effective.retrieval.core.runtime.validate.ValidationResult;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 151 — {@code validate-refactoring} CLI render edge cases: a zero-finding SAFE result still prints
 * the advisory uncheckedDomains; a same-FQN move prints the note; a finding's missingEvidence is rendered;
 * each of the three error statuses prints its recovery hint.
 */
class ValidateRefactoringCommandRenderEdgeTest {

    private final ValidateRefactoringCommand command = new ValidateRefactoringCommand();

    @Test
    void zeroFindingSafeResultPrintsOverallSafeAndAdvisoryUncheckedDomains() {
        ValidationResult result = ok(Severity.SAFE, List.of(), null, List.of("reflection",
                "mybatis.mapper.not-present-in-index"), List.of());
        String rendered = command.render(result);
        assertThat(rendered).contains("overall: SAFE")
                .contains("uncheckedDomains (advisory")
                .contains("reflection")
                .doesNotContain("[BREAKING]");
    }

    @Test
    void sameFqnMoveNotePrintsAfterOverall() {
        ValidationResult result = ok(Severity.SAFE, List.of(),
                "same-FQN move breaks nothing the graph tracks (links are by id/FQN, not path).",
                List.of("reflection"), List.of());
        assertThat(command.render(result)).contains("note: same-FQN move breaks nothing");
    }

    @Test
    void missingEvidenceIsRendered() {
        Finding finding = new Finding("java.caller", Severity.REVIEW, "INFERRED", "java.method:org.x.A#a()",
                "java.method", "calls", List.of(), null, "n", "r");
        ValidationResult result = ok(Severity.REVIEW, List.of(finding), null, List.of("reflection"),
                List.of("java.method:org.x.A#a()"));
        String rendered = command.render(result);
        assertThat(rendered).contains("missingEvidence: [java.method:org.x.A#a()]");
    }

    @Test
    void eachErrorStatusPrintsItsRecoveryHint() {
        for (String[] pair : List.of(
                new String[] {ValidationResult.STATUS_UNSUPPORTED_KIND, ValidationResult.UNSUPPORTED_KIND_HINT},
                new String[] {ValidationResult.STATUS_UNSUPPORTED_CHANGE_TYPE,
                        ValidationResult.UNSUPPORTED_CHANGE_TYPE_HINT},
                new String[] {ValidationResult.STATUS_NOT_INDEXED, ValidationResult.NOT_INDEXED_HINT})) {
            ValidationResult error = new ValidationResult(pair[0], pair[1], null, null, null, List.of(), false,
                    0, null, Map.of(), Map.of(), List.of(), List.of(), null, null, null);
            String rendered = command.render(error);
            assertThat(rendered).contains(pair[0]).contains(pair[1]);
        }
    }

    @Test
    void deliveryRefusalKeepsPositiveRiskAndLiteralCountsBeforeGenericErrorRendering() {
        for (Severity known : List.of(Severity.BREAKING, Severity.REVIEW)) {
            var delivery = new ValidationResult.Delivery("first_finding_too_large", 2, 0, 2, 7, known,
                    Map.of("java.caller", 2), Map.of(known.name(), 2), 1, List.of("subject"));
            ValidationResult result = refusal(delivery);
            String rendered = command.render(result);
            assertThat(rendered).contains("validate_refactoring.delivery_refused (first_finding_too_large)")
                    .contains("known risk: " + known)
                    .contains("materialized: 2; delivered: 0; byte omitted: 2; count-cap omitted: 7")
                    .contains("missing evidence: 1")
                    .contains("uncheckedDomains (advisory): [reflection]")
                    .contains("Use supported inspection; shared limit applies.")
                    .doesNotContain("SAFE", "overall:", "followup:", "null");
        }
    }

    @Test
    void zeroMaterializedEnvelopeRefusalDoesNotInventAPositiveOrSafeVerdict() {
        var delivery = new ValidationResult.Delivery("envelope_too_large", 0, 0, 0, 0, null,
                Map.of(), Map.of("SAFE", 0, "REVIEW", 0, "BREAKING", 0), 0, List.of("subject"));
        String rendered = command.render(refusal(delivery));
        assertThat(rendered).contains("validate_refactoring.delivery_refused (envelope_too_large)")
                .contains("materialized: 0; delivered: 0; byte omitted: 0; count-cap omitted: 0")
                .contains("missing evidence: 0")
                .doesNotContain("known risk:", "SAFE", "BREAKING", "overall:", "null");
    }

    private static ValidationResult refusal(ValidationResult.Delivery delivery) {
        return new ValidationResult(ValidationResult.STATUS_DELIVERY_REFUSED,
                "Use supported inspection; shared limit applies.", null, "delete", null, List.of(), true,
                delivery.byteOmittedCount() + delivery.capOmittedCount(), null, Map.of(), Map.of(),
                List.of("reflection"), List.of(), null, null, null, delivery);
    }

    private static ValidationResult ok(Severity overall, List<Finding> findings, String note,
                                       List<String> unchecked, List<String> missing) {
        return new ValidationResult(ValidationResult.STATUS_OK, null,
                new ValidationResult.Subject("java.class:org.x.Svc", "Svc", "org.x.Svc", "java.class", null,
                        "Svc.java", 1, 1, "EXACT"),
                "move", overall, findings, false, 0, null, Map.of(), Map.of(), unchecked, missing, note,
                "g", "g");
    }
}
