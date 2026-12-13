package io.effective.retrieval.javaparse.enrich;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.javaparse.enrich.BytecodeCallIndex.Bucket;
import org.junit.jupiter.api.Test;

/**
 * Feature 242 (D4/D7/D11): the per-run bytecode call index — caller-scoped buckets, the unique-vs-ambiguous
 * distinction the retarget gate depends on, FQN normalization on insert, and staleness propagation.
 */
class BytecodeCallIndexTest {

    @Test
    void callerAndCalleeKeysAreCanonicalAndStable() {
        assertThat(BytecodeCallIndex.callerKey("com/ex/Outer$Inner", "m", 2))
                .isEqualTo("com.ex.Outer.Inner#m#2");
        assertThat(BytecodeCallIndex.calleeKey("foo", 1)).isEqualTo("foo#1");
    }

    @Test
    void singleTargetBucketIsResolvableAndCanonicalizesOwner() {
        BytecodeCallIndex.Builder builder = new BytecodeCallIndex.Builder();
        builder.addCall("com.ex.Caller#run#0", "/out/Caller.class", false, "greet", 0,
                "com/ex/Base", "()V");
        BytecodeCallIndex index = builder.build();

        Bucket bucket = index.bucket("com.ex.Caller#run#0", "greet", 0).orElseThrow();
        assertThat(bucket.targets()).hasSize(1);
        BytecodeCallIndex.ResolvedTarget target = bucket.targets().iterator().next();
        assertThat(target.ownerFqn()).isEqualTo("com.ex.Base"); // normalized from internal name
        assertThat(target.descriptor()).isEqualTo("()V");
        assertThat(bucket.stale()).isFalse();
        assertThat(bucket.bytecodePath()).isEqualTo("/out/Caller.class");
    }

    @Test
    void multipleDistinctTargetsInOneBucketAreAmbiguous() {
        BytecodeCallIndex.Builder builder = new BytecodeCallIndex.Builder();
        builder.addCall("com.ex.C#run#0", "/out/C.class", false, "foo", 1, "com/ex/Api", "(Ljava/lang/String;)V");
        builder.addCall("com.ex.C#run#0", "/out/C.class", false, "foo", 1, "com/ex/Api", "(Ljava/lang/Integer;)V");
        Bucket bucket = builder.build().bucket("com.ex.C#run#0", "foo", 1).orElseThrow();
        assertThat(bucket.targets()).hasSize(2);
    }

    @Test
    void identicalRepeatedInvokeCollapsesToOneTarget() {
        BytecodeCallIndex.Builder builder = new BytecodeCallIndex.Builder();
        builder.addCall("com.ex.C#run#0", "/out/C.class", false, "foo", 1, "com/ex/Api", "(Ljava/lang/String;)V");
        builder.addCall("com.ex.C#run#0", "/out/C.class", false, "foo", 1, "com/ex/Api", "(Ljava/lang/String;)V");
        Bucket bucket = builder.build().bucket("com.ex.C#run#0", "foo", 1).orElseThrow();
        assertThat(bucket.targets()).hasSize(1);
    }

    @Test
    void absentCallerOrCalleeYieldsEmptyBucket() {
        BytecodeCallIndex.Builder builder = new BytecodeCallIndex.Builder();
        builder.addCall("com.ex.C#run#0", "/out/C.class", false, "foo", 1, "com/ex/Api", "(I)V");
        BytecodeCallIndex index = builder.build();
        assertThat(index.bucket("com.ex.Absent#x#0", "foo", 1)).isEmpty();
        assertThat(index.bucket("com.ex.C#run#0", "bar", 1)).isEmpty();
        assertThat(index.bucket("com.ex.C#run#0", "foo", 2)).isEmpty();
    }

    @Test
    void staleFlagIsPropagatedToBucket() {
        BytecodeCallIndex.Builder builder = new BytecodeCallIndex.Builder();
        builder.addCall("com.ex.C#run#0", "/out/C.class", true, "foo", 0, "com/ex/D", "()V");
        assertThat(builder.build().bucket("com.ex.C#run#0", "foo", 0).orElseThrow().stale()).isTrue();
    }

    @Test
    void emptyIndexHasNoBuckets() {
        assertThat(BytecodeCallIndex.empty().isEmpty()).isTrue();
        assertThat(BytecodeCallIndex.empty().bucket("a#b#0", "c", 0)).isEmpty();
    }

    @Test
    void sameCalleeNameWithDifferentArityAreSeparateBuckets() {
        BytecodeCallIndex.Builder builder = new BytecodeCallIndex.Builder();
        builder.addCall("com.ex.C#run#0", "/out/C.class", false, "foo", 0, "com/ex/A", "()V");
        builder.addCall("com.ex.C#run#0", "/out/C.class", false, "foo", 1, "com/ex/A", "(I)V");
        BytecodeCallIndex index = builder.build();
        assertThat(index.bucket("com.ex.C#run#0", "foo", 0).orElseThrow().targets()).hasSize(1);
        assertThat(index.bucket("com.ex.C#run#0", "foo", 1).orElseThrow().targets()).hasSize(1);
    }

    // ---- Feature 244: callsFrom enumeration ----

    @Test
    void callsFromEnumeratesDistinctSignaturesSortedByNameThenArity() {
        BytecodeCallIndex.Builder builder = new BytecodeCallIndex.Builder();
        // Insert OUT of order to prove callsFrom imposes a total order (Map.copyOf does not preserve insertion).
        builder.addCall("com.ex.C#run#0", "/out/C.class", false, "zap", 1, "com/ex/A", "(I)V");
        builder.addCall("com.ex.C#run#0", "/out/C.class", false, "foo", 2, "com/ex/A", "(II)V");
        builder.addCall("com.ex.C#run#0", "/out/C.class", false, "foo", 0, "com/ex/A", "()V");
        builder.addCall("com.ex.C#run#0", "/out/C.class", false, "foo", 0, "com/ex/A", "()V"); // dup → one ref
        assertThat(builder.build().callsFrom("com.ex.C#run#0")).containsExactly(
                new BytecodeCallIndex.CalleeRef("foo", 0),
                new BytecodeCallIndex.CalleeRef("foo", 2),
                new BytecodeCallIndex.CalleeRef("zap", 1));
    }

    @Test
    void callsFromIsEmptyForAbsentCaller() {
        assertThat(BytecodeCallIndex.empty().callsFrom("a#b#0")).isEmpty();
    }

    @Test
    void callsFromIsEmptyForStaleCaller() {
        // FR-010/H2: source wins over stale bytecode — enumeration is empty so the broad pass skips the caller
        // WITHOUT a per-signature probe (no stale-diagnostic flood).
        BytecodeCallIndex.Builder builder = new BytecodeCallIndex.Builder();
        builder.addCall("com.ex.C#run#0", "/out/C.class", true, "foo", 0, "com/ex/A", "()V");
        BytecodeCallIndex index = builder.build();
        assertThat(index.callsFrom("com.ex.C#run#0")).isEmpty();
        assertThat(index.hasCaller("com.ex.C#run#0")).isTrue(); // present, just stale
    }

    @Test
    void hasCallerReflectsPresence() {
        BytecodeCallIndex.Builder builder = new BytecodeCallIndex.Builder();
        builder.addCall("com.ex.C#run#0", "/out/C.class", false, "foo", 0, "com/ex/A", "()V");
        BytecodeCallIndex index = builder.build();
        assertThat(index.hasCaller("com.ex.C#run#0")).isTrue();
        assertThat(index.hasCaller("com.ex.Absent#x#0")).isFalse();
    }

    // ---- Feature 245: method-reference target enumeration ----

    @Test
    void methodReferencesFromEnumeratesDistinctTargetsSortedByNameThenDescriptorThenKind() {
        BytecodeCallIndex.Builder builder = new BytecodeCallIndex.Builder();
        // Insert OUT of order; methodReferencesFrom must impose (name, descriptor, kind) order.
        builder.addMethodRef("com.ex.C#run#0", "/out/C.class", false, "com/ex/A", "ping", 0, "()V", 6);
        builder.addMethodRef("com.ex.C#run#0", "/out/C.class", false, "com/ex/A", "make", 0,
                "()Lcom/ex/A;", 6); // static
        builder.addMethodRef("com.ex.C#run#0", "/out/C.class", false, "com/ex/A", "ping", 0, "()V", 6); // dup
        builder.addMethodRef("com.ex.C#run#0", "/out/C.class", false, "com/ex/A", "make", 1, "(I)V", 5);
        // Sorted by (name, descriptor, kind): among the two "make" targets the descriptor "()Lcom/ex/A;"
        // precedes "(I)V" lexically (')' < 'I'), then "ping".
        assertThat(builder.build().methodReferencesFrom("com.ex.C#run#0")).containsExactly(
                new BytecodeCallIndex.MethodRefTarget("make", 0, "com.ex.A", "()Lcom/ex/A;", 6),
                new BytecodeCallIndex.MethodRefTarget("make", 1, "com.ex.A", "(I)V", 5),
                new BytecodeCallIndex.MethodRefTarget("ping", 0, "com.ex.A", "()V", 6));
    }

    @Test
    void methodReferencesFromCanonicalizesOwnerAndIsEmptyForAbsentCaller() {
        BytecodeCallIndex.Builder builder = new BytecodeCallIndex.Builder();
        builder.addMethodRef("com.ex.C#run#0", "/out/C.class", false, "com/ex/Outer$Inner", "m", 0, "()V", 6);
        BytecodeCallIndex index = builder.build();
        assertThat(index.methodReferencesFrom("com.ex.C#run#0").get(0).ownerFqn()).isEqualTo("com.ex.Outer.Inner");
        assertThat(index.methodReferencesFrom("com.ex.Absent#x#0")).isEmpty();
    }

    @Test
    void methodReferencesFromIsEmptyForStaleMethodRefOnlyCaller() {
        // M1: a caller with ONLY a method ref (addCall never called) still gets its stale flag via addMethodRef's
        // putIfAbsent, so source wins over stale bytecode (empty enumeration) and the caller is still present.
        BytecodeCallIndex.Builder builder = new BytecodeCallIndex.Builder();
        builder.addMethodRef("com.ex.C#run#0", "/out/C.class", true, "com/ex/A", "ping", 0, "()V", 6);
        BytecodeCallIndex index = builder.build();
        assertThat(index.methodReferencesFrom("com.ex.C#run#0")).isEmpty();
        assertThat(index.hasCaller("com.ex.C#run#0")).isFalse(); // method-ref-only caller is not in the call map
    }

    @Test
    void addMethodRefDoesNotPolluteByCalleeOrCallsFrom() {
        // FR-002/FR-016: a caller with BOTH a regular invoke and a method ref — the regular-invoke populations
        // (byCallee/bucket/callsFrom) are byte-identical to a regular-only baseline; the ref lives elsewhere.
        BytecodeCallIndex.Builder mixed = new BytecodeCallIndex.Builder();
        mixed.addCall("com.ex.C#run#0", "/out/C.class", false, "greet", 0, "com/ex/A", "()V");
        mixed.addMethodRef("com.ex.C#run#0", "/out/C.class", false, "com/ex/A", "ping", 0, "()V", 6);
        BytecodeCallIndex mixedIndex = mixed.build();

        BytecodeCallIndex.Builder regularOnly = new BytecodeCallIndex.Builder();
        regularOnly.addCall("com.ex.C#run#0", "/out/C.class", false, "greet", 0, "com/ex/A", "()V");
        BytecodeCallIndex baseline = regularOnly.build();

        assertThat(mixedIndex.callsFrom("com.ex.C#run#0")).isEqualTo(baseline.callsFrom("com.ex.C#run#0"));
        assertThat(mixedIndex.bucket("com.ex.C#run#0", "greet", 0).orElseThrow().targets())
                .isEqualTo(baseline.bucket("com.ex.C#run#0", "greet", 0).orElseThrow().targets());
        // The ref name is NOT visible to the regular-invoke enumeration.
        assertThat(mixedIndex.callsFrom("com.ex.C#run#0")).doesNotContain(new BytecodeCallIndex.CalleeRef("ping", 0));
        assertThat(mixedIndex.methodReferencesFrom("com.ex.C#run#0")).hasSize(1);
    }

    // ---- Feature 246: lambda-body invoke enumeration ----

    @Test
    void lambdaEnclosingKeyIsCanonicalAndNameOnly() {
        assertThat(BytecodeCallIndex.lambdaEnclosingKey("com/ex/Outer$Inner", "process"))
                .isEqualTo("com.ex.Outer.Inner#process");
    }

    @Test
    void lambdaCallsFromEnumeratesSortedByNameArityOwnerDescriptor() {
        BytecodeCallIndex.Builder builder = new BytecodeCallIndex.Builder();
        // Insert OUT of order to prove the accessor imposes a total (name, arity, owner, descriptor) order.
        builder.addLambdaCall("com.ex.C#run", "/out/C.class", false, "zap", 1, "com/ex/A", "(I)V");
        builder.addLambdaCall("com.ex.C#run", "/out/C.class", false, "foo", 0, "com/ex/B", "()V");
        builder.addLambdaCall("com.ex.C#run", "/out/C.class", false, "foo", 0, "com/ex/A", "()V");
        builder.addLambdaCall("com.ex.C#run", "/out/C.class", false, "foo", 0, "com/ex/A", "()V"); // dup → one
        assertThat(builder.build().lambdaCallsFrom("com.ex.C#run")).containsExactly(
                new BytecodeCallIndex.LambdaCallTarget("foo", 0, "com.ex.A", "()V"),
                new BytecodeCallIndex.LambdaCallTarget("foo", 0, "com.ex.B", "()V"),
                new BytecodeCallIndex.LambdaCallTarget("zap", 1, "com.ex.A", "(I)V"));
    }

    @Test
    void lambdaCallsFromCanonicalizesOwnerAndIsEmptyForAbsentEnclosing() {
        BytecodeCallIndex.Builder builder = new BytecodeCallIndex.Builder();
        builder.addLambdaCall("com.ex.C#run", "/out/C.class", false, "m", 0, "com/ex/Outer$Inner", "()V");
        BytecodeCallIndex index = builder.build();
        assertThat(index.lambdaCallsFrom("com.ex.C#run").get(0).ownerFqn()).isEqualTo("com.ex.Outer.Inner");
        assertThat(index.lambdaCallsFrom("com.ex.Absent#x")).isEmpty();
    }

    @Test
    void lambdaCallsFromIsEmptyForStaleEnclosing() {
        // FR-014: source wins over stale bytecode — the lambda enumeration is empty for a stale class.
        BytecodeCallIndex.Builder builder = new BytecodeCallIndex.Builder();
        builder.addLambdaCall("com.ex.C#run", "/out/C.class", true, "foo", 0, "com/ex/A", "()V");
        assertThat(builder.build().lambdaCallsFrom("com.ex.C#run")).isEmpty();
    }

    @Test
    void addLambdaCallDoesNotPerturbByCalleeOrMethodRefPopulations() {
        // FR-012: a caller with a regular invoke + a method ref + a lambda-body invoke — the regular-invoke
        // (callsFrom/bucket) and method-ref populations are byte-identical to a no-lambda baseline; the lambda
        // invoke lives ONLY in the separate lambda map keyed by the enclosing name.
        BytecodeCallIndex.Builder mixed = new BytecodeCallIndex.Builder();
        mixed.addCall("com.ex.C#run#0", "/out/C.class", false, "greet", 0, "com/ex/A", "()V");
        mixed.addMethodRef("com.ex.C#run#0", "/out/C.class", false, "com/ex/A", "ping", 0, "()V", 6);
        mixed.addLambdaCall("com.ex.C#run", "/out/C.class", false, "inLambda", 0, "com/ex/A", "()V");
        BytecodeCallIndex mixedIndex = mixed.build();

        BytecodeCallIndex.Builder noLambda = new BytecodeCallIndex.Builder();
        noLambda.addCall("com.ex.C#run#0", "/out/C.class", false, "greet", 0, "com/ex/A", "()V");
        noLambda.addMethodRef("com.ex.C#run#0", "/out/C.class", false, "com/ex/A", "ping", 0, "()V", 6);
        BytecodeCallIndex baseline = noLambda.build();

        assertThat(mixedIndex.callsFrom("com.ex.C#run#0")).isEqualTo(baseline.callsFrom("com.ex.C#run#0"));
        assertThat(mixedIndex.methodReferencesFrom("com.ex.C#run#0"))
                .isEqualTo(baseline.methodReferencesFrom("com.ex.C#run#0"));
        assertThat(mixedIndex.bucket("com.ex.C#run#0", "greet", 0).orElseThrow().targets())
                .isEqualTo(baseline.bucket("com.ex.C#run#0", "greet", 0).orElseThrow().targets());
        // The lambda-body callee is NOT visible to the regular-invoke enumeration.
        assertThat(mixedIndex.callsFrom("com.ex.C#run#0"))
                .doesNotContain(new BytecodeCallIndex.CalleeRef("inLambda", 0));
        assertThat(mixedIndex.lambdaCallsFrom("com.ex.C#run")).hasSize(1);
    }

    @Test
    void lambdaStaleBookkeepingIsIndependentOfRealMethodStale() {
        // M2: a STALE lambda enclosing entry must NOT flip a FRESH sibling real method's stale flag (separate
        // bookkeeping maps). Same class name, different key spaces (one # vs two #).
        BytecodeCallIndex.Builder builder = new BytecodeCallIndex.Builder();
        builder.addCall("com.ex.C#run#0", "/out/C.class", false, "greet", 0, "com/ex/A", "()V"); // fresh real
        builder.addLambdaCall("com.ex.C#run", "/out/C.class", true, "foo", 0, "com/ex/A", "()V"); // stale lambda
        BytecodeCallIndex index = builder.build();
        assertThat(index.bucket("com.ex.C#run#0", "greet", 0).orElseThrow().stale()).isFalse();
        assertThat(index.lambdaCallsFrom("com.ex.C#run")).isEmpty();
    }

    @Test
    void buildsDeterministicallyFromIdenticalInput() {
        java.util.function.Supplier<BytecodeCallIndex> build = () -> {
            BytecodeCallIndex.Builder b = new BytecodeCallIndex.Builder();
            b.addCall("com.ex.C#run#0", "/out/C.class", false, "foo", 0, "com/ex/A", "()V");
            return b.build();
        };
        Bucket first = build.get().bucket("com.ex.C#run#0", "foo", 0).orElseThrow();
        Bucket second = build.get().bucket("com.ex.C#run#0", "foo", 0).orElseThrow();
        assertThat(second.targets()).isEqualTo(first.targets());
        assertThat(second.bytecodePath()).isEqualTo(first.bytecodePath());
    }
}
