package io.effective.retrieval.cli;

import io.effective.retrieval.cli.commands.ValidateRefactoringCommand;
import io.effective.retrieval.core.runtime.validate.Finding;
import io.effective.retrieval.core.runtime.validate.Severity;
import io.effective.retrieval.core.runtime.validate.ValidationResult;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** Feature 151 T039 — the {@code validate-refactoring} CLI render of ok / error results. */
class ValidateRefactoringCommandTest {

    private final ValidateRefactoringCommand command = new ValidateRefactoringCommand();

    @Test
    void usageLineMentionsTheCommandAndChangeTypeFlag() {
        String usage = ValidateRefactoringCommand.usageLine();
        assertThat(usage).contains("validate-refactoring <artifact-id>")
                .contains("--change-type")
                .contains("SAFE is never silent");
    }

    @Test
    void rendersSubjectOverallFindingsAndAdvisoryUncheckedDomains() {
        Finding finding = new Finding("spring.injection", Severity.BREAKING, "EXACT", "spring.bean:dep",
                "spring.bean", "injects", List.of("configured_as:spring.bean:svc"),
                new Finding.Evidence("ctx.xml", 12, 12), "note", "update the ref=");
        ValidationResult result = new ValidationResult(ValidationResult.STATUS_OK, null,
                new ValidationResult.Subject("spring.bean:svc", "svc", "svc", "spring.bean", null, "ctx.xml",
                        1, 1, "EXACT"),
                "delete", Severity.BREAKING, List.of(finding), false, 0, null,
                Map.of("spring.injection", 1), Map.of("BREAKING", 1), List.of("reflection"), List.of(), null,
                "g", "g");

        String rendered = command.render(result);
        assertThat(rendered).contains("validate-refactoring for spring.bean:svc [delete]")
                .contains("overall: BREAKING")
                .contains("[BREAKING] spring.injection  spring.bean:dep")
                .contains("via=[configured_as:spring.bean:svc]")
                .contains("evidence: ctx.xml:12")
                .contains("remediation: update the ref=")
                .contains("uncheckedDomains (advisory")
                .contains("reflection");
    }

    @Test
    void rendersErrorEnvelopeWithRecoveryHint() {
        ValidationResult error = new ValidationResult(ValidationResult.STATUS_UNSUPPORTED_KIND,
                ValidationResult.UNSUPPORTED_KIND_HINT, null, null, null, List.of(), false, 0, null,
                Map.of(), Map.of(), List.of(), List.of(), null, null, null);
        String rendered = command.render(error);
        assertThat(rendered).contains("validation.unsupported_subject_kind")
                .contains(ValidationResult.UNSUPPORTED_KIND_HINT);
    }

    @Test
    void rendersTruncationSuffixAndFollowupHandle() {
        ValidationResult result = new ValidationResult(ValidationResult.STATUS_OK, null,
                new ValidationResult.Subject("java.method:org.x.M#m()", "m", "m", "java.method", null, "M.java",
                        1, 1, "EXACT"),
                "signature-change", Severity.REVIEW, List.of(), true, 383,
                "java.caller@after=java.method:org.x.Z#z()", Map.of(), Map.of(), List.of(), List.of(), null,
                "g", "g");
        String rendered = command.render(result);
        assertThat(rendered).contains("[truncated, 383 omitted]")
                .contains("diagnostic locator (not resumable): java.caller@after=java.method:org.x.Z#z()");
    }
}
