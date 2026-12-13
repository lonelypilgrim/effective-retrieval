package io.effective.retrieval.plugin.java;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.javaparse.spi.CalleeSignature;
import io.effective.retrieval.javaparse.spi.CallQuery;
import io.effective.retrieval.javaparse.spi.CallSiteQuery;
import io.effective.retrieval.javaparse.spi.CallTargetFacts;
import io.effective.retrieval.javaparse.spi.CallerQuery;
import io.effective.retrieval.javaparse.spi.EnricherContext;
import io.effective.retrieval.javaparse.spi.EnricherId;
import io.effective.retrieval.javaparse.spi.EnricherProvenance;
import io.effective.retrieval.javaparse.spi.JavaSemanticEnricher;
import io.effective.retrieval.javaparse.spi.MethodFacts;
import io.effective.retrieval.javaparse.spi.TypeFacts;
import io.effective.retrieval.javaparse.spi.TypeQuery;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/**
 * Feature 244 (FR-001/FR-004, plan-critique C3): the NODE-FREE broad-resolution half in isolation —
 * {@code CallSiteRetargeter.resolveBroadTarget} (single project target / {@code <init>} skip / synthetic skip /
 * external-empty / unmapped-empty) and the {@code callsFrom} enumeration passthrough. The AST-anchoring,
 * single-unconsumed-node gate, dedup, and silence are exercised end-to-end in {@link CallSiteRetargetIntegrationTest}.
 */
class BroadCallMintTest {

    /** A fake enricher with configurable per-callee resolution + a fixed enumeration. */
    private static final class FakeEnricher implements JavaSemanticEnricher {
        private final Map<String, CallTargetFacts> byCallee;
        private final List<CalleeSignature> signatures;

        FakeEnricher(Map<String, CallTargetFacts> byCallee, List<CalleeSignature> signatures) {
            this.byCallee = byCallee;
            this.signatures = signatures;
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
            return Optional.ofNullable(byCallee.get(query.calleeName()));
        }

        @Override public List<CalleeSignature> callsFrom(CallerQuery query) {
            return signatures;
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

    private static CallTargetFacts facts(String owner) {
        return new CallTargetFacts(owner, "()V", EnricherProvenance.bytecode("/out/Caller.class", false),
                Confidence.INFERRED);
    }

    private CallSiteRetargeter.CallerIdentity caller(boolean synthetic) {
        return new CallSiteRetargeter.CallerIdentity("com.ex.Caller", "run", 0, synthetic);
    }

    private CallSiteRetargeter retargeter(List<Artifact> artifacts, Map<String, CallTargetFacts> byCallee,
            List<CalleeSignature> signatures) {
        return new CallSiteRetargeter(new FakeEnricher(byCallee, signatures), JavaCallProjectIndex.from(artifacts));
    }

    @Test
    void resolvesSingleProjectTargetToArtifact() {
        List<Artifact> artifacts = List.of(type("com.ex.Base"), method("com.ex.Base", "greet"));
        CallSiteRetargeter retargeter = retargeter(artifacts, Map.of("greet", facts("com.ex.Base")), List.of());

        Optional<CallSiteRetargeter.BroadTarget> target = retargeter.resolveBroadTarget(caller(false), "greet", 0);

        assertThat(target).isPresent();
        assertThat(target.get().targetId()).isEqualTo("java.method:com.ex.Base#greet()");
        assertThat(target.get().reason()).contains("bytecode ground truth");
    }

    @Test
    void skipsConstructorCallees() {
        List<Artifact> artifacts = List.of(type("com.ex.Base"), method("com.ex.Base", "greet"));
        CallSiteRetargeter retargeter = retargeter(artifacts, Map.of("<init>", facts("com.ex.Base")), List.of());
        assertThat(retargeter.resolveBroadTarget(caller(false), "<init>", 0)).isEmpty();
    }

    @Test
    void skipsSyntheticCaller() {
        List<Artifact> artifacts = List.of(type("com.ex.Base"), method("com.ex.Base", "greet"));
        CallSiteRetargeter retargeter = retargeter(artifacts, Map.of("greet", facts("com.ex.Base")), List.of());
        assertThat(retargeter.resolveBroadTarget(caller(true), "greet", 0)).isEmpty();
    }

    @Test
    void emptyWhenEnricherResolvesNothing() {
        // Stale / ambiguous / external / no-bytecode → enricher returns empty → no broad target.
        List<Artifact> artifacts = List.of(type("com.ex.Base"), method("com.ex.Base", "greet"));
        CallSiteRetargeter retargeter = retargeter(artifacts, Map.of(), List.of());
        assertThat(retargeter.resolveBroadTarget(caller(false), "greet", 0)).isEmpty();
    }

    @Test
    void emptyWhenProjectLookingButUnmapped() {
        // Bytecode owner is a project type but no greet() method artifact exists → no target, NO residual code here
        // (the broad lane emits none; FR-009/H1). resolveBroadTarget simply returns empty.
        List<Artifact> artifacts = List.of(type("com.ex.Base"));
        CallSiteRetargeter retargeter = retargeter(artifacts, Map.of("greet", facts("com.ex.Base")), List.of());
        assertThat(retargeter.resolveBroadTarget(caller(false), "greet", 0)).isEmpty();
    }

    @Test
    void emptyWhenTrueExternalOwner() {
        List<Artifact> artifacts = List.of(type("com.ex.Base"), method("com.ex.Base", "greet"));
        CallSiteRetargeter retargeter = retargeter(artifacts, Map.of("greet", facts("java.util.List")), List.of());
        assertThat(retargeter.resolveBroadTarget(caller(false), "greet", 0)).isEmpty();
    }

    @Test
    void callsFromPassesThroughEnumerationForRealCaller() {
        List<CalleeSignature> sigs = List.of(new CalleeSignature("greet", 0), new CalleeSignature("zap", 1));
        CallSiteRetargeter retargeter = retargeter(List.of(), Map.of(), sigs);
        assertThat(retargeter.callsFrom(caller(false))).containsExactly(
                new CalleeSignature("greet", 0), new CalleeSignature("zap", 1));
    }

    @Test
    void callsFromIsEmptyForSyntheticCaller() {
        List<CalleeSignature> sigs = List.of(new CalleeSignature("greet", 0));
        CallSiteRetargeter retargeter = retargeter(List.of(), Map.of(), sigs);
        assertThat(retargeter.callsFrom(caller(true))).isEmpty();
    }
}
