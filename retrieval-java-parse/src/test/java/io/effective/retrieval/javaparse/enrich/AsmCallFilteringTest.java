package io.effective.retrieval.javaparse.enrich;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.javaparse.spi.CallSiteQuery;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 242 (FR-005, D6): the combined ASM pass records invokes only from REAL source methods. Synthetic
 * lambda-desugared methods ({@code lambda$…}) and static initializers ({@code <clinit>}) are never callers,
 * and calls made from inside those bodies do not leak into the enclosing method's bucket — so they can never
 * drive a retarget. A direct call from a normal method is still recorded (positive control).
 */
class AsmCallFilteringTest {

    private static final BytecodeFixtures.Source FILTERED = new BytecodeFixtures.Source(
            "com.ex.Filtered",
            """
            package com.ex;
            import java.util.List;
            public class Filtered {
                static final String C;
                static { C = compute(); }
                static String compute() { return "x"; }
                void direct() { sink("d"); }
                void viaLambda(List<String> xs) { xs.forEach(s -> sink(s)); }
                void sink(String s) {}
            }
            """);

    private AsmBytecodeEnricher enricher(Path dir) throws IOException {
        BytecodeFixtures.compile(dir, dir.resolve("target/classes"), List.of(FILTERED));
        return AsmBytecodeEnricher.forRun(BytecodeFixtures.context(dir, new ArrayList<Diagnostic>()));
    }

    @Test
    void directMethodCallIsRecorded(@TempDir Path dir) throws IOException {
        // Positive control: a normal method's direct invoke is in its bucket.
        assertThat(enricher(dir).resolveCallSite(new CallSiteQuery("com.ex.Filtered", "direct", 0, "sink", 1)))
                .isPresent();
    }

    @Test
    void lambdaBodyCallDoesNotLeakIntoEnclosingMethodBucket(@TempDir Path dir) throws IOException {
        // viaLambda() itself never invokes sink (the lambda body does, in a synthetic lambda$ method).
        assertThat(enricher(dir).resolveCallSite(new CallSiteQuery("com.ex.Filtered", "viaLambda", 1, "sink", 1)))
                .isEmpty();
    }

    @Test
    void syntheticLambdaMethodIsNotACaller(@TempDir Path dir) throws IOException {
        // The compiler-generated lambda$viaLambda$0 method is filtered → it is not a caller key at all.
        AsmBytecodeEnricher enricher = enricher(dir);
        assertThat(enricher.resolveCallSite(new CallSiteQuery("com.ex.Filtered", "lambda$viaLambda$0", 1, "sink", 1)))
                .isEmpty();
    }

    @Test
    void staticInitializerIsNotACaller(@TempDir Path dir) throws IOException {
        // <clinit> calls compute(), but <clinit> is filtered → not a caller key.
        assertThat(enricher(dir).resolveCallSite(new CallSiteQuery("com.ex.Filtered", "<clinit>", 0, "compute", 0)))
                .isEmpty();
    }

    private static final BytecodeFixtures.Source METHOD_REF = new BytecodeFixtures.Source(
            "com.ex.RefUser",
            """
            package com.ex;
            import java.util.List;
            public class RefUser {
                void run(List<String> xs) { sink("d"); xs.forEach(this::sink); }
                void sink(String s) {}
            }
            """);

    @Test
    void methodReferenceDoesNotCreateASpuriousBucketButDirectCallIsRecorded(@TempDir Path dir)
            throws IOException {
        // The `this::sink` method reference desugars to invokedynamic (not visitMethodInsn) → no bucket for
        // it; but the SAME method's DIRECT sink("d") invoke is still recorded.
        BytecodeFixtures.compile(dir, dir.resolve("target/classes"), List.of(METHOD_REF));
        AsmBytecodeEnricher enricher = AsmBytecodeEnricher.forRun(
                BytecodeFixtures.context(dir, new ArrayList<Diagnostic>()));
        // run() directly calls sink("d") → recorded; the method-ref does not add a second distinct target,
        // so the bucket stays a clean single target (no ambiguity from the invokedynamic).
        assertThat(enricher.resolveCallSite(new CallSiteQuery("com.ex.RefUser", "run", 1, "sink", 1)))
                .isPresent();
    }

    private static final BytecodeFixtures.Source MULTI = new BytecodeFixtures.Source(
            "com.ex.Multi",
            """
            package com.ex;
            public class Multi {
                void run() { a(); b(); }
                void a() {}
                void b() {}
            }
            """);

    @Test
    void distinctCalleesInOneCallerEachResolveIndependently(@TempDir Path dir) throws IOException {
        BytecodeFixtures.compile(dir, dir.resolve("target/classes"), List.of(MULTI));
        AsmBytecodeEnricher enricher = AsmBytecodeEnricher.forRun(
                BytecodeFixtures.context(dir, new ArrayList<Diagnostic>()));
        assertThat(enricher.resolveCallSite(new CallSiteQuery("com.ex.Multi", "run", 0, "a", 0)))
                .isPresent();
        assertThat(enricher.resolveCallSite(new CallSiteQuery("com.ex.Multi", "run", 0, "b", 0)))
                .isPresent();
    }
}
