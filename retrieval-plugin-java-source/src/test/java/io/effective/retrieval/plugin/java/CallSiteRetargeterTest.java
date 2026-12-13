package io.effective.retrieval.plugin.java;

import static org.assertj.core.api.Assertions.assertThat;

import com.github.javaparser.StaticJavaParser;
import com.github.javaparser.ast.expr.Expression;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.LinkContext;
import io.effective.retrieval.javaparse.spi.CallQuery;
import io.effective.retrieval.javaparse.spi.CallSiteQuery;
import io.effective.retrieval.javaparse.spi.CallTargetFacts;
import io.effective.retrieval.javaparse.spi.EnricherContext;
import io.effective.retrieval.javaparse.spi.EnricherId;
import io.effective.retrieval.javaparse.spi.EnricherProvenance;
import io.effective.retrieval.javaparse.spi.JavaSemanticEnricher;
import io.effective.retrieval.javaparse.spi.MethodFacts;
import io.effective.retrieval.javaparse.spi.TypeFacts;
import io.effective.retrieval.javaparse.spi.TypeQuery;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/**
 * Feature 242 (FR-007/FR-010/FR-017/FR-018/FR-019, D3): the ranked retarget step in isolation — exact
 * target/confidence/strategy rewrites, the retarget-vs-confirm distinction, the synthetic-caller and
 * non-emitting skips, and the external/unmapped no-retarget diagnostics — using a fake enricher.
 */
class CallSiteRetargeterTest {

    /** A fake enricher returning a configured call-site resolution (or empty). */
    private static final class FakeEnricher implements JavaSemanticEnricher {
        private final CallTargetFacts facts;

        FakeEnricher(CallTargetFacts facts) {
            this.facts = facts;
        }

        @Override public EnricherId id() {
            return EnricherId.ASM_BYTECODE;
        }

        @Override public boolean isAvailable(EnricherContext context) {
            return true;
        }

        @Override public Optional<TypeFacts> resolveType(TypeQuery query) {
            return Optional.empty();
        }

        @Override public Optional<MethodFacts> resolveCall(CallQuery query) {
            return Optional.empty();
        }

        @Override public Optional<CallTargetFacts> resolveCallSite(CallSiteQuery query) {
            return Optional.ofNullable(facts);
        }
    }

    private static Artifact type(String fqn) {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put(JavaArtifactFields.INTERFACES, List.of());
        return new Artifact("java.class:" + fqn, "java.class", "root", fqn, fqn, "s", "", null, fields,
                "test", "gen", List.of(ev()));
    }

    private static Artifact method(String owner, String name) {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put(JavaArtifactFields.CONTAINING_TYPE, owner);
        fields.put(JavaArtifactFields.PARAMETERS, List.of());
        String qn = owner + "#" + name + "()";
        return new Artifact("java.method:" + qn, "java.method", "root", name, qn, "s", "", null, fields,
                "test", "gen", List.of(ev()));
    }

    private static Evidence ev() {
        return new Evidence("test", "X.java", 1, 1, "x", "r", Confidence.EXACT);
    }

    private static CallTargetFacts bytecodeFacts(String owner) {
        return new CallTargetFacts(owner, "()V", EnricherProvenance.bytecode("/out/Caller.class", false),
                Confidence.INFERRED);
    }

    private JavaCallResolver.Resolution fallback(String targetId) {
        return new JavaCallResolver.Resolution(JavaCallResolver.State.CLASS_FALLBACK,
                "java.method:com.ex.Caller#run()", targetId, Confidence.HEURISTIC, "reason", "evReason",
                "method", "declaring-class-fallback", "resReason", List.of(), 1, List.of(targetId));
    }

    private JavaCallEvidenceFactory.CallSite callSite() {
        Expression node = StaticJavaParser.parseExpression("a.greet()");
        return new JavaCallEvidenceFactory.CallSite(node, "com/ex/Caller.java", "a.greet()");
    }

    private CallSiteRetargeter.CallerIdentity caller(boolean synthetic) {
        return new CallSiteRetargeter.CallerIdentity("com.ex.Caller", "run", 0, synthetic);
    }

    private LinkContext context(List<Artifact> artifacts) {
        ProjectProfile profile = new ProjectProfile("t", Path.of("/tmp/x"), List.of(), List.of(),
                Map.of(), List.of(), Map.of(), "gen");
        return new LinkContext(profile, query -> null, artifacts, null);
    }

    @Test
    void retargetsToBytecodeMethodAndRewritesFields() {
        // CG3 (275, A1/D1): the target-changed confirm path now lands EXACT (was INFERRED) + bytecode-confirmed.
        List<Artifact> artifacts = List.of(type("com.ex.Base"), method("com.ex.Base", "greet"));
        JavaCallProjectIndex index = JavaCallProjectIndex.from(artifacts);
        CallSiteRetargeter retargeter = new CallSiteRetargeter(bytecode("com.ex.Base"), index);
        LinkContext ctx = context(artifacts);

        JavaCallResolver.Resolution out = retargeter.retarget(fallback("java.class:com.ex.Base"),
                caller(false), "greet", 0, callSite(), "gen", ctx);

        assertThat(out.targetId()).isEqualTo("java.method:com.ex.Base#greet()");
        assertThat(out.confidence()).isEqualTo(Confidence.EXACT);
        assertThat(out.targetPrecision()).isEqualTo("bytecode-confirmed");
        assertThat(out.candidateIds()).isEmpty();
        ctx.flushDiagnosticBudgets();
        assertThat(ctx.diagnostics()).extracting(Diagnostic::code)
                .contains(JavaExtractionDiagnosticCodes.CALL_RETARGETED);
    }

    @Test
    void emptyEnricherResultLeavesHeuristicResolutionCappedNotExact() {
        // CG3 (275, US3/FR-004, Story 3 AC1-AC3): a STALE / AMBIGUOUS / EXTERNAL call site makes the enricher
        // return empty (the 242 staleness/divergence gate — source wins). The confirm path is never reached,
        // so the incoming heuristic resolution is returned unchanged at its capped confidence — NEVER EXACT.
        // This is the producer-side guarantee that the band can never silently attach to untrustworthy
        // bytecode; the enricher's own staleness diagnostics are emitted upstream (AsmStalenessTest).
        List<Artifact> artifacts = List.of(type("com.ex.Base"), method("com.ex.Base", "greet"));
        CallSiteRetargeter retargeter = new CallSiteRetargeter(new FakeEnricher(null),
                JavaCallProjectIndex.from(artifacts));
        JavaCallResolver.Resolution in = fallback("java.class:com.ex.Base"); // HEURISTIC class-fallback
        JavaCallResolver.Resolution out = retargeter.retarget(in, caller(false), "greet", 0, callSite(),
                "gen", context(artifacts));
        assertThat(out).isSameAs(in);
        assertThat(out.confidence()).isEqualTo(Confidence.HEURISTIC);
        assertThat(out.confidence()).isNotEqualTo(Confidence.EXACT);
    }

    @Test
    void syntheticCallerIsNotRetargeted() {
        List<Artifact> artifacts = List.of(type("com.ex.Base"), method("com.ex.Base", "greet"));
        CallSiteRetargeter retargeter = new CallSiteRetargeter(bytecode("com.ex.Base"),
                JavaCallProjectIndex.from(artifacts));
        JavaCallResolver.Resolution in = fallback("java.class:com.ex.Base");
        JavaCallResolver.Resolution out = retargeter.retarget(in, caller(true), "greet", 0, callSite(), "gen",
                context(artifacts));
        assertThat(out).isSameAs(in);
    }

    @Test
    void nonEmittingResolutionIsNotRetargeted() {
        List<Artifact> artifacts = List.of(type("com.ex.Base"), method("com.ex.Base", "greet"));
        CallSiteRetargeter retargeter = new CallSiteRetargeter(bytecode("com.ex.Base"),
                JavaCallProjectIndex.from(artifacts));
        JavaCallResolver.Resolution unresolved = new JavaCallResolver.Resolution(
                JavaCallResolver.State.UNRESOLVED_PROJECT_LOOKING, "java.method:com.ex.Caller#run()", "",
                Confidence.HEURISTIC, "r", "e", "method", "x", "y", List.of(), 0, List.of());
        assertThat(retargeter.retarget(unresolved, caller(false), "greet", 0, callSite(), "gen",
                context(artifacts))).isSameAs(unresolved);
    }

    @Test
    void unmappedProjectTargetEmitsDiagnosticAndKeepsHeuristic() {
        // Bytecode owner is in a project package but no method artifact matches → keep heuristic + report.
        List<Artifact> artifacts = List.of(type("com.ex.Base"));
        CallSiteRetargeter retargeter = new CallSiteRetargeter(bytecode("com.ex.Base"),
                JavaCallProjectIndex.from(artifacts));
        LinkContext ctx = context(artifacts);
        JavaCallResolver.Resolution in = fallback("java.class:com.ex.Base");
        JavaCallResolver.Resolution out = retargeter.retarget(in, caller(false), "greet", 0, callSite(),
                "gen", ctx);
        assertThat(out).isSameAs(in);
        ctx.flushDiagnosticBudgets();
        assertThat(ctx.diagnostics()).extracting(Diagnostic::code)
                .contains(JavaExtractionDiagnosticCodes.CALL_UNMAPPED_TARGET);
    }

    @Test
    void externalTargetKeepsHeuristicWithoutDiagnostic() {
        // Bytecode owner is external (no project artifact, not a project package) → silent keep (FR-017).
        List<Artifact> artifacts = List.of(type("com.ex.Base"), method("com.ex.Base", "greet"));
        CallSiteRetargeter retargeter = new CallSiteRetargeter(bytecode("java.util.List"),
                JavaCallProjectIndex.from(artifacts));
        LinkContext ctx = context(artifacts);
        JavaCallResolver.Resolution in = fallback("java.class:com.ex.Base");
        assertThat(retargeter.retarget(in, caller(false), "greet", 0, callSite(), "gen", ctx)).isSameAs(in);
        ctx.flushDiagnosticBudgets();
        assertThat(ctx.diagnostics()).extracting(Diagnostic::code)
                .doesNotContain(JavaExtractionDiagnosticCodes.CALL_UNMAPPED_TARGET,
                        JavaExtractionDiagnosticCodes.CALL_RETARGETED);
    }

    @Test
    void confirmsAndUpgradesHeuristicTargetToExact() {
        // CG3 (275, A1/D1): same target as the heuristic (HEURISTIC), bytecode confirms it → EXACT + bytecode
        // strategy. This is the confidence-upgraded sub-branch of the line-99 confirm return.
        List<Artifact> artifacts = List.of(type("com.ex.Base"), method("com.ex.Base", "greet"));
        CallSiteRetargeter retargeter = new CallSiteRetargeter(bytecode("com.ex.Base"),
                JavaCallProjectIndex.from(artifacts));
        LinkContext ctx = context(artifacts);
        JavaCallResolver.Resolution in = fallback("java.method:com.ex.Base#greet()"); // heuristic already on the method
        JavaCallResolver.Resolution out = retargeter.retarget(in, caller(false), "greet", 0, callSite(),
                "gen", ctx);
        assertThat(out.targetId()).isEqualTo("java.method:com.ex.Base#greet()");
        assertThat(out.confidence()).isEqualTo(Confidence.EXACT);
        assertThat(out.targetPrecision()).isEqualTo("bytecode-confirmed");
        ctx.flushDiagnosticBudgets();
        assertThat(ctx.diagnostics()).extracting(Diagnostic::code)
                .contains(JavaExtractionDiagnosticCodes.CALL_RETARGETED);
    }

    @Test
    void relabelOnlyConfirmOfAlreadyInferredTargetLandsExact() {
        // CG3 (275, A1/D1, T004 sub-case b): same target, incoming confidence already INFERRED → the
        // relabel-only confirm return (line 87). Bytecode independently confirmed the target, so it is a
        // bytecode-confirmed resolution and is promoted to EXACT (no diagnostic on this branch).
        List<Artifact> artifacts = List.of(type("com.ex.Base"), method("com.ex.Base", "greet"));
        CallSiteRetargeter retargeter = new CallSiteRetargeter(bytecode("com.ex.Base"),
                JavaCallProjectIndex.from(artifacts));
        LinkContext ctx = context(artifacts);
        // Incoming resolution already targets the method at INFERRED → !targetChanged && !confidenceUpgraded.
        JavaCallResolver.Resolution in = new JavaCallResolver.Resolution(JavaCallResolver.State.EXACT_MEMBER,
                "java.method:com.ex.Caller#run()", "java.method:com.ex.Base#greet()", Confidence.INFERRED,
                "reason", "evReason", "method", "exact-member", "resReason", List.of(), 0, List.of());
        JavaCallResolver.Resolution out = retargeter.retarget(in, caller(false), "greet", 0, callSite(),
                "gen", ctx);
        assertThat(out.targetId()).isEqualTo("java.method:com.ex.Base#greet()");
        assertThat(out.confidence()).isEqualTo(Confidence.EXACT);
        assertThat(out.targetPrecision()).isEqualTo("bytecode-confirmed");
        ctx.flushDiagnosticBudgets();
        // Relabel-only branch emits no retarget diagnostic (silent strategy relabel).
        assertThat(ctx.diagnostics()).extracting(Diagnostic::code)
                .doesNotContain(JavaExtractionDiagnosticCodes.CALL_RETARGETED);
    }

    // ---- Feature 243: recallCheckOrMint routing (FR-001..FR-011/FR-016). Each test = a distinct rule. ----

    private static final String SRC = "java.method:com.ex.Caller#run()";

    @Test
    void mintsEdgeForBytecodeResolvableDroppedProjectCall() {
        // FR-016 inversion: this case fired CALL_MISSING_FROM_GRAPH in 242; it now MINTS.
        List<Artifact> artifacts = List.of(type("com.ex.Base"), method("com.ex.Base", "greet"));
        CallSiteRetargeter retargeter = new CallSiteRetargeter(bytecode("com.ex.Base"),
                JavaCallProjectIndex.from(artifacts));
        LinkContext ctx = context(artifacts);

        Optional<JavaCallResolver.Resolution> out = retargeter.recallCheckOrMint(caller(false), SRC,
                "greet", 0, callSite(), "gen", ctx);

        assertThat(out).isPresent();
        JavaCallResolver.Resolution res = out.get();
        assertThat(res.sourceId()).isEqualTo(SRC);
        assertThat(res.targetId()).isEqualTo("java.method:com.ex.Base#greet()");
        // CG3 (275, FR-003): a recall-MINTED edge is recovery, NOT a confirmed retarget — it stays INFERRED,
        // never EXACT. Only the bytecode-confirmed confirm path is promoted.
        assertThat(res.confidence()).isEqualTo(Confidence.INFERRED);
        assertThat(res.confidence()).isNotEqualTo(Confidence.EXACT);
        assertThat(res.targetPrecision()).isEqualTo("bytecode-minted");
        assertThat(res.candidateCount()).isZero();
        assertThat(res.emitsLink()).isTrue();
        ctx.flushDiagnosticBudgets();
        assertThat(ctx.diagnostics()).extracting(Diagnostic::code)
                .contains(JavaExtractionDiagnosticCodes.CALL_MINTED)
                .doesNotContain(JavaExtractionDiagnosticCodes.CALL_MISSING_FROM_GRAPH);
    }

    @Test
    void mintSkipsSyntheticCallerSilently() {
        List<Artifact> artifacts = List.of(type("com.ex.Base"), method("com.ex.Base", "greet"));
        CallSiteRetargeter retargeter = new CallSiteRetargeter(bytecode("com.ex.Base"),
                JavaCallProjectIndex.from(artifacts));
        LinkContext ctx = context(artifacts);
        assertThat(retargeter.recallCheckOrMint(caller(true), SRC, "greet", 0, callSite(), "gen", ctx))
                .isEmpty();
        ctx.flushDiagnosticBudgets();
        assertThat(ctx.diagnostics()).extracting(Diagnostic::code)
                .doesNotContain(JavaExtractionDiagnosticCodes.CALL_MINTED,
                        JavaExtractionDiagnosticCodes.CALL_MISSING_FROM_GRAPH);
    }

    @Test
    void projectLookingUnmappedTargetIsResidualNotMinted() {
        // Bytecode owner is in a project type but no greet() method artifact exists → recall residual.
        List<Artifact> artifacts = List.of(type("com.ex.Base"));
        CallSiteRetargeter retargeter = new CallSiteRetargeter(bytecode("com.ex.Base"),
                JavaCallProjectIndex.from(artifacts));
        LinkContext ctx = context(artifacts);
        assertThat(retargeter.recallCheckOrMint(caller(false), SRC, "greet", 0, callSite(), "gen", ctx))
                .isEmpty();
        ctx.flushDiagnosticBudgets();
        assertThat(ctx.diagnostics()).extracting(Diagnostic::code)
                .contains(JavaExtractionDiagnosticCodes.CALL_MISSING_FROM_GRAPH)
                .doesNotContain(JavaExtractionDiagnosticCodes.CALL_MINTED);
    }

    @Test
    void trueExternalTargetIsSilentNotMinted() {
        // FR-017: a true-external owner (not indexed, not a project package) → no mint, NO diagnostic flood.
        List<Artifact> artifacts = List.of(type("com.ex.Base"), method("com.ex.Base", "greet"));
        CallSiteRetargeter retargeter = new CallSiteRetargeter(bytecode("java.util.List"),
                JavaCallProjectIndex.from(artifacts));
        LinkContext ctx = context(artifacts);
        assertThat(retargeter.recallCheckOrMint(caller(false), SRC, "greet", 0, callSite(), "gen", ctx))
                .isEmpty();
        ctx.flushDiagnosticBudgets();
        assertThat(ctx.diagnostics()).extracting(Diagnostic::code)
                .doesNotContain(JavaExtractionDiagnosticCodes.CALL_MINTED,
                        JavaExtractionDiagnosticCodes.CALL_MISSING_FROM_GRAPH);
    }

    @Test
    void rangelessCallNodeIsRefusedNotMinted() {
        // FR-006: a call node with no parser range would force :L0/HEURISTIC evidence — refuse to mint.
        List<Artifact> artifacts = List.of(type("com.ex.Base"), method("com.ex.Base", "greet"));
        CallSiteRetargeter retargeter = new CallSiteRetargeter(bytecode("com.ex.Base"),
                JavaCallProjectIndex.from(artifacts));
        LinkContext ctx = context(artifacts);
        assertThat(retargeter.recallCheckOrMint(caller(false), SRC, "greet", 0, rangelessCallSite(), "gen",
                ctx)).isEmpty();
        ctx.flushDiagnosticBudgets();
        assertThat(ctx.diagnostics()).extracting(Diagnostic::code)
                .contains(JavaExtractionDiagnosticCodes.CALL_MISSING_FROM_GRAPH)
                .doesNotContain(JavaExtractionDiagnosticCodes.CALL_MINTED);
    }

    @Test
    void emptyEnricherResultMintsNothingAndIsSilentFromThisLane() {
        // Stale/ambiguous/no-bytecode → enricher returns empty (and emits its own codes elsewhere).
        List<Artifact> artifacts = List.of(type("com.ex.Base"), method("com.ex.Base", "greet"));
        CallSiteRetargeter retargeter = new CallSiteRetargeter(new FakeEnricher(null),
                JavaCallProjectIndex.from(artifacts));
        LinkContext ctx = context(artifacts);
        assertThat(retargeter.recallCheckOrMint(caller(false), SRC, "greet", 0, callSite(), "gen", ctx))
                .isEmpty();
        ctx.flushDiagnosticBudgets();
        assertThat(ctx.diagnostics()).extracting(Diagnostic::code)
                .doesNotContain(JavaExtractionDiagnosticCodes.CALL_MINTED,
                        JavaExtractionDiagnosticCodes.CALL_MISSING_FROM_GRAPH);
    }

    /** A programmatically-built node carries no parser range (FR-006 refuse path). */
    private JavaCallEvidenceFactory.CallSite rangelessCallSite() {
        Expression node = new com.github.javaparser.ast.expr.MethodCallExpr(
                new com.github.javaparser.ast.expr.NameExpr("a"), "greet");
        return new JavaCallEvidenceFactory.CallSite(node, "com/ex/Caller.java", "a.greet()");
    }

    private static FakeEnricher bytecode(String owner) {
        return new FakeEnricher(bytecodeFacts(owner));
    }
}
