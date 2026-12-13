package io.effective.retrieval.plugin.junit;

import com.github.javaparser.ast.body.MethodDeclaration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Feature 259 lane (a) — a BOUNDED extends-chain walk that resolves a class's ancestors against the
 * in-run index of parsed classes and decides recall recognition for base-class/inherited and JUnit3
 * test idioms.
 *
 * <p>Recognition (conservative): a class is a recognized test class when it has at least one
 * RECOGNIZED test method, where a recognized test method is either (1) a local-or-inherited
 * {@code @Test}-annotated method, or (2) — only when the class transitively extends a JUnit3
 * {@code TestCase}-shaped base ({@code junit.framework.TestCase} or a configured test-base suffix that
 * is not itself in the project) — a {@code public void testXxx()} method (JUnit3 convention).
 *
 * <p>The walk is depth-capped ({@link #MAX_DEPTH}) and cycle-guarded. Ancestors that cannot be
 * resolved in the in-run index terminate the chain WITHOUT inventing a recognition (no false positive);
 * an unresolved ancestor whose name matches a test-base suffix is reported via {@link Recognition#hadUnresolvedTestShape()}
 * so the plugin can emit the {@code tests.recall_incomplete} signal (FR-006).
 */
final class AncestorTestMethodResolver {

    static final int MAX_DEPTH = 32;
    private static final String JUNIT3_TEST_CASE = "TestCase";

    private final Map<String, ParsedClass> byFqn;
    private final Map<String, List<ParsedClass>> bySimpleName;
    private final TestBaseClassPredicate basePredicate;

    AncestorTestMethodResolver(List<ParsedClass> classes, TestBaseClassPredicate basePredicate) {
        this.byFqn = new LinkedHashMap<>();
        this.bySimpleName = new LinkedHashMap<>();
        for (ParsedClass parsed : classes) {
            byFqn.put(parsed.fqn(), parsed);
            bySimpleName.computeIfAbsent(TestBaseClassPredicate.simpleName(parsed.fqn()),
                    ignored -> new ArrayList<>()).add(parsed);
        }
        this.basePredicate = basePredicate;
    }

    /**
     * Resolve the recognized test methods for {@code subject}, attributed to the subject class. Returns
     * the (deduped by method name, in chain order: local first then ancestors) recognized methods plus
     * the JUnit3/inherited distinction and whether an unresolved test-shaped ancestor was seen.
     */
    Recognition recognize(ParsedClass subject) {
        // First, walk the chain to learn whether the subject is a JUnit3-shaped class.
        ChainScan scan = scanChain(subject);
        Map<String, RecognizedMethod> recognized = new LinkedHashMap<>();
        for (ParsedClass node : scan.chain()) {
            for (ParsedMethod method : node.methods()) {
                if (recognized.containsKey(method.name())) {
                    continue; // an override / shadow lower in the chain already counted by name.
                }
                if (method.annotatedTest()) {
                    recognized.put(method.name(),
                            new RecognizedMethod(method, node == subject ? Origin.LOCAL : Origin.INHERITED,
                                    Kind.ANNOTATION, node));
                } else if (scan.junit3() && method.junit3TestMethod()) {
                    recognized.put(method.name(),
                            new RecognizedMethod(method, node == subject ? Origin.LOCAL : Origin.INHERITED,
                                    Kind.JUNIT3, node));
                }
            }
        }
        return new Recognition(List.copyOf(recognized.values()), scan.junit3(),
                scan.hadUnresolvedTestShape());
    }

    private ChainScan scanChain(ParsedClass subject) {
        List<ParsedClass> chain = new ArrayList<>();
        Set<String> visited = new HashSet<>();
        boolean junit3 = false;
        boolean unresolvedShape = false;
        ParsedClass current = subject;
        int depth = 0;
        while (current != null && depth < MAX_DEPTH) {
            if (!visited.add(current.fqn())) {
                break; // cycle guard
            }
            chain.add(current);
            String superName = current.superclassName();
            if (superName == null || superName.isEmpty()) {
                break;
            }
            String superSimple = TestBaseClassPredicate.simpleName(superName);
            // JUnit3 root: the super is the framework TestCase (not in the project) by simple name.
            if (JUNIT3_TEST_CASE.equals(superSimple) && resolveSuper(current, superName) == null) {
                junit3 = true;
                break;
            }
            ParsedClass parent = resolveSuper(current, superName);
            if (parent == null) {
                // Unresolved ancestor. If its name looks like a test base, this is an under-recall shape.
                if (basePredicate.nameMatchesTestBase(superSimple)) {
                    unresolvedShape = true;
                }
                break;
            }
            current = parent;
            depth++;
        }
        return new ChainScan(chain, junit3, unresolvedShape);
    }

    /** Resolve a superclass reference (possibly simple or partly-qualified) against the in-run index. */
    private ParsedClass resolveSuper(ParsedClass from, String superName) {
        ParsedClass direct = byFqn.get(superName);
        if (direct != null) {
            return direct;
        }
        // Same-package resolution for a simple-name extends.
        String simple = TestBaseClassPredicate.simpleName(superName);
        String pkg = from.packageName();
        if (pkg != null && !pkg.isEmpty()) {
            ParsedClass samePkg = byFqn.get(pkg + "." + simple);
            if (samePkg != null) {
                return samePkg;
            }
        } else {
            ParsedClass defaultPkg = byFqn.get(simple);
            if (defaultPkg != null) {
                return defaultPkg;
            }
        }
        // Fall back to a UNIQUE simple-name match (ambiguous → unresolved, no guess).
        List<ParsedClass> candidates = bySimpleName.getOrDefault(simple, List.of());
        return candidates.size() == 1 ? candidates.get(0) : null;
    }

    enum Origin { LOCAL, INHERITED }

    enum Kind { ANNOTATION, JUNIT3 }

    record RecognizedMethod(ParsedMethod method, Origin origin, Kind kind, ParsedClass declaringClass) {
    }

    record Recognition(List<RecognizedMethod> methods, boolean junit3, boolean hadUnresolvedTestShape) {
        boolean isRecognizedTestClass() {
            return !methods.isEmpty();
        }
    }

    private record ChainScan(List<ParsedClass> chain, boolean junit3, boolean hadUnresolvedTestShape) {
    }

    /** A method parsed from a class: its name, whether it is @Test-annotated, and the JavaParser node. */
    record ParsedMethod(String name, boolean annotatedTest, boolean junit3TestMethod,
            MethodDeclaration declaration) {
    }

    /** A parsed top-level class in the in-run index. */
    record ParsedClass(String fqn, String packageName, String superclassName, boolean inTestRoot,
            String relativePath, List<ParsedMethod> methods) {
    }
}
