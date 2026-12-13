package io.effective.retrieval.plugin.java;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.javaparse.spi.CallQuery;
import io.effective.retrieval.javaparse.spi.CallerQuery;
import io.effective.retrieval.javaparse.spi.EnricherContext;
import io.effective.retrieval.javaparse.spi.EnricherId;
import io.effective.retrieval.javaparse.spi.JavaSemanticEnricher;
import io.effective.retrieval.javaparse.spi.MethodFacts;
import io.effective.retrieval.javaparse.spi.MethodReferenceFacts;
import io.effective.retrieval.javaparse.spi.TypeFacts;
import io.effective.retrieval.javaparse.spi.TypeQuery;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/**
 * Feature 245 (FR-007/FR-009): the NODE-FREE method-reference resolution half in isolation —
 * {@code CallSiteRetargeter.resolveMethodReferenceTarget} (direct {@code declaringMethod}, no bucket; project
 * vs external vs unmapped) and the {@code methodReferencesFrom} enumeration passthrough (synthetic skip). The
 * AST anchoring, bidirectional gate, dedup, and silence are exercised end-to-end in
 * {@link MethodReferenceMintIntegrationTest}.
 */
class MethodReferenceMintTest {

    /** A fake enricher returning a fixed method-ref enumeration (and nothing else). */
    private static final class FakeEnricher implements JavaSemanticEnricher {
        private final List<MethodReferenceFacts> methodRefs;

        FakeEnricher(List<MethodReferenceFacts> methodRefs) {
            this.methodRefs = methodRefs;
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

        @Override public List<MethodReferenceFacts> methodReferencesFrom(CallerQuery query) {
            return methodRefs;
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

    private static MethodReferenceFacts ref(String owner, String name) {
        return new MethodReferenceFacts(name, 0, owner, "()V");
    }

    private CallSiteRetargeter.CallerIdentity caller(boolean synthetic) {
        return new CallSiteRetargeter.CallerIdentity("com.ex.Caller", "run", 0, synthetic);
    }

    private CallSiteRetargeter retargeter(List<Artifact> artifacts, List<MethodReferenceFacts> methodRefs) {
        return new CallSiteRetargeter(new FakeEnricher(methodRefs), JavaCallProjectIndex.from(artifacts));
    }

    @Test
    void resolvesProjectMethodReferenceToArtifactDirectly() {
        List<Artifact> artifacts = List.of(type("com.ex.Helper"), method("com.ex.Helper", "ping"));
        CallSiteRetargeter retargeter = retargeter(artifacts, List.of());

        Optional<CallSiteRetargeter.BroadTarget> target =
                retargeter.resolveMethodReferenceTarget(ref("com.ex.Helper", "ping"));

        assertThat(target).isPresent();
        assertThat(target.get().targetId()).isEqualTo("java.method:com.ex.Helper#ping()");
        assertThat(target.get().reason()).contains("method-reference");
    }

    @Test
    void emptyWhenExternalOwner() {
        List<Artifact> artifacts = List.of(type("com.ex.Helper"), method("com.ex.Helper", "ping"));
        CallSiteRetargeter retargeter = retargeter(artifacts, List.of());
        assertThat(retargeter.resolveMethodReferenceTarget(ref("java.lang.String", "length"))).isEmpty();
    }

    @Test
    void emptyWhenProjectLookingButUnmapped() {
        // Owner is a project type but no matching method artifact → empty, NO missing-from-graph (FR-011).
        List<Artifact> artifacts = List.of(type("com.ex.Helper"));
        CallSiteRetargeter retargeter = retargeter(artifacts, List.of());
        assertThat(retargeter.resolveMethodReferenceTarget(ref("com.ex.Helper", "ping"))).isEmpty();
    }

    @Test
    void methodReferencesFromPassesThroughForRealCaller() {
        List<MethodReferenceFacts> refs = List.of(ref("com.ex.Helper", "ping"), ref("com.ex.Helper", "pong"));
        CallSiteRetargeter retargeter = retargeter(List.of(), refs);
        assertThat(retargeter.methodReferencesFrom(caller(false))).containsExactlyElementsOf(refs);
    }

    @Test
    void methodReferencesFromIsEmptyForSyntheticCaller() {
        CallSiteRetargeter retargeter = retargeter(List.of(), List.of(ref("com.ex.Helper", "ping")));
        assertThat(retargeter.methodReferencesFrom(caller(true))).isEmpty();
    }
}
