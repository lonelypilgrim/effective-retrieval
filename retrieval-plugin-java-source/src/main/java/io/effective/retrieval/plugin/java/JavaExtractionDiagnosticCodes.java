package io.effective.retrieval.plugin.java;

import io.effective.retrieval.core.api.model.IoDiagnosticCodes;
import io.effective.retrieval.core.api.model.ProfileDiagnosticCodes;

public final class JavaExtractionDiagnosticCodes {
    public static final String SOURCE_ROOT_FALLBACK = ProfileDiagnosticCodes.SOURCE_ROOT_FALLBACK;
    public static final String SOURCE_ROOT_MISSING = ProfileDiagnosticCodes.SOURCE_ROOT_MISSING;
    public static final String PARSE_FAILURE = IoDiagnosticCodes.PARSE_FAILURE;
    public static final String READ_FAILURE = IoDiagnosticCodes.READ_FAILURE;
    public static final String TRAVERSAL_FAILURE = "java.traversal_failure";
    public static final String REDUCED_EVIDENCE_PRECISION = "java.reduced_evidence_precision";
    public static final String UNSUPPORTED_CONSTRUCT = "java.unsupported_construct";
    public static final String UNRESOLVED_PROJECT_REFERENCE = "java.unresolved_project_reference";
    public static final String AMBIGUOUS_CALL_REFERENCE = "java.ambiguous_call_reference";
    public static final String CALL_RESOLUTION_FALLBACK = "java.call_resolution_fallback";
    public static final String CALL_EVIDENCE_REDUCED_PRECISION = "java.call_evidence_reduced_precision";
    // Feature 084: honesty diagnostics for the formerly-silent receiver drop.
    public static final String CALL_RECEIVER_UNRESOLVED = "java.call_receiver_unresolved";
    public static final String EXTERNAL_DEPENDENCY_TARGET = "java.external_dependency_target";
    // Feature 089: malformed pluginSettings.java-source value (opt-in symbol-solver lane).
    public static final String MALFORMED_SETTINGS = "java-source.malformed_settings";
    // Feature 242: ASM-confirmed call-edge precision (Phase 1).
    /** INFO: a call edge was retargeted/confidence-upgraded from bytecode ground truth (FR-012). */
    public static final String CALL_RETARGETED = "java.parse.call.retargeted";
    /** INFO: bytecode resolved a call target with no matching project artifact; heuristic edge kept (FR-018). */
    public static final String CALL_UNMAPPED_TARGET = "java.parse.call.unmapped-target";
    /** INFO: a fresh-bytecode call has no corresponding graph edge (recall signal, FR-013); no edge minted. */
    public static final String CALL_MISSING_FROM_GRAPH = "java.parse.call.missing-from-graph";
    // Feature 243: ASM-minted recall call edges (Phase 2, increment 1).
    /** INFO: a project-local calls edge was MINTED from bytecode ground truth at a dropped call site (FR-010). */
    public static final String CALL_MINTED = "java.parse.call.minted";
    // Feature 244: ASM broad call-enumeration minting (Phase 2b).
    /** INFO: a project-local calls edge was MINTED via broad per-caller bytecode enumeration (FR-011); separable
     * from the 243 single-site {@link #CALL_MINTED} so drift attributes the broad-lane recall gain. */
    public static final String CALL_MINTED_BROAD = "java.parse.call.minted-broad";
    // Feature 245: ASM method-reference call minting (Phase 3a).
    /** INFO: a project-local calls edge was MINTED from a method reference (invokedynamic LambdaMetafactory
     * implMethod), AST-anchored to its {@code MethodReferenceExpr} node (FR-013); separable from the 243
     * {@link #CALL_MINTED} and 244 {@link #CALL_MINTED_BROAD} so drift attributes the method-ref recall gain. */
    public static final String CALL_MINTED_METHODREF = "java.parse.call.minted-methodref";
    // Feature 246: ASM lambda-body call minting (Phase 3b).
    /** INFO: a project-local calls edge was MINTED for a call made INSIDE a lambda body, attributed to the
     * lexically-enclosing real method and AST-anchored to the {@code MethodCallExpr} node inside the lambda
     * (FR-011); separable from 243 {@link #CALL_MINTED}, 244 {@link #CALL_MINTED_BROAD}, and 245
     * {@link #CALL_MINTED_METHODREF} so drift attributes the lambda-body recall gain. */
    public static final String CALL_MINTED_LAMBDA = "java.parse.call.minted-lambda";

    private JavaExtractionDiagnosticCodes() {
    }
}
