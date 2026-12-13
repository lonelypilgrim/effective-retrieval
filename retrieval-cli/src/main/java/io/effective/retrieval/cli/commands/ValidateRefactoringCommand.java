package io.effective.retrieval.cli.commands;

import io.effective.retrieval.core.runtime.validate.Finding;
import io.effective.retrieval.core.runtime.validate.ValidationResult;

/**
 * Feature 151: the {@code validate-refactoring} CLI command — deterministic, no-LLM, evidence-backed
 * pre-flight contract-safety check. Calls the SHARED validate-refactoring service (the same path the MCP
 * {@code validate_refactoring} tool uses), so the two surfaces reflect the same bounded result. Renders the
 * subject + overall + findings (domain/severity/confidence/dependent/via/evidence/remediation) +
 * uncheckedDomains + missingEvidence, or the not-indexed / unsupported-kind / unsupported-change-type message.
 */
public record ValidateRefactoringCommand() {

    /** One-line usage banner. */
    public static String usageLine() {
        return "  validate-refactoring <artifact-id> --change-type <rename|delete|signature-change|move> "
                + "[--new-name <n>] [--new-signature <sig>] [--new-path <p>] [--no-inferred] "
                + "[--project-root <dir>]\n"
                + "      Pre-flight contract-safety check: who/what breaks if you change the subject "
                + "(SAFE/REVIEW/BREAKING per finding + overall). Subjects: java.class, java.interface, "
                + "java.enum, java.record, java.annotation, java.method, spring.bean, jpa.entity, db.table. SAFE is never silent — uncheckedDomains names what is "
                + "NOT analyzable. Delivery can be refused at the shared compact JSON limit; inspect --format json "
                + "status because the exit code alone does not establish delivery success.";
    }

    /** Renders the bounded validation result for the terminal. */
    public String render(ValidationResult result) {
        StringBuilder out = new StringBuilder();
        if (ValidationResult.STATUS_DELIVERY_REFUSED.equals(result.status())) {
            ValidationResult.Delivery delivery = result.delivery();
            out.append("validate-refactoring: ").append(result.status()).append(" (")
                    .append(delivery.reason()).append(")\n");
            if (delivery.knownOverall() != null) out.append("  known risk: ").append(delivery.knownOverall()).append('\n');
            out.append("  materialized: ").append(delivery.materializedFindings())
                    .append("; delivered: ").append(delivery.returnedFindings())
                    .append("; byte omitted: ").append(delivery.byteOmittedCount())
                    .append("; count-cap omitted: ").append(delivery.capOmittedCount()).append('\n');
            out.append("  missing evidence: ").append(delivery.missingEvidenceCount()).append('\n');
            out.append("  uncheckedDomains (advisory): ").append(result.uncheckedDomains()).append('\n');
            return out.append("  ").append(result.recoveryHint()).append('\n').toString();
        }
        if (!ValidationResult.STATUS_OK.equals(result.status())) {
            out.append("validate-refactoring: ").append(result.status())
                    .append(" (").append(result.recoveryHint()).append(")\n");
            return out.toString();
        }

        ValidationResult.Subject subject = result.subject();
        out.append("validate-refactoring for ").append(subject.id())
                .append(" [").append(result.changeType()).append("]:\n");
        out.append("  subject: ").append(subject.qualifiedName())
                .append(" [").append(subject.confidence()).append("] ").append(subject.sourcePath());
        if (subject.lineStart() != null) {
            out.append(':').append(subject.lineStart());
        }
        out.append('\n');
        out.append("  overall: ").append(result.overall()).append('\n');
        if (result.note() != null && !result.note().isBlank()) {
            out.append("  note: ").append(result.note()).append('\n');
        }

        out.append("  findings")
                .append(result.findingsTruncated() ? " [truncated, " + result.omittedCount() + " omitted]" : "")
                .append(" (").append(result.findings().size()).append("):\n");
        for (Finding f : result.findings()) {
            out.append("      [").append(f.severity()).append("] ").append(f.domain())
                    .append("  ").append(f.dependentId())
                    .append("  (").append(f.confidence()).append(", ").append(f.linkType()).append(')');
            if (!f.via().isEmpty()) {
                out.append("  via=").append(f.via());
            }
            out.append('\n');
            if (f.evidence() != null && f.evidence().sourcePath() != null) {
                out.append("          evidence: ").append(f.evidence().sourcePath());
                if (f.evidence().lineStart() != null) {
                    out.append(':').append(f.evidence().lineStart());
                }
                out.append('\n');
            }
            if (f.remediation() != null && !f.remediation().isBlank()) {
                out.append("          remediation: ").append(f.remediation()).append('\n');
            }
        }
        if (result.followupHandle() != null) {
            out.append("      diagnostic locator (not resumable): ").append(result.followupHandle()).append('\n');
        }

        out.append("  uncheckedDomains (advisory — what is NOT checked): ")
                .append(result.uncheckedDomains()).append('\n');
        if (!result.missingEvidence().isEmpty()) {
            out.append("  missingEvidence: ").append(result.missingEvidence()).append('\n');
        }
        return out.toString();
    }
}
