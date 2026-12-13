package io.effective.retrieval.plugin.java;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class JavaCallResolverTest {
    @Test
    void resolvesOverloadedMethodsByArityAndReportsAmbiguityWhenStillNotUnique() {
        JavaCallResolver resolver = new JavaCallResolver(JavaCallProjectIndex.from(List.of(
                type("java.class:com.acme.Target", "java.class", "Target", "com.acme.Target"),
                method("java.method:com.acme.Target#find(String)", "com.acme.Target", "find", 1),
                method("java.method:com.acme.Target#find(String,int)", "com.acme.Target", "find", 2),
                method("java.method:com.acme.Target#same(String)", "com.acme.Target", "same", 1),
                method("java.method:com.acme.Target#same(Integer)", "com.acme.Target", "same", 1)
        )));

        JavaCallResolver.Resolution exact = resolver.resolveMethod(methodRequest("find", 2, "Target"));
        JavaCallResolver.Resolution ambiguous = resolver.resolveMethod(methodRequest("same", 1, "Target"));

        assertThat(exact.state()).isEqualTo(JavaCallResolver.State.EXACT_MEMBER);
        assertThat(exact.targetId()).isEqualTo("java.method:com.acme.Target#find(String,int)");
        assertThat(exact.confidence()).isEqualTo(Confidence.INFERRED);
        assertThat(ambiguous.state()).isEqualTo(JavaCallResolver.State.CLASS_FALLBACK);
        assertThat(ambiguous.targetId()).isEqualTo("java.class:com.acme.Target");
        assertThat(ambiguous.confidence()).isEqualTo(Confidence.HEURISTIC);
        assertThat(ambiguous.diagnostics()).extracting(diagnostic -> diagnostic.code())
                .containsExactly(JavaExtractionDiagnosticCodes.CALL_RESOLUTION_FALLBACK);
    }

    @Test
    void duplicateSimpleNamesAreAmbiguousAndUnresolvedProjectLookingReferencesAreDiagnosed() {
        JavaCallResolver resolver = new JavaCallResolver(JavaCallProjectIndex.from(List.of(
                type("java.class:com.acme.one.Shared", "java.class", "Shared", "com.acme.one.Shared"),
                type("java.class:com.acme.two.Shared", "java.class", "Shared", "com.acme.two.Shared")
        )));

        JavaCallResolver.Resolution ambiguous = resolver.resolveConstructor(constructorRequest("Shared", 0));
        JavaCallResolver.Resolution unresolved = resolver.resolveMethod(methodRequest("missing", 0,
                "com.acme.one.Missing"));

        assertThat(ambiguous.state()).isEqualTo(JavaCallResolver.State.AMBIGUOUS);
        assertThat(ambiguous.diagnostics()).extracting(diagnostic -> diagnostic.code())
                .containsExactly(JavaExtractionDiagnosticCodes.AMBIGUOUS_CALL_REFERENCE);
        assertThat(unresolved.state()).isEqualTo(JavaCallResolver.State.UNRESOLVED_PROJECT_LOOKING);
        assertThat(unresolved.diagnostics()).extracting(diagnostic -> diagnostic.code())
                .containsExactly(JavaExtractionDiagnosticCodes.UNRESOLVED_PROJECT_REFERENCE);
    }

    @Test
    void externalCallsAreIgnoredWithoutDiagnostics() {
        JavaCallResolver resolver = new JavaCallResolver(JavaCallProjectIndex.from(List.of(
                type("java.class:com.acme.Target", "java.class", "Target", "com.acme.Target")
        )));

        JavaCallResolver.Resolution resolution = resolver.resolveMethod(methodRequest("trim", 0, "java.lang.String"));

        assertThat(resolution.state()).isEqualTo(JavaCallResolver.State.IGNORED_EXTERNAL);
        assertThat(resolution.diagnostics()).isEmpty();
        assertThat(resolution.emitsLink()).isFalse();
    }

    // ---- Feature 064: single-implementor interface call resolution ----

    @Test
    void singleImplementorInterfaceCallResolvesToInterfaceMethod() {
        // CG2 (Feature 274, FR-001/FR-004, US1 AC1): the Feature-064 single-implementor redirect is
        // RETIRED. The static `calls` edge now attaches to the statically-typed target — the INTERFACE
        // method (matching Moderne static semantics) — NOT the implementor's overriding method. The
        // polymorphic reach to the impl is handled at QUERY time over CG1 `overrides` edges, not at
        // extraction. The `single-implementor-interface` precision marker is no longer emitted.
        JavaCallResolver resolver = new JavaCallResolver(JavaCallProjectIndex.from(List.of(
                iface("java.interface:com.acme.Foo", "Foo", "com.acme.Foo"),
                method("java.method:com.acme.Foo#bar()", "com.acme.Foo", "bar", 0),
                classImpl("java.class:com.acme.FooImpl", "FooImpl", "com.acme.FooImpl", "Foo"),
                method("java.method:com.acme.FooImpl#bar()", "com.acme.FooImpl", "bar", 0)
        )));

        JavaCallResolver.Resolution r = resolver.resolveMethod(methodRequest("bar", 0, "com.acme.Foo"));

        // Resolves to the INTERFACE's own (static-target) method — the unique member on the receiver type.
        assertThat(r.state()).isEqualTo(JavaCallResolver.State.EXACT_MEMBER);
        assertThat(r.emitsLink()).isTrue();
        assertThat(r.targetId()).isEqualTo("java.method:com.acme.Foo#bar()");
        assertThat(r.confidence()).isEqualTo(Confidence.INFERRED);
        assertThat(r.targetPrecision()).isEqualTo("exact-member");
    }

    @Test
    void classFallbackInterfaceNoLongerRedirectsToSingleImpl() {
        // CG2 (Feature 274, T001 DECISION = RETARGET — recorded in contracts/polymorphic-union.md):
        // this case exercised the Feature-064 interface redirect, NOT a legitimate class-method path.
        // The interface `Foo` declares no bar(); pre-064 this resolved via CLASS_FALLBACK to the Foo type,
        // and Feature-064 *promoted* it to the impl. With the redirect retired (D7/FR-001), the resolver
        // falls through to the declaring-class fallback again: target = `java.class:com.acme.Foo`
        // (the interface type), state CLASS_FALLBACK, precision `declaring-class-fallback`, HEURISTIC.
        JavaCallResolver resolver = new JavaCallResolver(JavaCallProjectIndex.from(List.of(
                iface("java.interface:com.acme.Foo", "Foo", "com.acme.Foo"),
                classImpl("java.class:com.acme.FooImpl", "FooImpl", "com.acme.FooImpl", "Foo"),
                method("java.method:com.acme.FooImpl#bar()", "com.acme.FooImpl", "bar", 0)
        )));

        JavaCallResolver.Resolution r = resolver.resolveMethod(methodRequest("bar", 0, "com.acme.Foo"));

        // The single-implementor PROMOTION is retired; the underlying class-fallback resolution remains.
        // The fallback target is the receiver type's own artifact — here the INTERFACE artifact
        // `java.interface:com.acme.Foo` (the declaring-type fallback uses the resolved type's id).
        assertThat(r.state()).isEqualTo(JavaCallResolver.State.CLASS_FALLBACK);
        assertThat(r.emitsLink()).isTrue();
        assertThat(r.targetId()).isEqualTo("java.interface:com.acme.Foo");
        assertThat(r.confidence()).isEqualTo(Confidence.HEURISTIC);
        assertThat(r.targetPrecision()).isEqualTo("declaring-class-fallback");
    }

    @Test
    void classImplementingExternalSameSimpleNameInterfaceDoesNotRedirect() {
        // I-1 soundness: a project class in a different package recorded as implementing the
        // simple name "Callback" (actually an external com.thirdparty.Callback) must NOT be
        // counted as the implementor of the project interface com.myapp.Callback.
        JavaCallResolver resolver = new JavaCallResolver(JavaCallProjectIndex.from(List.of(
                iface("java.interface:com.myapp.Callback", "Callback", "com.myapp.Callback"),
                method("java.method:com.myapp.Callback#handle()", "com.myapp.Callback", "handle", 0),
                classImpl("java.class:com.other.SomeHandler", "SomeHandler", "com.other.SomeHandler", "Callback"),
                method("java.method:com.other.SomeHandler#handle()", "com.other.SomeHandler", "handle", 0)
        )));

        JavaCallResolver.Resolution r = resolver.resolveMethod(methodRequest("handle", 0, "com.myapp.Callback"));

        assertThat(r.targetId()).isEqualTo("java.method:com.myapp.Callback#handle()");
        assertThat(r.targetPrecision()).isEqualTo("exact-member");
    }

    @Test
    void abstractImplementorIsNotCountedAsImplementor() {
        JavaCallResolver resolver = new JavaCallResolver(JavaCallProjectIndex.from(List.of(
                iface("java.interface:com.acme.Foo", "Foo", "com.acme.Foo"),
                method("java.method:com.acme.Foo#bar()", "com.acme.Foo", "bar", 0),
                JavaCallLinkTestFixtures.artifact("java.class:com.acme.AbstractFoo", "java.class", "AbstractFoo",
                        "com.acme.AbstractFoo", Map.of(
                                JavaArtifactFields.INTERFACES, List.of("Foo"),
                                JavaArtifactFields.MODIFIERS, List.of("public", "abstract"),
                                JavaArtifactFields.PACKAGE_NAME, "com.acme")),
                method("java.method:com.acme.AbstractFoo#bar()", "com.acme.AbstractFoo", "bar", 0)
        )));

        JavaCallResolver.Resolution r = resolver.resolveMethod(methodRequest("bar", 0, "com.acme.Foo"));

        // Abstract class is not a concrete implementor → 0 implementors → no redirect.
        assertThat(r.targetId()).isEqualTo("java.method:com.acme.Foo#bar()");
        assertThat(r.targetPrecision()).isEqualTo("exact-member");
    }

    @Test
    void singleImplementorOverrideArityMismatchUnchanged() {
        JavaCallResolver resolver = new JavaCallResolver(JavaCallProjectIndex.from(List.of(
                iface("java.interface:com.acme.Foo", "Foo", "com.acme.Foo"),
                method("java.method:com.acme.Foo#bar()", "com.acme.Foo", "bar", 0),
                classImpl("java.class:com.acme.FooImpl", "FooImpl", "com.acme.FooImpl", "Foo"),
                // impl declares bar(String) (arity 1); the call is bar() (arity 0) → no override match
                method("java.method:com.acme.FooImpl#bar(String)", "com.acme.FooImpl", "bar", 1)
        )));

        JavaCallResolver.Resolution r = resolver.resolveMethod(methodRequest("bar", 0, "com.acme.Foo"));

        assertThat(r.targetId()).isEqualTo("java.method:com.acme.Foo#bar()");
        assertThat(r.targetPrecision()).isEqualTo("exact-member");
    }

    @Test
    void singleImplementorWithOverloadedOverrideOfSameArityDoesNotRedirect() {
        JavaCallResolver resolver = new JavaCallResolver(JavaCallProjectIndex.from(List.of(
                iface("java.interface:com.acme.Foo", "Foo", "com.acme.Foo"),
                method("java.method:com.acme.Foo#bar(String)", "com.acme.Foo", "bar", 1),
                classImpl("java.class:com.acme.FooImpl", "FooImpl", "com.acme.FooImpl", "Foo"),
                method("java.method:com.acme.FooImpl#bar(String)", "com.acme.FooImpl", "bar", 1),
                method("java.method:com.acme.FooImpl#bar(Integer)", "com.acme.FooImpl", "bar", 1)
        )));

        JavaCallResolver.Resolution r = resolver.resolveMethod(methodRequest("bar", 1, "com.acme.Foo"));

        // Two impl overrides at arity 1 → not unique → no redirect → resolve to interface method.
        assertThat(r.targetId()).isEqualTo("java.method:com.acme.Foo#bar(String)");
        assertThat(r.targetPrecision()).isEqualTo("exact-member");
    }

    @Test
    void genericInterfaceInImplementsClauseResolvesToInterfaceMethod() {
        // CG2 (Feature 274): with the redirect retired, the generic-implements-clause case (Repo<User>)
        // no longer redirects to the impl; the static `calls` edge attaches to the interface method.
        JavaCallResolver resolver = new JavaCallResolver(JavaCallProjectIndex.from(List.of(
                iface("java.interface:com.acme.Repo", "Repo", "com.acme.Repo"),
                method("java.method:com.acme.Repo#find()", "com.acme.Repo", "find", 0),
                // implements clause written generically as Repo<User> → must erase to "Repo"
                classImpl("java.class:com.acme.RepoImpl", "RepoImpl", "com.acme.RepoImpl", "Repo<User>"),
                method("java.method:com.acme.RepoImpl#find()", "com.acme.RepoImpl", "find", 0)
        )));

        JavaCallResolver.Resolution r = resolver.resolveMethod(methodRequest("find", 0, "com.acme.Repo"));

        assertThat(r.targetId()).isEqualTo("java.method:com.acme.Repo#find()");
        assertThat(r.targetPrecision()).isEqualTo("exact-member");
    }

    @Test
    void twoImplementorsDoesNotRedirect() {
        JavaCallResolver resolver = new JavaCallResolver(JavaCallProjectIndex.from(List.of(
                iface("java.interface:com.acme.Foo", "Foo", "com.acme.Foo"),
                method("java.method:com.acme.Foo#bar()", "com.acme.Foo", "bar", 0),
                classImpl("java.class:com.acme.FooImplA", "FooImplA", "com.acme.FooImplA", "Foo"),
                method("java.method:com.acme.FooImplA#bar()", "com.acme.FooImplA", "bar", 0),
                classImpl("java.class:com.acme.FooImplB", "FooImplB", "com.acme.FooImplB", "Foo"),
                method("java.method:com.acme.FooImplB#bar()", "com.acme.FooImplB", "bar", 0)
        )));

        JavaCallResolver.Resolution r = resolver.resolveMethod(methodRequest("bar", 0, "com.acme.Foo"));

        // Unchanged: resolves EXACT to the interface's own method, NOT redirected to either impl.
        assertThat(r.state()).isEqualTo(JavaCallResolver.State.EXACT_MEMBER);
        assertThat(r.targetId()).isEqualTo("java.method:com.acme.Foo#bar()");
        assertThat(r.targetPrecision()).isEqualTo("exact-member");
    }

    @Test
    void zeroImplementorsUnchanged() {
        JavaCallResolver resolver = new JavaCallResolver(JavaCallProjectIndex.from(List.of(
                iface("java.interface:com.acme.Foo", "Foo", "com.acme.Foo"),
                method("java.method:com.acme.Foo#bar()", "com.acme.Foo", "bar", 0)
        )));

        JavaCallResolver.Resolution r = resolver.resolveMethod(methodRequest("bar", 0, "com.acme.Foo"));

        assertThat(r.targetId()).isEqualTo("java.method:com.acme.Foo#bar()");
        assertThat(r.targetPrecision()).isEqualTo("exact-member");
    }

    @Test
    void singleImplementorWithoutMatchingOverrideUnchanged() {
        JavaCallResolver resolver = new JavaCallResolver(JavaCallProjectIndex.from(List.of(
                iface("java.interface:com.acme.Foo", "Foo", "com.acme.Foo"),
                method("java.method:com.acme.Foo#bar()", "com.acme.Foo", "bar", 0),
                // FooImpl implements Foo but declares no bar() of arity 0
                classImpl("java.class:com.acme.FooImpl", "FooImpl", "com.acme.FooImpl", "Foo")
        )));

        JavaCallResolver.Resolution r = resolver.resolveMethod(methodRequest("bar", 0, "com.acme.Foo"));

        assertThat(r.targetId()).isEqualTo("java.method:com.acme.Foo#bar()");
        assertThat(r.targetPrecision()).isEqualTo("exact-member");
    }

    @Test
    void concreteReceiverTypeUnchanged() {
        JavaCallResolver resolver = new JavaCallResolver(JavaCallProjectIndex.from(List.of(
                type("java.class:com.acme.Baz", "java.class", "Baz", "com.acme.Baz"),
                method("java.method:com.acme.Baz#bar()", "com.acme.Baz", "bar", 0)
        )));

        JavaCallResolver.Resolution r = resolver.resolveMethod(methodRequest("bar", 0, "com.acme.Baz"));

        assertThat(r.state()).isEqualTo(JavaCallResolver.State.EXACT_MEMBER);
        assertThat(r.targetId()).isEqualTo("java.method:com.acme.Baz#bar()");
        assertThat(r.targetPrecision()).isEqualTo("exact-member");
    }

    @Test
    void interfaceSimpleNameCollisionDoesNotRedirect() {
        JavaCallResolver resolver = new JavaCallResolver(JavaCallProjectIndex.from(List.of(
                iface("java.interface:com.acme.one.Foo", "Foo", "com.acme.one.Foo"),
                method("java.method:com.acme.one.Foo#bar()", "com.acme.one.Foo", "bar", 0),
                iface("java.interface:com.acme.two.Foo", "Foo", "com.acme.two.Foo"),
                classImpl("java.class:com.acme.one.FooImpl", "FooImpl", "com.acme.one.FooImpl", "Foo"),
                method("java.method:com.acme.one.FooImpl#bar()", "com.acme.one.FooImpl", "bar", 0)
        )));

        JavaCallResolver.Resolution r = resolver.resolveMethod(methodRequest("bar", 0, "com.acme.one.Foo"));

        // Simple name "Foo" maps to two interfaces → ambiguous → no redirect.
        assertThat(r.targetId()).isEqualTo("java.method:com.acme.one.Foo#bar()");
        assertThat(r.targetPrecision()).isEqualTo("exact-member");
    }

    @Test
    void singleImplementorResolutionIsDeterministicAcrossRuns() {
        // CG2 (Feature 274): determinism is unchanged, but the stable target is now the INTERFACE method
        // (static target) — the redirect to the impl is retired.
        JavaCallResolver resolver = new JavaCallResolver(JavaCallProjectIndex.from(List.of(
                iface("java.interface:com.acme.Foo", "Foo", "com.acme.Foo"),
                method("java.method:com.acme.Foo#bar()", "com.acme.Foo", "bar", 0),
                classImpl("java.class:com.acme.FooImpl", "FooImpl", "com.acme.FooImpl", "Foo"),
                method("java.method:com.acme.FooImpl#bar()", "com.acme.FooImpl", "bar", 0)
        )));

        JavaCallResolver.Resolution first = resolver.resolveMethod(methodRequest("bar", 0, "com.acme.Foo"));
        JavaCallResolver.Resolution second = resolver.resolveMethod(methodRequest("bar", 0, "com.acme.Foo"));

        assertThat(second.targetId()).isEqualTo(first.targetId());
        assertThat(first.targetId()).isEqualTo("java.method:com.acme.Foo#bar()");
    }

    private Artifact iface(String id, String name, String qualifiedName) {
        return JavaCallLinkTestFixtures.artifact(id, "java.interface", name, qualifiedName, Map.of());
    }

    private Artifact classImpl(String id, String name, String qualifiedName, String... interfaceNames) {
        int dot = qualifiedName.lastIndexOf('.');
        String packageName = dot < 0 ? "" : qualifiedName.substring(0, dot);
        return JavaCallLinkTestFixtures.artifact(id, "java.class", name, qualifiedName, Map.of(
                JavaArtifactFields.INTERFACES, List.of(interfaceNames),
                JavaArtifactFields.PACKAGE_NAME, packageName));
    }

    private JavaCallResolver.MethodRequest methodRequest(String methodName, int argumentCount, String scopeType) {
        return new JavaCallResolver.MethodRequest("java.method:com.acme.Caller#call()", "com.acme.Caller",
                Optional.of(scopeType), scopeType, methodName, argumentCount,
                new JavaCallResolver.FileContext("com.acme", Map.of(), List.of()),
                "src/main/java/com/acme/Caller.java", methodName + "(...)", "test-generation",
                Optional.of(5), Optional.of(5));
    }

    private JavaCallResolver.ConstructorRequest constructorRequest(String typeName, int argumentCount) {
        return new JavaCallResolver.ConstructorRequest("java.method:com.acme.Caller#call()", typeName,
                argumentCount, new JavaCallResolver.FileContext("com.acme", Map.of(), List.of()),
                "src/main/java/com/acme/Caller.java", "new " + typeName + "(...)", "test-generation",
                Optional.of(5), Optional.of(5));
    }

    private Artifact type(String id, String kind, String name, String qualifiedName) {
        return JavaCallLinkTestFixtures.artifact(id, kind, name, qualifiedName, Map.of());
    }

    private Artifact method(String id, String containingType, String name, int parameterCount) {
        return JavaCallLinkTestFixtures.artifact(id, "java.method", name,
                containingType + "#" + name + "()", Map.of(
                        JavaArtifactFields.CONTAINING_TYPE, containingType,
                        JavaArtifactFields.PARAMETERS, java.util.Collections.nCopies(parameterCount, Map.of())
                ));
    }
}
