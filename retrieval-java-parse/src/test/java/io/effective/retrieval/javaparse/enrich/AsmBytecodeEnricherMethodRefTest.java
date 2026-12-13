package io.effective.retrieval.javaparse.enrich;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.javaparse.spi.CallerQuery;
import io.effective.retrieval.javaparse.spi.MethodReferenceFacts;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 245 (Phase 3a, FR-001/FR-003/FR-005): {@link AsmBytecodeEnricher#methodReferencesFrom} decodes
 * method references from {@code invokedynamic} {@code LambdaMetafactory} bootstraps (the {@code implMethod}
 * handle) over REAL compiled bytecode. Asserts: bound/unbound/static refs decode to the exact owner + name +
 * impl descriptor (arity from the impl descriptor, NOT the SAM); constructor refs ({@code Foo::new}) and
 * non-LambdaMetafactory indy (string concat) are NOT recorded; serializable refs ({@code altMetafactory})
 * decode identically; external refs are recorded (the plugin filters them to project-local).
 */
class AsmBytecodeEnricherMethodRefTest {

    private static final BytecodeFixtures.Source HELPER = new BytecodeFixtures.Source(
            "com.ex.Helper",
            "package com.ex; public class Helper { void ping() {} static Helper create() { return new Helper(); } }");

    private static final BytecodeFixtures.Source REFS = new BytecodeFixtures.Source(
            "com.ex.Refs",
            """
            package com.ex;
            import java.io.Serializable;
            import java.util.List;
            import java.util.function.Function;
            import java.util.function.Supplier;
            public class Refs {
                interface SerSupplier extends Supplier<Helper>, Serializable {}
                void basic(List<Helper> items) {
                    items.forEach(Helper::ping);            // unbound instance ref → Helper.ping ()V (arity 0)
                    Runnable r = this::doWork;              // bound this:: ref → Refs.doWork ()V
                    Supplier<Helper> s = Helper::create;    // static ref → Helper.create ()LHelper;
                    r.run();
                    s.get();
                }
                void ctorRef() {
                    Supplier<Helper> s = Helper::new;       // constructor ref → SKIPPED
                    s.get();
                }
                String concat(String a) {
                    return "x" + a;                          // makeConcatWithConstants indy → NOT recorded
                }
                void external() {
                    Function<String, Integer> f = String::length; // external → recorded, owner java.lang.String
                    f.apply("");
                }
                void altMeta() {
                    SerSupplier s = Helper::create;          // serializable → altMetafactory → recorded
                    s.get();
                }
                void doWork() {}
            }
            """);

    private AsmBytecodeEnricher enricher(Path dir) throws IOException {
        BytecodeFixtures.compile(dir, dir.resolve("target/classes"), List.of(HELPER, REFS));
        return AsmBytecodeEnricher.forRun(BytecodeFixtures.context(dir, new ArrayList<Diagnostic>()));
    }

    @Test
    void decodesBoundUnboundAndStaticMethodReferences(@TempDir Path dir) throws IOException {
        List<MethodReferenceFacts> facts = enricher(dir)
                .methodReferencesFrom(new CallerQuery("com.ex.Refs", "basic", 1));
        assertThat(facts).containsExactly(
                new MethodReferenceFacts("create", 0, "com.ex.Helper", "()Lcom/ex/Helper;"),
                new MethodReferenceFacts("doWork", 0, "com.ex.Refs", "()V"),
                new MethodReferenceFacts("ping", 0, "com.ex.Helper", "()V"));
    }

    @Test
    void skipsConstructorReference(@TempDir Path dir) throws IOException {
        // Foo::new compiles to an implMethod handle with H_NEWINVOKESPECIAL / name <init> → not recorded.
        assertThat(enricher(dir).methodReferencesFrom(new CallerQuery("com.ex.Refs", "ctorRef", 0))).isEmpty();
    }

    @Test
    void ignoresNonLambdaMetafactoryInvokeDynamic(@TempDir Path dir) throws IOException {
        // String concatenation compiles to invokedynamic makeConcatWithConstants (StringConcatFactory) — its
        // bootstrap is NOT LambdaMetafactory, so nothing is recorded (the primary noise filter).
        assertThat(enricher(dir).methodReferencesFrom(new CallerQuery("com.ex.Refs", "concat", 1))).isEmpty();
    }

    @Test
    void recordsExternalTargetForPluginToFilter(@TempDir Path dir) throws IOException {
        // String::length is a LambdaMetafactory method ref; the enricher records it (owner external); the
        // PLUGIN resolves it to no project artifact and stays silent.
        assertThat(enricher(dir).methodReferencesFrom(new CallerQuery("com.ex.Refs", "external", 0)))
                .containsExactly(new MethodReferenceFacts("length", 0, "java.lang.String", "()I"));
    }

    @Test
    void decodesAltMetafactorySerializableReferenceIdentically(@TempDir Path dir) throws IOException {
        // A method ref to a Serializable functional interface uses altMetafactory; the implMethod is still
        // bootstrap arg index 1 → decoded identically.
        assertThat(enricher(dir).methodReferencesFrom(new CallerQuery("com.ex.Refs", "altMeta", 0)))
                .containsExactly(new MethodReferenceFacts("create", 0, "com.ex.Helper", "()Lcom/ex/Helper;"));
    }
}
