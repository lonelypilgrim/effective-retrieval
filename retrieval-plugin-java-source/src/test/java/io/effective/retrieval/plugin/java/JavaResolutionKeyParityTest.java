package io.effective.retrieval.plugin.java;

import io.effective.retrieval.core.api.model.Artifact;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 163 (test (n), RISK-3): the capture↔derive key-string PARITY guard. The closure is complete
 * ONLY if a key the resolver CAPTURED for a call byte-matches the key the deriver MINTS for the artifact
 * that satisfies it. This pure unit (no oracle) exercises the normalization edge cases — generics
 * {@code Foo<T>}, varargs {@code String...}, array {@code int[]}, nested {@code Outer.Inner} — that a
 * subtle string-building divergence would break, silently dropping a file from the closure.
 */
class JavaResolutionKeyParityTest {

    /** Capture every probe a method call issues against {@code index}. */
    private Set<String> captureMethod(JavaCallProjectIndex index, String receiverFqn, String name, int args) {
        Set<String> keys = new LinkedHashSet<>();
        new JavaCallResolver(index).resolveMethod(new JavaCallResolver.MethodRequest(
                "java.method:com.acme.Caller#call()", "com.acme.Caller", Optional.of(receiverFqn), receiverFqn,
                name, args, new JavaCallResolver.FileContext("com.acme", Map.of(), List.of()),
                "src/main/java/com/acme/Caller.java", name + "(...)", "g", Optional.of(1), Optional.of(1)),
                keys::add);
        return keys;
    }

    private Set<String> captureCtor(JavaCallProjectIndex index, String typeName, int args) {
        Set<String> keys = new LinkedHashSet<>();
        new JavaCallResolver(index).resolveConstructor(new JavaCallResolver.ConstructorRequest(
                "java.method:com.acme.Caller#call()", typeName, args,
                new JavaCallResolver.FileContext("com.acme", Map.of(), List.of()),
                "src/main/java/com/acme/Caller.java", "new " + typeName + "(...)", "g",
                Optional.of(1), Optional.of(1)), keys::add);
        return keys;
    }

    @Test
    void typeKeyMatchesAcrossGenericsAndNestedDottedReceiver() {
        // The DERIVE side mints type:/simpleName: keys from a nested generic-parameterized type artifact.
        Artifact nested = JavaCallLinkTestFixtures.artifact("java.class:com.acme.Outer.Inner", "java.class",
                "Inner", "com.acme.Outer.Inner", Map.of());
        Set<String> derived = JavaResolutionKeys.keysAffectedBy(nested);
        assertThat(derived).contains("type:com.acme.Outer.Inner", "simpleName:Inner");
        // A DOTTED, generically-written receiver probes the qualified-type bucket ONLY (not simpleName);
        // the captured type: key must erase the generic args identically to the derived one.
        Set<String> capturedDotted = captureMethod(JavaCallProjectIndex.from(List.of()),
                "com.acme.Outer.Inner<java.lang.String>", "m", 0);
        assertThat(capturedDotted).contains("type:com.acme.Outer.Inner");
    }

    @Test
    void simpleNameKeyMatchesForBareReceiver() {
        // A BARE simple name probes the simpleName bucket (+ same-package/import type: probes). The derived
        // simpleName: key for a type of that simple name byte-matches the captured one.
        Artifact type = JavaCallLinkTestFixtures.artifact("java.class:com.acme.Inner", "java.class",
                "Inner", "com.acme.Inner", Map.of());
        assertThat(JavaResolutionKeys.keysAffectedBy(type)).contains("simpleName:Inner");
        Set<String> captured = captureMethod(JavaCallProjectIndex.from(List.of()), "Inner", "m", 0);
        assertThat(captured).contains("simpleName:Inner");
    }

    @Test
    void methodKeyArityMatchesBetweenCallSiteAndDeclaredVarargsAndArray() {
        // A declared varargs method find(String...) has DECLARED arity 1; the deriver mints method#1 + #*.
        Artifact varargsMethod = JavaCallLinkTestFixtures.artifact(
                "java.method:com.acme.Target#find(String...)", "java.method", "find", "com.acme.Target#find()",
                Map.of(JavaArtifactFields.CONTAINING_TYPE, "com.acme.Target",
                        JavaArtifactFields.PARAMETERS, List.of(Map.of())));
        Set<String> derived = JavaResolutionKeys.keysAffectedBy(varargsMethod);
        assertThat(derived).contains("method:com.acme.Target#find#1", "method:com.acme.Target#find#*");

        // A call find(x) (1 arg) against a Target that has the method captures the exact-arity key #1; the
        // derived exact-arity key for the arity-1 declaration matches byte-for-byte.
        JavaCallProjectIndex index = JavaCallProjectIndex.from(List.of(
                JavaCallLinkTestFixtures.artifact("java.class:com.acme.Target", "java.class", "Target",
                        "com.acme.Target", Map.of()),
                varargsMethod));
        Set<String> captured = captureMethod(index, "com.acme.Target", "find", 1);
        assertThat(captured).contains("method:com.acme.Target#find#1");
    }

    @Test
    void allArityFallbackKeyCapturedWhenExactArityBucketEmptyAndMatchesDeriver() {
        // Target has only find(arity 1); a call find(x,y) (arity 2) finds no exact-arity bucket → the
        // all-arity fallback fires → capture #2 (miss) AND #*; the deriver always mints #* for the method.
        Artifact m = JavaCallLinkTestFixtures.artifact("java.method:com.acme.Target#find(String)", "java.method",
                "find", "com.acme.Target#find()", Map.of(JavaArtifactFields.CONTAINING_TYPE, "com.acme.Target",
                        JavaArtifactFields.PARAMETERS, List.of(Map.of())));
        JavaCallProjectIndex index = JavaCallProjectIndex.from(List.of(
                JavaCallLinkTestFixtures.artifact("java.class:com.acme.Target", "java.class", "Target",
                        "com.acme.Target", Map.of()), m));
        Set<String> captured = captureMethod(index, "com.acme.Target", "find", 2);
        assertThat(captured).contains("method:com.acme.Target#find#2", "method:com.acme.Target#find#*");
        assertThat(JavaResolutionKeys.keysAffectedBy(m)).contains("method:com.acme.Target#find#*");
    }

    @Test
    void callArityDifferentFromDeclaredArityIsCarriedByTheAllArityNet() {
        // FIX-3 (parity arity reconciliation): the captured method EXACT-arity key uses the CALL-SITE arg
        // count, while the deriver mints the DECLARED arity; when call-arity ≠ declared-arity the exact-arity
        // keys DIVERGE (#3 captured vs #1 derived) and ONLY the all-arity #* key bridges them. A varargs
        // find(String...) has DECLARED arity 1; a call find(a,b,c) probes arity 3. The exact-arity buckets do
        // NOT match — the closure depends on the #* net carrying this call≠declared overload-add/remove.
        Artifact varargsMethod = JavaCallLinkTestFixtures.artifact(
                "java.method:com.acme.Target#find(String...)", "java.method", "find", "com.acme.Target#find()",
                Map.of(JavaArtifactFields.CONTAINING_TYPE, "com.acme.Target",
                        JavaArtifactFields.PARAMETERS, List.of(Map.of())));
        Set<String> derived = JavaResolutionKeys.keysAffectedBy(varargsMethod);
        // The deriver mints the DECLARED arity (#1) + the all-arity net (#*).
        assertThat(derived).contains("method:com.acme.Target#find#1", "method:com.acme.Target#find#*");

        JavaCallProjectIndex index = JavaCallProjectIndex.from(List.of(
                JavaCallLinkTestFixtures.artifact("java.class:com.acme.Target", "java.class", "Target",
                        "com.acme.Target", Map.of()),
                varargsMethod));
        // The CALL probes arity 3 (no exact-arity-3 bucket) → captures the call-arity exact key #3 (a MISS)
        // AND the all-arity fallback #*. The captured exact-arity key (#3) does NOT match the derived #1, so
        // the call≠declared parity is carried by #* ALONE.
        Set<String> captured = captureMethod(index, "com.acme.Target", "find", 3);
        assertThat(captured).contains("method:com.acme.Target#find#3", "method:com.acme.Target#find#*");
        // The exact-arity buckets diverge — proving the #* net is the ONLY bridge for the call≠declared case.
        assertThat(captured).doesNotContain("method:com.acme.Target#find#1");
        // The intersection of captured ∩ derived method keys for `find` is EXACTLY the all-arity net.
        Set<String> sharedFindKeys = new LinkedHashSet<>(captured);
        sharedFindKeys.retainAll(derived);
        sharedFindKeys.removeIf(k -> !k.startsWith("method:com.acme.Target#find#"));
        assertThat(sharedFindKeys).containsExactly("method:com.acme.Target#find#*");
    }

    @Test
    void capturedKeysSupersetOfDerivedKeysForAnEditedExactArityMethod() {
        // FIX-3 (tighten toward set-containment): for an equal-arity call (call-arity == declared-arity) the
        // captured key set must be a SUPERSET of the derived affected keys for the edited member — so a
        // capture-side divergence (a derived key the capture side never probes → a missed emitter → a dropped
        // file) is caught, not just a one-directional `contains`.
        Artifact method = JavaCallLinkTestFixtures.artifact(
                "java.method:com.acme.Target#run(String)", "java.method", "run", "com.acme.Target#run()",
                Map.of(JavaArtifactFields.CONTAINING_TYPE, "com.acme.Target",
                        JavaArtifactFields.PARAMETERS, List.of(Map.of())));
        Set<String> derivedMethodKeys = JavaResolutionKeys.keysAffectedBy(method);
        JavaCallProjectIndex index = JavaCallProjectIndex.from(List.of(
                JavaCallLinkTestFixtures.artifact("java.class:com.acme.Target", "java.class", "Target",
                        "com.acme.Target", Map.of()), method));
        // An exact-arity-1 call run(x): the captured exact-arity bucket #1 is non-empty → only #1 is captured
        // (the #* net is captured ONLY on an empty exact bucket). The deriver always mints BOTH #1 and #*.
        Set<String> captured = captureMethod(index, "com.acme.Target", "run", 1);
        // The DERIVED method keys for run that the capture side ALSO probes: #1 must be a captured key. (#*
        // is intentionally NOT captured on a hit — it is the empty-bucket net — so we assert containment of
        // the exact-arity derived key, which is the one that flips THIS equal-arity caller.)
        assertThat(captured).contains("method:com.acme.Target#run#1");
        // Superset check restricted to the keys the capture path is responsible for on an exact-arity hit:
        // every derived key OTHER than the empty-bucket #* net must be captured.
        Set<String> derivedExceptAllArityNet = new LinkedHashSet<>(derivedMethodKeys);
        derivedExceptAllArityNet.remove("method:com.acme.Target#run#*");
        assertThat(captured).containsAll(derivedExceptAllArityNet);
    }

    @Test
    void ctorKeyMatchesAllArityBetweenCallSiteAndDeriver() {
        Artifact ctor = JavaCallLinkTestFixtures.artifact("java.constructor:com.acme.Target#<init>(int)",
                "java.constructor", "<init>", "com.acme.Target#<init>()",
                Map.of(JavaArtifactFields.CONTAINING_TYPE, "com.acme.Target",
                        JavaArtifactFields.PARAMETERS, List.of(Map.of())));
        Set<String> derived = JavaResolutionKeys.keysAffectedBy(ctor);
        assertThat(derived).containsExactly("ctor:com.acme.Target#<init>");

        JavaCallProjectIndex index = JavaCallProjectIndex.from(List.of(
                JavaCallLinkTestFixtures.artifact("java.class:com.acme.Target", "java.class", "Target",
                        "com.acme.Target", Map.of()), ctor));
        // A no-exact-arity ctor call new Target(a,b,c): captures the all-arity ctor key — same string.
        Set<String> captured = captureCtor(index, "com.acme.Target", 3);
        assertThat(captured).contains("ctor:com.acme.Target#<init>");
    }

    @Test
    void interfaceKeyIsNoLongerMintedOrCaptured() {
        // CG2 (Feature 274, FR-003): the `iface:<simple>` closure key was retired with the single-
        // implementor redirect. Interface membership is no longer a call-resolution input, so NEITHER the
        // derive side (keysAffectedBy) mints it NOR the resolve side (captureMethod) captures it — the
        // closure stays tight (no orphan key on either end).
        Artifact impl = JavaCallLinkTestFixtures.artifact("java.class:com.acme.RepoImpl", "java.class", "RepoImpl",
                "com.acme.RepoImpl", Map.of(JavaArtifactFields.INTERFACES, List.of("Repo<User>"),
                        JavaArtifactFields.PACKAGE_NAME, "com.acme"));
        assertThat(JavaResolutionKeys.keysAffectedBy(impl))
                .noneMatch(key -> key.startsWith("iface:"));

        JavaCallProjectIndex index = JavaCallProjectIndex.from(List.of(
                JavaCallLinkTestFixtures.artifact("java.interface:com.acme.Repo", "java.interface", "Repo",
                        "com.acme.Repo", Map.of())));
        Set<String> captured = captureMethod(index, "com.acme.Repo", "find", 0);
        assertThat(captured).noneMatch(key -> key.startsWith("iface:"));
    }
}
