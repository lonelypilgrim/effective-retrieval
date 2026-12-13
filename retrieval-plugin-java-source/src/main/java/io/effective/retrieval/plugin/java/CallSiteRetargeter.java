package io.effective.retrieval.plugin.java;

import com.github.javaparser.ast.Node;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.EvidencePrecision;
import io.effective.retrieval.core.api.plugin.LinkContext;
import io.effective.retrieval.javaparse.spi.CallSiteQuery;
import io.effective.retrieval.javaparse.spi.CallTargetFacts;
import io.effective.retrieval.javaparse.spi.JavaSemanticEnricher;
import io.effective.retrieval.javaparse.spi.LambdaCallFacts;
import io.effective.retrieval.javaparse.spi.MethodReferenceFacts;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Feature 242 (FR-006/FR-007/FR-010, D3): the ranked retarget step run inside the single
 * {@code handleResolution} funnel. ASM bytecode ground truth (rank 1) RETARGETS the existing heuristic
 * {@code calls} resolution to the compiler-resolved target and UPGRADES a {@code HEURISTIC} edge to
 * {@code INFERRED}; when ASM is empty the incoming resolution (symbol-solver-lane or heuristic) is kept
 * unchanged. {@link #retarget} mints NO new edge.
 *
 * <p>Feature 243 (FR-001..FR-011): {@link #recallCheckOrMint} is the recall counterpart — at the one
 * unresolved-receiver DROP branch (the heuristic emitted nothing), it MINTS a project-local {@code calls}
 * edge ({@code INFERRED} + {@code bytecode-minted}) when fresh bytecode resolves a single project method,
 * else keeps the {@code missing-from-graph} residual (project-looking only; true externals stay silent).
 */
final class CallSiteRetargeter {

    static final String BYTECODE_CONFIRMED = "bytecode-confirmed";

    /** The structured caller identity captured at call-resolution time (D5b); never parsed from sourceId. */
    record CallerIdentity(String ownerFqn, String name, int arity, boolean synthetic) {
    }

    private final JavaSemanticEnricher enricher;
    private final JavaCallProjectIndex index;

    CallSiteRetargeter(JavaSemanticEnricher enricher, JavaCallProjectIndex index) {
        this.enricher = enricher;
        this.index = index;
    }

    /**
     * Feature 302 (FR-006): the call node's 1-based inclusive source range, or {@code null} when the node
     * is rangeless. Passed on the query so bytecode resolution can disambiguate an otherwise-ambiguous
     * bucket by which invoke actually sits inside this call site; a {@code null} range means "no position
     * known" and takes the unchanged whole-bucket path (FR-005a).
     */
    private static CallSiteQuery.Range rangeOf(JavaCallEvidenceFactory.CallSite callSite) {
        return callSite == null ? null : rangeOf(callSite.node());
    }

    /** The 1-based inclusive source range of an AST node, or {@code null} when it has none. */
    static CallSiteQuery.Range rangeOf(Node node) {
        if (node == null) {
            return null;
        }
        return node.getRange()
                .map(range -> new CallSiteQuery.Range(range.begin.line, range.end.line))
                .orElse(null);
    }

    /**
     * Retarget/upgrade {@code resolution} when fresh bytecode resolves the call to a project method;
     * otherwise return it unchanged. Emits {@code java.parse.call.retargeted} on a target change or
     * confidence upgrade, and {@code java.parse.call.unmapped-target} when bytecode names a project-local
     * owner whose method is not indexed (heuristic edge kept).
     */
    JavaCallResolver.Resolution retarget(JavaCallResolver.Resolution resolution, CallerIdentity caller,
            String calleeName, int calleeArity, JavaCallEvidenceFactory.CallSite callSite, String generationId,
            LinkContext context) {
        // FR-007: only transform edges the heuristic lane already emits; never mint.
        if (!resolution.emitsLink() || caller == null || caller.synthetic()) {
            return resolution;
        }
        Optional<CallTargetFacts> facts = enricher.resolveCallSite(new CallSiteQuery(
                caller.ownerFqn(), caller.name(), caller.arity(), calleeName, calleeArity,
                rangeOf(callSite)));
        if (facts.isEmpty()) {
            return resolution; // stale/absent/ambiguous/external → incoming resolution wins.
        }
        CallTargetFacts target = facts.get();
        Optional<Artifact> declaring = index.declaringMethod(target.declaringTypeFqn(), calleeName, calleeArity,
                target.descriptor());
        if (declaring.isEmpty()) {
            // Bytecode resolved an owner, but no project method matched. If it looked project-local, report
            // the unmapped target (FR-018); external owners are silently kept (FR-017).
            if (index.type(target.declaringTypeFqn()).isPresent()
                    || index.hasProjectPackagePrefix(target.declaringTypeFqn())) {
                emit(context, JavaExtractionDiagnosticCodes.CALL_UNMAPPED_TARGET, callSite, generationId,
                        "Bytecode resolved " + caller.ownerFqn() + "#" + caller.name() + " → "
                                + target.declaringTypeFqn() + "." + calleeName + " but no project method matched.",
                        Map.of("owner", target.declaringTypeFqn(), "callee", calleeName,
                                "descriptor", target.descriptor()));
            }
            return resolution;
        }
        String newTargetId = declaring.get().id();
        boolean targetChanged = !newTargetId.equals(resolution.targetId());
        boolean confidenceUpgraded = resolution.confidence() != Confidence.INFERRED;
        if (!targetChanged && !confidenceUpgraded) {
            // Same target, already INFERRED: bytecode independently CONFIRMED it. Relabel strategy/provenance,
            // no diagnostic. CG3 (275, A1/D1): a confirmed retarget is compiler ground truth for the target →
            // promote to EXACT (the `bytecode-confirmed` marker, not the value, gates every consumer).
            return resolution.withRetarget(newTargetId, Confidence.EXACT, BYTECODE_CONFIRMED,
                    bytecodeReason(target));
        }
        if (targetChanged || confidenceUpgraded) {
            emitRetargeted(context, callSite, generationId, resolution, newTargetId, targetChanged, target,
                    "method");
        }
        // CG3 (275, A1/D1): the target-changed / confidence-upgraded confirm path is bytecode ground truth for
        // the target → promote to EXACT (was INFERRED). Heuristic / minted (bytecode-minted) / SS / stale /
        // ambiguous / external edges never reach this return and stay capped (FR-002/FR-003/FR-004/FR-005).
        return resolution.withRetarget(newTargetId, Confidence.EXACT, BYTECODE_CONFIRMED,
                bytecodeReason(target));
    }

    /**
     * Feature 278 / CG6 (FR-001..FR-007, R2): retarget/upgrade a {@code new Foo(..)} constructor
     * ({@code <init>}) {@code calls} edge when fresh bytecode resolves it to a SINGLE project-declared
     * constructor; otherwise return it unchanged. Mirrors {@link #retarget} exactly — the synthetic-caller /
     * non-emitting / empty-facts (stale/ambiguous/external) / unmapped-project-looking guards, the CG3
     * {@code EXACT} + {@code bytecode-confirmed} confirm return, and the same-target-no-diagnostic policy —
     * with TWO differences: (a) the {@code <init>} bucket is queried, and (b) the project target is resolved
     * by {@link JavaCallProjectIndex#declaringConstructor} (a DIRECT by-type lookup, NO super-walk, because
     * constructors are not inherited). Mints NOTHING (retarget-only).
     */
    JavaCallResolver.Resolution retargetConstructor(JavaCallResolver.Resolution resolution, CallerIdentity caller,
            int calleeArity, JavaCallEvidenceFactory.CallSite callSite, String generationId, LinkContext context) {
        // FR-006/FR-007: only transform edges the heuristic already emits; never mint; skip synthetic callers.
        if (!resolution.emitsLink() || caller == null || caller.synthetic()) {
            return resolution;
        }
        // FR-006: a rangeless ctor site cannot carry a consistent evidence range → not eligible for a rewrite.
        if (callSite.node().getRange().isEmpty()) {
            return resolution;
        }
        Optional<CallTargetFacts> facts = enricher.resolveCallSite(new CallSiteQuery(
                caller.ownerFqn(), caller.name(), caller.arity(), "<init>", calleeArity,
                rangeOf(callSite)));
        if (facts.isEmpty()) {
            return resolution; // stale/absent/ambiguous/external → incoming resolution wins.
        }
        CallTargetFacts target = facts.get();
        // Constructors are NOT inherited (R2): a DIRECT by-type lookup, no superclass/interface walk.
        Optional<Artifact> declaring = index.declaringConstructor(target.declaringTypeFqn(), calleeArity,
                target.descriptor());
        if (declaring.isEmpty()) {
            // Bytecode resolved an owner, but no project constructor matched. Project-looking → report the
            // unmapped target (FR-006); true external owners are silently kept (FR-005), mirroring retarget().
            if (index.type(target.declaringTypeFqn()).isPresent()
                    || index.hasProjectPackagePrefix(target.declaringTypeFqn())) {
                emit(context, JavaExtractionDiagnosticCodes.CALL_UNMAPPED_TARGET, callSite, generationId,
                        "Bytecode resolved " + caller.ownerFqn() + "#" + caller.name() + " → new "
                                + target.declaringTypeFqn() + "(..) but no project constructor matched.",
                        Map.of("owner", target.declaringTypeFqn(), "callee", "<init>",
                                "descriptor", target.descriptor(), "calleeKind", "constructor"));
            }
            return resolution;
        }
        String newTargetId = declaring.get().id();
        boolean targetChanged = !newTargetId.equals(resolution.targetId());
        boolean confidenceUpgraded = resolution.confidence() != Confidence.INFERRED;
        if (!targetChanged && !confidenceUpgraded) {
            // Same target, already INFERRED: bytecode CONFIRMED it. Relabel strategy/provenance, no diagnostic.
            return resolution.withRetarget(newTargetId, Confidence.EXACT, BYTECODE_CONFIRMED,
                    bytecodeReason(target));
        }
        emitRetargeted(context, callSite, generationId, resolution, newTargetId, targetChanged, target,
                "constructor");
        return resolution.withRetarget(newTargetId, Confidence.EXACT, BYTECODE_CONFIRMED,
                bytecodeReason(target));
    }

    /** Feature 278 (R3): the shared {@code java.parse.call.retargeted} emitter, tagged by {@code calleeKind}. */
    private void emitRetargeted(LinkContext context, JavaCallEvidenceFactory.CallSite callSite, String generationId,
            JavaCallResolver.Resolution resolution, String newTargetId, boolean targetChanged,
            CallTargetFacts target, String calleeKind) {
        emit(context, JavaExtractionDiagnosticCodes.CALL_RETARGETED, callSite, generationId,
                "Call edge " + (targetChanged ? "retargeted" : "confidence-upgraded") + " from bytecode: "
                        + resolution.targetId() + " → " + newTargetId,
                Map.of("priorTarget", resolution.targetId(), "newTarget", newTargetId,
                        "priorConfidence", resolution.confidence().name(),
                        "strategy", BYTECODE_CONFIRMED, "bytecodePath",
                        target.provenance().bytecodePath().orElse(""), "calleeKind", calleeKind));
    }

    /**
     * Feature 243 (FR-001..FR-011, US1-US3): at a call the heuristic DROPPED (receiver untypable), MINT a
     * project-local {@code calls} edge when fresh bytecode resolves it to a single project method — else
     * keep the informational recall signal. Returns the minted resolution (whose link the caller builds via
     * the standard evidence factory, so dedup/field-shaping match every other {@code calls} edge), or empty.
     *
     * <p>Routing (see data-model state table): enricher empty (stale → {@code bytecode-skipped} / ambiguous
     * → {@code ambiguous}, both emitted by the enricher; or no bytecode) → empty. Single target resolved:
     * {@code declaringMethod} present + caller non-synthetic + call node ranged → MINT ({@code CALL_MINTED});
     * {@code declaringMethod} empty + project-looking owner → {@code missing-from-graph} residual (FR-011);
     * true external owner → silent (FR-017); rangeless call node → {@code missing-from-graph} residual,
     * not minted (FR-006); synthetic caller → empty, silent.
     */
    Optional<JavaCallResolver.Resolution> recallCheckOrMint(CallerIdentity caller, String sourceId,
            String calleeName, int calleeArity, JavaCallEvidenceFactory.CallSite callSite, String generationId,
            LinkContext context) {
        if (caller == null || caller.synthetic()) {
            return Optional.empty();
        }
        Optional<CallTargetFacts> facts = enricher.resolveCallSite(new CallSiteQuery(
                caller.ownerFqn(), caller.name(), caller.arity(), calleeName, calleeArity,
                rangeOf(callSite)));
        if (facts.isEmpty()) {
            return Optional.empty(); // stale/ambiguous (enricher emitted its own code) or no bytecode.
        }
        CallTargetFacts target = facts.get();
        Optional<Artifact> declaring = index.declaringMethod(target.declaringTypeFqn(), calleeName,
                calleeArity, target.descriptor());
        if (declaring.isEmpty()) {
            // Project-looking owner but no method matched → genuine recall gap (FR-011). True externals stay
            // silent (FR-017), mirroring the retarget() gate so no per-external diagnostic flood.
            if (index.type(target.declaringTypeFqn()).isPresent()
                    || index.hasProjectPackagePrefix(target.declaringTypeFqn())) {
                emit(context, JavaExtractionDiagnosticCodes.CALL_MISSING_FROM_GRAPH, callSite, generationId,
                        "Fresh bytecode resolves " + caller.ownerFqn() + "#" + caller.name() + " → "
                                + target.declaringTypeFqn() + "." + calleeName
                                + " (project-looking) but no project method matched — recall gap.",
                        Map.of("caller", caller.ownerFqn() + "#" + caller.name(),
                                "owner", target.declaringTypeFqn(), "callee", calleeName));
            }
            return Optional.empty();
        }
        if (callSite.node().getRange().isEmpty()) {
            // FR-006: an INFERRED edge whose evidence the factory would force to HEURISTIC/:L0 is internally
            // inconsistent. Refuse to mint; keep it as a residual recall signal.
            emit(context, JavaExtractionDiagnosticCodes.CALL_MISSING_FROM_GRAPH, callSite, generationId,
                    "Fresh bytecode resolves " + caller.ownerFqn() + "#" + caller.name() + " → "
                            + declaring.get().id() + " but the call site has no source range — not minted.",
                    Map.of("caller", caller.ownerFqn() + "#" + caller.name(), "target", declaring.get().id()));
            return Optional.empty();
        }
        emit(context, JavaExtractionDiagnosticCodes.CALL_MINTED, callSite, generationId,
                "Minted calls edge from bytecode ground truth: " + caller.ownerFqn() + "#" + caller.name()
                        + " → " + declaring.get().id() + " (heuristic could not type the receiver).",
                Map.of("caller", caller.ownerFqn() + "#" + caller.name(), "target", declaring.get().id()));
        return Optional.of(JavaCallResolver.Resolution.minted(sourceId, declaring.get().id(), "method",
                bytecodeReason(target),
                "Minted from bytecode ground truth; heuristic could not type the receiver"));
    }

    /**
     * Feature 244 (FR-004, plan-critique C3): NODE-FREE broad-target resolver. Given a caller identity and a callee
     * (name, arity), reuse the single-target / ambiguity / staleness / external gate ({@link #enricher}'s
     * {@code resolveCallSite}) then the project declaring-method walk ({@link #index}) and return the resolved project
     * method artifact, or empty. Takes NO AST node and emits NO broad diagnostic — the extractor's broad post-pass owns
     * AST anchoring, the mint, and the {@code CALL_MINTED_BROAD} diagnostic. {@code <init>} callees are out of scope
     * (FR-013). The bytecode-confirmed target descriptor is returned alongside for the mint reason.
     */
    Optional<BroadTarget> resolveBroadTarget(CallerIdentity caller, String calleeName, int calleeArity) {
        return resolveBroadTarget(caller, calleeName, calleeArity, null);
    }

    /** Feature 302 (FR-007a): as above, resolving against the anchor node's own source range. */
    Optional<BroadTarget> resolveBroadTarget(CallerIdentity caller, String calleeName, int calleeArity,
            CallSiteQuery.Range anchorRange) {
        if (caller == null || caller.synthetic() || "<init>".equals(calleeName)) {
            return Optional.empty();
        }
        // Feature 302 (FR-007a): resolve with the ANCHOR's own range, not the signature at large. A
        // name#arity can cover two targets at two lines; resolving by signature while anchoring by line
        // could mint the edge for one target while citing the other's call site. The edge and its evidence
        // must describe the same call.
        Optional<CallTargetFacts> facts = enricher.resolveCallSite(new CallSiteQuery(
                caller.ownerFqn(), caller.name(), caller.arity(), calleeName, calleeArity, anchorRange));
        if (facts.isEmpty()) {
            return Optional.empty(); // stale / ambiguous / external / no-bytecode — enricher owns its own diagnostic.
        }
        CallTargetFacts target = facts.get();
        Optional<Artifact> declaring = index.declaringMethod(target.declaringTypeFqn(), calleeName, calleeArity,
                target.descriptor());
        // declaringMethod empty (project-looking or external) → broad lane mints nothing AND emits no residual code
        // (FR-009/FR-016: keep the 243 missing-from-graph metric pristine; the tail is Phase 2c).
        return declaring.map(artifact -> new BroadTarget(artifact.id(), bytecodeReason(target)));
    }

    /** Feature 244: a resolved broad-mint target — the project method artifact id + the bytecode-ground-truth reason. */
    record BroadTarget(String targetId, String reason) {
    }

    /**
     * Feature 244 (FR-001/FR-003): enumerate the caller's fresh bytecode invoke signatures (empty for stale/absent
     * callers — H2: no per-signature stale probe). Node-free; the extractor pairs each signature back through
     * {@link #resolveBroadTarget} + AST anchoring.
     */
    List<io.effective.retrieval.javaparse.spi.CalleeSignature> callsFrom(CallerIdentity caller) {
        if (caller == null || caller.synthetic()) {
            return List.of();
        }
        return enricher.callsFrom(new io.effective.retrieval.javaparse.spi.CallerQuery(
                caller.ownerFqn(), caller.name(), caller.arity()));
    }

    /**
     * Feature 302 (FR-007): the compiler-attributed lines of this caller's invokes of the signature,
     * ascending and distinct. NON-EMITTING — the broad pass probes for an anchor with this BEFORE
     * attempting resolution, so signatures it cannot anchor stay as silent as they are today.
     */
    List<Integer> callSiteLines(CallerIdentity caller, String calleeName, int calleeArity) {
        if (caller == null || caller.synthetic()) {
            return List.of();
        }
        return enricher.callSiteLines(new io.effective.retrieval.javaparse.spi.CallerQuery(
                caller.ownerFqn(), caller.name(), caller.arity()), calleeName, calleeArity);
    }

    /**
     * Feature 245 (FR-009, plan-critique C1): NODE-FREE method-reference resolver. The decoded
     * {@link MethodReferenceFacts} carries the EXACT compiler-resolved target (from the {@code implMethod}
     * handle), so this maps {@code (declaringOwnerFqn, name, arity, descriptor)} to a project method artifact
     * by calling {@link JavaCallProjectIndex#declaringMethod} DIRECTLY — it does NOT route through
     * {@link #enricher}'s {@code resolveCallSite}/{@code bucket} (there is no {@code byCallee} bucket for an
     * {@code invokedynamic} target, so that path would always be empty → vacuous). Returns the project method
     * artifact, or empty (external/unmapped → silent, NO {@code missing-from-graph}; keeps the 243 metric
     * pristine). Takes NO AST node and emits NO diagnostic — the extractor's method-ref pass owns AST anchoring,
     * the mint, and the {@code CALL_MINTED_METHODREF} diagnostic.
     */
    Optional<BroadTarget> resolveMethodReferenceTarget(MethodReferenceFacts facts) {
        Optional<Artifact> declaring = index.declaringMethod(facts.declaringOwnerFqn(), facts.name(),
                facts.arity(), facts.descriptor());
        return declaring.map(artifact -> new BroadTarget(artifact.id(), methodReferenceReason(facts)));
    }

    /**
     * Feature 245 (FR-007): enumerate the caller's decoded method-reference targets (empty for synthetic or
     * stale/absent callers). Node-free; the extractor pairs each back through {@link #resolveMethodReferenceTarget}
     * + AST anchoring.
     */
    List<MethodReferenceFacts> methodReferencesFrom(CallerIdentity caller) {
        if (caller == null || caller.synthetic()) {
            return List.of();
        }
        return enricher.methodReferencesFrom(new io.effective.retrieval.javaparse.spi.CallerQuery(
                caller.ownerFqn(), caller.name(), caller.arity()));
    }

    private static String methodReferenceReason(MethodReferenceFacts facts) {
        return "Resolved from bytecode ground truth via method-reference (invokedynamic LambdaMetafactory) decode; "
                + "implMethod " + facts.declaringOwnerFqn() + "." + facts.name() + facts.descriptor();
    }

    /**
     * Feature 246 (FR-003): enumerate the union of lambda-body invokes for an enclosing real member. The
     * {@code caller} here is the ENCLOSING REAL method (built non-synthetic by the lambda pass), so unlike
     * {@link #methodReferencesFrom}/{@link #callsFrom} this does NOT skip on {@code synthetic}. The enricher
     * keys by {@code (ownerFqn, name)} (arity ignored — the lambda map is name-keyed; overloads over-union).
     * Node-free; the lambda pass anchors each back via {@link #resolveLambdaTarget} + the single-node gate.
     */
    List<LambdaCallFacts> lambdaCallsFrom(CallerIdentity caller) {
        if (caller == null) {
            return List.of();
        }
        return enricher.lambdaCallsFrom(new io.effective.retrieval.javaparse.spi.CallerQuery(
                caller.ownerFqn(), caller.name(), caller.arity()));
    }

    /**
     * Feature 246 (FR-013, R3): NODE-FREE lambda-body target resolver. The recorded {@link LambdaCallFacts}
     * carries the EXACT compiler-resolved invoke target, so this maps {@code (declaringOwnerFqn, name, arity,
     * descriptor)} to a project method artifact via {@link JavaCallProjectIndex#declaringMethod} DIRECTLY
     * (bucket-bypass, like {@link #resolveMethodReferenceTarget} — there is no {@code byCallee} bucket for a
     * lambda invoke). Empty (external/unmapped/undisambiguable overload) → silent, NO {@code missing-from-graph}.
     */
    Optional<BroadTarget> resolveLambdaTarget(LambdaCallFacts facts) {
        Optional<Artifact> declaring = index.declaringMethod(facts.declaringOwnerFqn(), facts.name(),
                facts.arity(), facts.descriptor());
        return declaring.map(artifact -> new BroadTarget(artifact.id(), lambdaCallReason(facts)));
    }

    private static String lambdaCallReason(LambdaCallFacts facts) {
        return "Resolved from bytecode ground truth via lambda-body enumeration; invoke "
                + facts.declaringOwnerFqn() + "." + facts.name() + facts.descriptor();
    }

    private static String bytecodeReason(CallTargetFacts target) {
        return "Resolved from bytecode ground truth (" + target.provenance().bytecodePath().orElse("")
                + "); descriptor " + target.descriptor();
    }

    private void emit(LinkContext context, String code, JavaCallEvidenceFactory.CallSite callSite,
            String generationId, String message, Map<String, Object> details) {
        Integer line = callSite.node().getRange().map(range -> range.begin.line).orElse(null);
        // Feature 338: `line` is the range's BEGIN line repeated; the range's end line was available and
        // discarded, so the recorded pair only starts the fact, it does not bound it.
        Evidence evidence = new Evidence(JavaCallEvidenceFactory.PRODUCER, callSite.sourcePath(), line, line,
                callSite.snippet(), message, Confidence.INFERRED, EvidencePrecision.PARTIAL_LINE);
        Map<String, Object> ordered = new LinkedHashMap<>(details);
        context.emitBudgeted(new Diagnostic(code, DiagnosticSeverity.INFO, message, List.of(),
                callSite.sourcePath(), List.of(evidence), "Bytecode-confirmed call resolution.", generationId,
                JavaCallEvidenceFactory.PRODUCER, Map.copyOf(ordered)));
    }
}
