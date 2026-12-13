package io.effective.retrieval.mcp.tools;

import io.effective.retrieval.core.api.model.PluginToolDescriptor;
import io.effective.retrieval.core.runtime.validate.ValidationResult;
import io.effective.retrieval.mcp.McpRetrievalFacade;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Feature 151: the {@code validate_refactoring} MCP tool — a deterministic, no-LLM, evidence-backed pre-flight
 * contract-safety check for a planned rename/delete/signature-change/move of a Java/framework subject.
 * Delegates to the SHARED validate-refactoring service (the same path the CLI {@code validate-refactoring}
 * command uses) and maps the bounded {@link ValidationResult} to the JSON payload declared by
 * {@code validate_refactoring.schema.json}.
 *
 * <p>The description NAMES the unchecked domains (O-D, the 133 over-trust lesson) so an agent does not
 * over-trust a SAFE verdict.
 */
public class ValidateRefactoringTool {
    public static final int MAX_RESPONSE_SIZE = 262_144;

    // Feature 177 (FR-001): slim served description; lossless prose preserved in MANUAL (FR-010/FIX 1).
    private static final String DESCRIPTION =
            "Pre-flight check of contract-breakage findings before you rename, delete, move, or re-signature "
            + "a subject.";

    public static final String MANUAL =
            "Deterministic, no-LLM, evidence-backed PRE-FLIGHT contract-safety check before you rename, delete, "
            + "change the signature of, or move a Java/framework subject (java.class, java.interface, java.enum, "
            + "java.record, java.annotation, java.method, spring.bean, jpa.entity, db.table; java.field is "
            + "unsupported). Given a subject artifact id + a planned "
            + "changeType (rename|delete|signature-change|move) + optional newName/newSignature/newPath, it "
            + "projects already-persisted typed graph links into a BOUNDED list of contract-breakage findings, "
            + "each with a per-finding severity band (SAFE|REVIEW|BREAKING), the underlying link confidence, the "
            + "via hop path, evidence at the contract-declaration (edit) site, and a remediation hint, plus an "
            + "overall rating (overall=SAFE iff zero findings were materialized and the envelope is deliverable). Domains: spring.injection, spring.bean-config, "
            + "web.servlet, spring.endpoint, junit.caller, java.caller, jpa.mapping, liquibase, config.ref, "
            + "mybatis.mapper, struts.action, java.type-reference, collision. Mints NO new facts/links, re-runs NO "
            + "resolver, calls NO LLM, emits NO scores (feature 153 owns scoring). Every domain is bounded "
            + "(per-domain cap + truncated/omittedCount/followupHandle). HONESTY — what is NOT checked (an agent "
            + "must NOT over-trust a SAFE verdict): reflection / Class.forName, spring default-bean-naming "
            + "(spring.default-bean-naming), by-type vs by-name wiring (wiring.by-type-vs-by-name), "
            + "FreeMarker template references and FreeMarker/JSP template property refs (freemarker.template-refs, "
            + "template.property-refs, jsp) — the graph carries no template->class edge, so FreeMarker is "
            + "UNCHECKED in v1, never a finding — java field-references (java.field-references). For java.caller, "
            + "a bytecode-confirmed (compiler-grade EXACT) calls edge is auto-BREAKING (the change definitely "
            + "breaks that exact call site); INFERRED/HEURISTIC calls callers stay REVIEW. "
            + "java.type-reference: for a Java type subject (java.class, java.interface, java.enum, java.record or "
            + "java.annotation) rename, delete or package-changing move, every "
            + "type whose source names the subject (an in-repo type-reference link, one carrying the sites facet, that "
            + "is not import-only, or an "
            + "extends/implements clause) is one finding; an EXACT link is BREAKING, INFERRED/HEURISTIC stays "
            + "REVIEW. A type that names only a nested type is not a finding of the outer type "
            + "(java.type-reference.nested-types), and an index without type-reference links answers from "
            + "supertype clauses alone (java.type-reference.not-present-in-index). "
            + "Returns validation.unsupported_subject_kind for any other kind, "
            + "validation.unsupported_change_type for an unknown changeType / signature-change on a non-method / "
            + "move on a non-type-or-entity, validate_refactoring.not_indexed when nothing is bound/indexed, "
            + "and validate_refactoring.subject_not_found for an unknown subject in a present index. "
            + "Byte packing keeps the largest complete ordered findings prefix under the shared 262144-byte compact "
            + "JSON content limit (excluding the JSON-RPC frame). summary describes delivered findings; missingEvidence "
            + "covers all materialized findings and can include withheld dependents. Expand whole findingsDefaults "
            + "values before reading each finding. delivery separates byteOmittedCount from capOmittedCount. "
            + "If no complete finding or required honesty envelope fits, validate_refactoring.delivery_refused retains "
            + "knownOverall and knownSummary for materialized count-capped findings, plus missingEvidenceCount. "
            + "This is not a successful safety verdict. Optional identities/generations are kept whole when they fit, "
            + "with omissions named. followupHandle is only a count-cap diagnostic locator, possibly naming a withheld "
            + "finding; there is no public continuation consumer. CLI shares this JSON packing decision and cannot "
            + "recover discarded rows. Use get_artifact/traverse to inspect identified artifacts without assuming "
            + "complete recovery or snapshot pinning. In CLI JSON, inspect status: the existing zero exit code alone "
            + "does not establish delivery success. None of these refusal/error paths is ever SAFE.";

    private final McpRetrievalFacade facade;

    public ValidateRefactoringTool() {
        this.facade = null;
    }

    public ValidateRefactoringTool(McpRetrievalFacade facade) {
        this.facade = Objects.requireNonNull(facade, "facade");
    }

    public String name() {
        return "validate_refactoring";
    }

    public PluginToolDescriptor descriptor() {
        return new PluginToolDescriptor("validate_refactoring", DESCRIPTION,
                "mcp/tools/validate_refactoring.schema.json", "mcp/tools/validate_refactoring.schema.json",
                MAX_RESPONSE_SIZE, "FAST", List.of(),
                List.of("validate-refactoring", "mcp-bounded-response"), "SUPPORTED", "");
    }

    public Map<String, Object> handle(Map<String, Object> input) {
        if (facade == null) {
            throw new IllegalStateException("ValidateRefactoringTool requires a retrieval facade");
        }
        Map<String, Object> values = input == null ? Map.of() : input;
        String subjectId = string(values, "artifactId", "");
        String changeType = string(values, "changeType", "");
        String newName = string(values, "newName", null);
        String newSignature = string(values, "newSignature", null);
        String newPath = string(values, "newPath", null);
        boolean includeInferred = bool(values, "includeInferred", true);
        String projectRoot = string(values, "projectRoot", "");
        ValidationResult result = projectRoot.isBlank()
                ? facade.validateRefactoring(subjectId, changeType, newName, newSignature, newPath,
                        includeInferred)
                : facade.validateRefactoring(subjectId, changeType, newName, newSignature, newPath,
                        includeInferred, Path.of(projectRoot));
        return toPayload(result);
    }

    /** Compatibility entry point; core owns the shared measured/served payload. */
    public static Map<String, Object> toPayload(ValidationResult result) {
        return io.effective.retrieval.core.runtime.validate.ValidationPayload.toPayload(result);
    }

    private static String string(Map<String, Object> values, String key, String fallback) {
        Object value = values.get(key);
        if (value == null || String.valueOf(value).isBlank()) {
            return fallback;
        }
        return String.valueOf(value).trim();
    }

    private static boolean bool(Map<String, Object> values, String key, boolean fallback) {
        Object value = values.get(key);
        return value == null ? fallback : Boolean.parseBoolean(String.valueOf(value));
    }
}
