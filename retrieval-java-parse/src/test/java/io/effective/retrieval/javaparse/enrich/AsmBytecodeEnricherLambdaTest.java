package io.effective.retrieval.javaparse.enrich;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.javaparse.spi.CalleeSignature;
import io.effective.retrieval.javaparse.spi.CallerQuery;
import io.effective.retrieval.javaparse.spi.LambdaCallFacts;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 246 (Phase 3b, FR-001/FR-002/FR-012): {@link AsmBytecodeEnricher#lambdaCallsFrom} records the
 * regular invokes made INSIDE {@code lambda$<enclosing>$<n>} synthetic methods over REAL compiled bytecode,
 * keyed by the lexically-enclosing source member. Asserts: a lambda-body project call is recorded under the
 * enclosing method; a constructor-body lambda records under {@code <init>}; a static-initializer lambda is
 * NOT recorded; box/external invokes ARE recorded (owner JDK — the plugin filters them); a {@code super::}
 * synthetic bridge body's {@code super.m()} invoke IS recorded; and the enclosing method's regular
 * {@code callsFrom} is byte-identical to a no-lambda baseline (the lambda recording is additive).
 */
class AsmBytecodeEnricherLambdaTest {

    private static final BytecodeFixtures.Source HELPER = new BytecodeFixtures.Source(
            "com.ex.Helper",
            "package com.ex; public class Helper { public void ping(String s) {} }");

    private static final BytecodeFixtures.Source LAMBDAS = new BytecodeFixtures.Source(
            "com.ex.Lambdas",
            """
            package com.ex;
            import java.util.List;
            public class Lambdas {
                private final Helper helper = new Helper();
                void withLambda(List<String> items) {
                    directCall();                       // regular body invoke → callsFrom (NOT a lambda invoke)
                    items.forEach(s -> helper.ping(s)); // lambda$withLambda$0 → Helper.ping(String)
                }
                Lambdas() {
                    Runnable r = () -> register();      // lambda$new$0 → Lambdas.register() (constructor enclosing)
                    r.run();
                }
                void boxing(List<Integer> nums) {
                    nums.forEach(n -> consume(n + 1));  // lambda$boxing$0 → Integer.intValue() + Lambdas.consume(int)
                }
                void external(List<String> items) {
                    items.forEach(s -> s.trim());       // lambda$external$0 → String.trim() (external only)
                }
                static {
                    Runnable r = () -> staticSink();     // lambda$static$0 → NOT recorded (no real enclosing)
                    r.run();
                }
                void directCall() {}
                void register() {}
                void consume(int v) {}
                static void staticSink() {}
            }
            """);

    private static final BytecodeFixtures.Source BASE = new BytecodeFixtures.Source(
            "com.ex.Base",
            "package com.ex; public class Base { public void greet() {} }");

    private static final BytecodeFixtures.Source SUB = new BytecodeFixtures.Source(
            "com.ex.Sub",
            """
            package com.ex;
            public class Sub extends Base {
                Runnable make() { return super::greet; } // super:: desugars to a synthetic lambda$make$0 bridge
            }
            """);

    private AsmBytecodeEnricher enricher(Path dir) throws IOException {
        BytecodeFixtures.compile(dir, dir.resolve("target/classes"), List.of(HELPER, LAMBDAS, BASE, SUB));
        return AsmBytecodeEnricher.forRun(BytecodeFixtures.context(dir, new ArrayList<Diagnostic>()));
    }

    @Test
    void recordsLambdaBodyProjectCallUnderEnclosingMethod(@TempDir Path dir) throws IOException {
        // The arity in CallerQuery is ignored for the lambda lane (name-keyed); pass the real method arity.
        assertThat(enricher(dir).lambdaCallsFrom(new CallerQuery("com.ex.Lambdas", "withLambda", 1)))
                .containsExactly(new LambdaCallFacts("ping", 1, "com.ex.Helper", "(Ljava/lang/String;)V"));
    }

    @Test
    void recordsConstructorBodyLambdaUnderInit(@TempDir Path dir) throws IOException {
        assertThat(enricher(dir).lambdaCallsFrom(new CallerQuery("com.ex.Lambdas", "<init>", 0)))
                .containsExactly(new LambdaCallFacts("register", 0, "com.ex.Lambdas", "()V"));
    }

    @Test
    void recordsBoxingAndProjectInvokesForPluginToFilter(@TempDir Path dir) throws IOException {
        // Both the external autobox (Integer.intValue) and the project call (consume) are recorded; the PLUGIN
        // filters the external one via declaringMethod. Sorted by (name, arity, owner, descriptor).
        assertThat(enricher(dir).lambdaCallsFrom(new CallerQuery("com.ex.Lambdas", "boxing", 1)))
                .containsExactly(
                        new LambdaCallFacts("consume", 1, "com.ex.Lambdas", "(I)V"),
                        new LambdaCallFacts("intValue", 0, "java.lang.Integer", "()I"));
    }

    @Test
    void recordsExternalLambdaInvokeForPluginToFilter(@TempDir Path dir) throws IOException {
        assertThat(enricher(dir).lambdaCallsFrom(new CallerQuery("com.ex.Lambdas", "external", 1)))
                .containsExactly(new LambdaCallFacts("trim", 0, "java.lang.String", "()Ljava/lang/String;"));
    }

    @Test
    void doesNotRecordStaticInitializerLambda(@TempDir Path dir) throws IOException {
        // lambda$static$0 → lambdaEnclosingName returns null → not recorded under any real enclosing key.
        AsmBytecodeEnricher enricher = enricher(dir);
        assertThat(enricher.lambdaCallsFrom(new CallerQuery("com.ex.Lambdas", "static", 0))).isEmpty();
        assertThat(enricher.lambdaCallsFrom(new CallerQuery("com.ex.Lambdas", "<clinit>", 0))).isEmpty();
    }

    @Test
    void recordsSuperBridgeBodyInvoke(@TempDir Path dir) throws IOException {
        // super::greet desugars to a synthetic lambda$make$0 bridge whose body invokes Base.greet() — recovered
        // for the lambda lane (the plugin will leave it unanchored since there is no MethodCallExpr; FR-010).
        assertThat(enricher(dir).lambdaCallsFrom(new CallerQuery("com.ex.Sub", "make", 0)))
                .containsExactly(new LambdaCallFacts("greet", 0, "com.ex.Base", "()V"));
    }

    @Test
    void enclosingMethodRegularCallsFromIsUnchangedByLambdaRecording(@TempDir Path dir) throws IOException {
        // FR-012 at the ASM layer: withLambda's regular invokes (directCall, forEach) are recorded in byCallee
        // exactly as before; the lambda-body ping() invoke is NOT visible to callsFrom.
        List<CalleeSignature> regular =
                enricher(dir).callsFrom(new CallerQuery("com.ex.Lambdas", "withLambda", 1));
        assertThat(regular).containsExactly(
                new CalleeSignature("directCall", 0),
                new CalleeSignature("forEach", 1));
        assertThat(regular).doesNotContain(new CalleeSignature("ping", 1));
    }
}
