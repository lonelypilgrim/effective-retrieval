package io.effective.retrieval.plugin.java;

import com.github.javaparser.Position;
import com.github.javaparser.ast.Node;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.EvidencePrecision;
import io.effective.retrieval.core.api.model.Link;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;

final class JavaCallEvidenceFactory {
    static final String PRODUCER = "java-source";
    static final String LINK_TYPE = "calls";

    // Feature 343 (FR-001): the two plugin-owned facet keys. The literals live HERE, beside the fields.put
    // block that mints them, and are deliberately NOT hoisted into a shared core-api constants type: core's
    // default implementations must stay unaware of plugin-specific schema fields
    // (.specify/memory/constitution.md:174-177). The runtime already duplicates the sibling literal the same
    // way (UncertaintyReadModel.STRATEGY_DECLARING_CLASS_FALLBACK / RiskFactProvider). Duplicated LITERAL,
    // single RULE, pinned by the cross-module agreement suite.
    static final String FIELD_INVOCATION_FORM = "invocationForm";
    static final String FIELD_TARGET_RESOLUTION = "targetResolution";

    /** {@code invocationForm} for every AST node that is not a {@code MethodReferenceExpr}. */
    static final String FORM_DIRECT = "direct";
    /** {@code invocationForm} for the feature-245 {@code MethodReferenceExpr} mint — the only lane. */
    static final String FORM_METHOD_REF = "method-ref";
    /** {@code targetResolution} for {@code State.EXACT_MEMBER}. */
    static final String RESOLUTION_MUST = "must";
    /** {@code targetResolution} for {@code State.CLASS_FALLBACK}. */
    static final String RESOLUTION_MAY = "may";

    Link link(JavaCallResolver.Resolution resolution, CallSite callSite, String generationId) {
        Evidence evidence = evidence(callSite, resolution.confidence(), resolution.evidenceReason());
        Integer line = evidence.lineStart();
        String linkId = resolution.sourceId() + ":" + LINK_TYPE + ":" + resolution.targetId()
                + (line == null ? ":L0" : ":L" + line);
        java.util.Map<String, Object> fields = new java.util.LinkedHashMap<>();
        fields.put("callKind", resolution.callKind());
        fields.put("targetPrecision", resolution.targetPrecision());
        fields.put("sourcePath", callSite.sourcePath());
        fields.put("resolutionReason", resolution.resolutionReason());
        // Feature 084: uniform inferred-edge honesty fields.
        fields.put("resolutionStrategy", resolution.targetPrecision());
        fields.put("candidateCount", resolution.candidateCount());
        fields.put("candidateIds", resolution.candidateIds());
        // Feature 343 (FR-002/FR-003): the two facet keys, derived at the SINGLE emit seam all six
        // production emit sites route through. No Link arity change, no link() signature change — both
        // derivation inputs are already parameters.
        fields.put(FIELD_INVOCATION_FORM, invocationForm(callSite));
        fields.put(FIELD_TARGET_RESOLUTION, targetResolution(resolution.state()));
        return new Link(linkId, resolution.sourceId(), resolution.targetId(), LINK_TYPE, resolution.confidence(),
                resolution.reason(), Map.copyOf(fields), PRODUCER, generationId, List.of(evidence));
    }

    /**
     * Feature 343 (FR-002): invocation FORM, read off the AST node — not provenance, not location.
     *
     * <p>{@code MethodReferenceExpr} anchors exactly one lane (the feature-245 mint); the extractor keeps
     * the method-reference node set disjoint from the method-call node set. Everything else reaching
     * {@link #link} is a {@code MethodCallExpr} or an {@code ObjectCreationExpr}, and both are
     * {@code direct}. ROADMAP #161's {@code BROAD}/{@code LAMBDA} are rejected as form values: 244's broad
     * mint and 246's lambda-body mint both anchor on {@code MethodCallExpr}, and their provenance is
     * already carried by {@code targetPrecision = bytecode-minted}. Treating them as non-direct would
     * delete the 243/244/246 recall programme from every default walk.
     */
    private static String invocationForm(CallSite callSite) {
        return callSite.node() instanceof com.github.javaparser.ast.expr.MethodReferenceExpr
                ? FORM_METHOD_REF : FORM_DIRECT;
    }

    /**
     * Feature 343 (FR-003): the must/may band, keyed on {@code Resolution.state} and NEVER on
     * {@code candidateCount}.
     *
     * <p>ROADMAP #170's stated cardinality rule ("exactly-resolved AND cardinality 1 → MUST") is inverted
     * against the shipped factories: {@code minted()}/{@code withRetarget()} set {@code EXACT_MEMBER} with
     * {@code candidateCount = 0} (bytecode yields one exact target and no candidate list), so the
     * cardinality rule would label the highest-precision population in the graph {@code may}; and
     * {@code chained()} sets {@code EXACT_MEMBER} with {@code candidateCount = 1}, so it would label a
     * heuristic chain {@code must}.
     *
     * <p><b>Fail loud on an unmapped state.</b> {@code emitsLink()} admits only the two states below, so
     * this throw is unreachable today — but {@code else -> must} would be indistinguishable from a correct
     * mapping in every golden, and {@code must} is the most load-bearing value in the feature (it is what
     * the default walk KEEPS). A new emit state must break the build's tests, not silently widen the
     * default blast radius.
     */
    // Package-private, not private, for ONE reason: no emit site can reach link() with an unmapped state
    // today (emitsLink() admits only the two mapped ones), so the fail-loud branch is unreachable through
    // the extractor and would otherwise be untestable — and an untested throw is indistinguishable from
    // the `else -> must` it replaced. CallsFacetHonestySabotageTest calls this directly with a non-emitting
    // state. This is a helper introduced by feature 343; neither link() nor any Resolution factory has its
    // visibility widened.
    static String targetResolution(JavaCallResolver.State state) {
        return switch (state) {
            case EXACT_MEMBER -> RESOLUTION_MUST;
            case CLASS_FALLBACK -> RESOLUTION_MAY;
            case null, default -> throw new IllegalStateException(
                    "Feature 343: no targetResolution mapping for Resolution.state=" + state
                            + "; an emit site reaching link() with an unmapped state is a spec defect "
                            + "(FR-002). Add the lane to the mapping table rather than defaulting to must.");
        };
    }

    Evidence evidence(CallSite callSite, Confidence confidence, String reason) {
        Optional<com.github.javaparser.Range> range = callSite.node().getRange();
        if (range.isEmpty()) {
            // Feature 338: the parser gave no range, so only the file is known.
            return new Evidence(PRODUCER, callSite.sourcePath(), null, null, callSite.snippet(), reason,
                    Confidence.HEURISTIC, EvidencePrecision.FILE_LEVEL);
        }
        Position begin = range.get().begin;
        Position end = range.get().end;
        // Feature 338: both endpoints come from the parser's range for the call expression.
        return new Evidence(PRODUCER, callSite.sourcePath(), begin.line, end.line, callSite.snippet(), reason,
                confidence, EvidencePrecision.EXACT_RANGE);
    }

    Optional<Diagnostic> reducedPrecisionDiagnostic(CallSite callSite, String generationId) {
        if (callSite.node().getRange().isPresent()) {
            return Optional.empty();
        }
        // Feature 338: this branch exists precisely because the parser range is absent — file only.
        Evidence evidence = new Evidence(PRODUCER, callSite.sourcePath(), null, null, callSite.snippet(),
                "Call expression did not include a parser range", Confidence.HEURISTIC,
                EvidencePrecision.FILE_LEVEL);
        return Optional.of(new Diagnostic(JavaExtractionDiagnosticCodes.CALL_EVIDENCE_REDUCED_PRECISION,
                DiagnosticSeverity.INFO, "Java call evidence has reduced source precision.", List.of(),
                callSite.sourcePath(), List.of(evidence),
                "Use the source path and nearest enclosing declaration for navigation.", generationId, PRODUCER,
                Map.of("call", callSite.snippet())));
    }

    static String sourcePath(Path projectRoot, Path file) {
        return JavaSourceRootResolver.relativize(projectRoot, file);
    }

    record CallSite(Node node, String sourcePath, String snippet) {
    }
}
