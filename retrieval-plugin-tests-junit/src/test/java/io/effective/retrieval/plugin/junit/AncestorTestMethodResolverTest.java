package io.effective.retrieval.plugin.junit;

import static org.assertj.core.api.Assertions.assertThat;

import com.github.javaparser.JavaParser;
import com.github.javaparser.ParserConfiguration;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration;
import com.github.javaparser.ast.body.MethodDeclaration;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Feature 259 lane (a) — the bounded extends-chain resolver: inherited-@Test detection, JUnit3 gating,
 * multi-hop transitivity, cycle guard, depth cap, ambiguous-super (no guess), and the unresolved-test-shape
 * signal. Drives the resolver directly with hand-built {@link AncestorTestMethodResolver.ParsedClass}es so
 * the walk's logic is asserted in isolation from the file extractor.
 */
class AncestorTestMethodResolverTest {

    private static final TestBaseClassPredicate PREDICATE = TestBaseClassPredicate.fromProfile(null);

    @Test
    void inheritedAnnotatedTestIsRecognizedAndAttributedAcrossTheChain() {
        ParsedClassFactory base = parse("com.x", "AbstractBaseTest", null,
                "@org.junit.jupiter.api.Test void runsShared() {}");
        ParsedClassFactory sub = parse("com.x", "FooTest", "AbstractBaseTest");
        AncestorTestMethodResolver resolver =
                new AncestorTestMethodResolver(List.of(base.parsed(), sub.parsed()), PREDICATE);

        AncestorTestMethodResolver.Recognition recognition = resolver.recognize(sub.parsed());

        assertThat(recognition.isRecognizedTestClass()).isTrue();
        assertThat(recognition.methods()).singleElement().satisfies(m -> {
            assertThat(m.method().name()).isEqualTo("runsShared");
            assertThat(m.origin()).isEqualTo(AncestorTestMethodResolver.Origin.INHERITED);
            assertThat(m.kind()).isEqualTo(AncestorTestMethodResolver.Kind.ANNOTATION);
            assertThat(m.declaringClass().fqn()).isEqualTo("com.x.AbstractBaseTest");
        });
        assertThat(recognition.hadUnresolvedTestShape()).isFalse();
    }

    @Test
    void junit3TestMethodOnlyCountsWhenExtendingTestCase() {
        // BarTest extends junit.framework.TestCase (NOT in the index) → JUnit3 gate satisfied.
        ParsedClassFactory junit3 = parse("com.x", "BarTest", "junit.framework.TestCase",
                "public void testBar() {}", "public void helper() {}");
        AncestorTestMethodResolver resolver =
                new AncestorTestMethodResolver(List.of(junit3.parsed()), PREDICATE);

        AncestorTestMethodResolver.Recognition recognition = resolver.recognize(junit3.parsed());

        assertThat(recognition.junit3()).isTrue();
        assertThat(recognition.methods()).singleElement().satisfies(m -> {
            assertThat(m.method().name()).isEqualTo("testBar");
            assertThat(m.kind()).isEqualTo(AncestorTestMethodResolver.Kind.JUNIT3);
        });
    }

    @Test
    void plainTestNamedMethodWithoutTestCaseAncestorIsNotJunit3() {
        // Extends a plain (non-TestCase) base in the index → no JUnit3 gate → testXxx is NOT a test.
        ParsedClassFactory base = parse("com.x", "PlainBase", null, "void setUp() {}");
        ParsedClassFactory sub = parse("com.x", "ThingTest", "PlainBase", "public void testThing() {}");
        AncestorTestMethodResolver resolver =
                new AncestorTestMethodResolver(List.of(base.parsed(), sub.parsed()), PREDICATE);

        AncestorTestMethodResolver.Recognition recognition = resolver.recognize(sub.parsed());

        assertThat(recognition.junit3()).isFalse();
        assertThat(recognition.isRecognizedTestClass()).isFalse();
    }

    @Test
    void multiHopChainToTestCaseIsTransitive() {
        ParsedClassFactory root = parse("com.x", "MatchingTestCase", "junit.framework.TestCase");
        ParsedClassFactory mid = parse("com.x", "MidTest", "MatchingTestCase", "public void testMid() {}");
        ParsedClassFactory leaf = parse("com.x", "LeafTest", "MidTest", "public void testLeaf() {}");
        AncestorTestMethodResolver resolver = new AncestorTestMethodResolver(
                List.of(root.parsed(), mid.parsed(), leaf.parsed()), PREDICATE);

        AncestorTestMethodResolver.Recognition recognition = resolver.recognize(leaf.parsed());

        assertThat(recognition.junit3()).isTrue();
        assertThat(recognition.methods()).extracting(m -> m.method().name())
                .containsExactlyInAnyOrder("testLeaf", "testMid");
    }

    @Test
    void cycleInExtendsChainIsGuarded() {
        // A extends B, B extends A (pathological) — the walk terminates without infinite loop.
        ParsedClassFactory a = parse("com.x", "ATest", "BTest");
        ParsedClassFactory b = parse("com.x", "BTest", "ATest");
        AncestorTestMethodResolver resolver =
                new AncestorTestMethodResolver(List.of(a.parsed(), b.parsed()), PREDICATE);

        AncestorTestMethodResolver.Recognition recognition = resolver.recognize(a.parsed());

        // No test methods anywhere → not recognized, and no hang.
        assertThat(recognition.isRecognizedTestClass()).isFalse();
    }

    @Test
    void ambiguousSimpleNameSuperIsNotResolved() {
        // Two classes named Base in different packages → the simple-name extends is ambiguous → unresolved.
        ParsedClassFactory baseA = parse("a", "Base", "junit.framework.TestCase");
        ParsedClassFactory baseB = parse("b", "Base", "junit.framework.TestCase");
        ParsedClassFactory sub = parse("c", "ZTest", "Base", "public void testZ() {}");
        AncestorTestMethodResolver resolver = new AncestorTestMethodResolver(
                List.of(baseA.parsed(), baseB.parsed(), sub.parsed()), PREDICATE);

        AncestorTestMethodResolver.Recognition recognition = resolver.recognize(sub.parsed());

        // The ambiguous Base is NOT resolved, so JUnit3 is not inferred → testZ does not count.
        assertThat(recognition.junit3()).isFalse();
        assertThat(recognition.isRecognizedTestClass()).isFalse();
    }

    @Test
    void unresolvedTestShapedAncestorRaisesSignal() {
        // Extends an UNRESOLVED ancestor whose simple name matches a test-base suffix.
        ParsedClassFactory sub = parse("com.x", "GadgetTest", "com.external.AbstractIntegrationTests");
        AncestorTestMethodResolver resolver =
                new AncestorTestMethodResolver(List.of(sub.parsed()), PREDICATE);

        AncestorTestMethodResolver.Recognition recognition = resolver.recognize(sub.parsed());

        assertThat(recognition.hadUnresolvedTestShape()).isTrue();
        assertThat(recognition.isRecognizedTestClass()).isFalse();
    }

    @Test
    void localOverrideShadowsInheritedMethodOfSameName() {
        ParsedClassFactory base = parse("com.x", "BaseTest", null,
                "@org.junit.jupiter.api.Test void shared() {}");
        ParsedClassFactory sub = parse("com.x", "SubTest", "BaseTest",
                "@org.junit.jupiter.api.Test void shared() {}");
        AncestorTestMethodResolver resolver =
                new AncestorTestMethodResolver(List.of(base.parsed(), sub.parsed()), PREDICATE);

        AncestorTestMethodResolver.Recognition recognition = resolver.recognize(sub.parsed());

        // exactly one "shared" recognized, attributed LOCAL (the subclass override wins).
        assertThat(recognition.methods()).singleElement().satisfies(m -> {
            assertThat(m.method().name()).isEqualTo("shared");
            assertThat(m.origin()).isEqualTo(AncestorTestMethodResolver.Origin.LOCAL);
        });
    }

    // ---- helpers: build a real ParsedClass from a tiny source snippet ----

    private static ParsedClassFactory parse(String pkg, String simpleName, String superName,
            String... methodSources) {
        StringBuilder src = new StringBuilder();
        src.append("package ").append(pkg).append(";\n");
        src.append("class ").append(simpleName);
        if (superName != null) {
            src.append(" extends ").append(superName);
        }
        src.append(" {\n");
        for (String m : methodSources) {
            src.append("  ").append(m).append("\n");
        }
        src.append("}\n");
        CompilationUnit cu = new JavaParser(
                new ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17))
                .parse(src.toString()).getResult().orElseThrow();
        ClassOrInterfaceDeclaration decl =
                cu.findFirst(ClassOrInterfaceDeclaration.class).orElseThrow();
        List<AncestorTestMethodResolver.ParsedMethod> methods = new ArrayList<>();
        for (MethodDeclaration method : decl.getMethods()) {
            boolean atTest = method.getAnnotations().stream()
                    .anyMatch(a -> a.getNameAsString().endsWith("Test"));
            boolean junit3 = method.getNameAsString().startsWith("test")
                    && method.getNameAsString().length() > 4
                    && method.isPublic() && method.getParameters().isEmpty()
                    && method.getType().isVoidType();
            methods.add(new AncestorTestMethodResolver.ParsedMethod(method.getNameAsString(), atTest,
                    junit3, method));
        }
        String fqn = pkg.isEmpty() ? simpleName : pkg + "." + simpleName;
        String superWithScope = superName == null ? null : superName;
        return new ParsedClassFactory(new AncestorTestMethodResolver.ParsedClass(fqn, pkg, superWithScope,
                true, simpleName + ".java", methods));
    }

    private record ParsedClassFactory(AncestorTestMethodResolver.ParsedClass parsed) {
    }
}
