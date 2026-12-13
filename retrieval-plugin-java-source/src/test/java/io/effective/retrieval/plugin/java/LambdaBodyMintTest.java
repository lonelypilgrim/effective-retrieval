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
import io.effective.retrieval.javaparse.spi.LambdaCallFacts;
import io.effective.retrieval.javaparse.spi.MethodFacts;
import io.effective.retrieval.javaparse.spi.TypeFacts;
import io.effective.retrieval.javaparse.spi.TypeQuery;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/**
 * Feature 246 (FR-003/FR-013): the NODE-FREE lambda-body resolution half in isolation —
 * {@code CallSiteRetargeter.resolveLambdaTarget} (direct {@code declaringMethod}, no bucket; project vs
 * external vs unmapped) and the {@code lambdaCallsFrom} enumeration passthrough. The AST anchoring, the
 * single-node + target-side gates, attribution, dedup, and silence are exercised end-to-end in
 * {@link LambdaBodyMintIntegrationTest}.
 */
class LambdaBodyMintTest {

    /** A fake enricher returning a fixed lambda-body enumeration (and nothing else). */
    private static final class FakeEnricher implements JavaSemanticEnricher {
        private final List<LambdaCallFacts> lambdaCalls;

        FakeEnricher(List<LambdaCallFacts> lambdaCalls) {
            this.lambdaCalls = lambdaCalls;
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

        @Override public List<LambdaCallFacts> lambdaCallsFrom(CallerQuery query) {
            return lambdaCalls;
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

    private static LambdaCallFacts call(String owner, String name) {
        return new LambdaCallFacts(name, 0, owner, "()V");
    }

    private CallSiteRetargeter retargeter(List<Artifact> artifacts, List<LambdaCallFacts> lambdaCalls) {
        return new CallSiteRetargeter(new FakeEnricher(lambdaCalls), JavaCallProjectIndex.from(artifacts));
    }

    @Test
    void resolvesProjectLambdaCallToArtifactDirectly() {
        List<Artifact> artifacts = List.of(type("com.ex.Helper"), method("com.ex.Helper", "ping"));
        CallSiteRetargeter retargeter = retargeter(artifacts, List.of());

        Optional<CallSiteRetargeter.BroadTarget> target =
                retargeter.resolveLambdaTarget(call("com.ex.Helper", "ping"));

        assertThat(target).isPresent();
        assertThat(target.get().targetId()).isEqualTo("java.method:com.ex.Helper#ping()");
        assertThat(target.get().reason()).contains("lambda-body");
    }

    @Test
    void emptyWhenExternalOwner() {
        List<Artifact> artifacts = List.of(type("com.ex.Helper"), method("com.ex.Helper", "ping"));
        CallSiteRetargeter retargeter = retargeter(artifacts, List.of());
        assertThat(retargeter.resolveLambdaTarget(call("java.lang.String", "trim"))).isEmpty();
    }

    @Test
    void emptyWhenProjectLookingButUnmapped() {
        // Owner is a project type but no matching method artifact → empty, NO missing-from-graph (FR-008).
        List<Artifact> artifacts = List.of(type("com.ex.Helper"));
        CallSiteRetargeter retargeter = retargeter(artifacts, List.of());
        assertThat(retargeter.resolveLambdaTarget(call("com.ex.Helper", "ping"))).isEmpty();
    }

    @Test
    void lambdaCallsFromPassesThroughEnumeration() {
        List<LambdaCallFacts> calls = List.of(call("com.ex.Helper", "ping"), call("com.ex.Helper", "pong"));
        CallSiteRetargeter retargeter = retargeter(List.of(), calls);
        // Unlike methodReferencesFrom/callsFrom, the lambda enumeration does NOT skip on synthetic — the
        // enclosing identity the pass passes is the REAL method; the flag value is irrelevant here.
        assertThat(retargeter.lambdaCallsFrom(
                new CallSiteRetargeter.CallerIdentity("com.ex.Caller", "run", 0, false)))
                .containsExactlyElementsOf(calls);
    }

    @Test
    void lambdaCallsFromIsEmptyForNullCaller() {
        CallSiteRetargeter retargeter = retargeter(List.of(), List.of(call("com.ex.Helper", "ping")));
        assertThat(retargeter.lambdaCallsFrom(null)).isEmpty();
    }
}
