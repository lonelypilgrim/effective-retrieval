package io.effective.retrieval.plugin.jaxrs;

import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration;
import com.github.javaparser.ast.body.MethodDeclaration;
import com.github.javaparser.ast.expr.AnnotationExpr;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Feature 350 — <b>the sole owner of the JAX-RS qualification rules.</b> Which types are root
 * resources, which of their methods are designator methods, which are sub-resource locators, and
 * which types are excluded outright, is decided here and <b>nowhere else</b>.
 *
 * <p><b>Why "nowhere else" is a hard rule and not a style preference.</b> Feature 349 wrote its four
 * conventional source-root tails into four detectors; deleting {@code src/test/java} from the shared
 * predicate left a real JUnit extraction test green, because three detectors carried their own
 * copies of the literal. Ten guards in that feature passed a full sabotage with zero failures. Here
 * the stakes are higher still: the corpus census calls this class too, so a rule restated in the
 * extractor makes FR-001a either <em>false-pass</em> (census and mint both wrong, agreeing with each
 * other) or <em>false-fail</em> (both right, disagreeing on an artifact of the duplication).
 *
 * <p>Consumers get {@link Qualified} and interpret it; they do not re-derive it.
 */
public final class JaxrsQualification {

    /**
     * Everything one compilation unit yields.
     *
     * @param roots     root resources with their designator methods (FR-002, FR-003)
     * @param locators  FR-015 — {@code @Path} methods on a root carrying NO designator. These are
     *                  sub-resource locators. They are <b>not minted</b> in v1; they are published
     *                  here so the extractor can emit {@code jaxrs.subresource.locator} without
     *                  restating what a locator is, and so the census can count them by calling this
     *                  same method rather than re-deriving the rule.
     * @param conflicts FR-010a — methods whose annotation source two same-file interfaces disputed
     * @param multiDesignatorMethods FR-013 — methods carrying two or more designators, which is a
     *                  JAX-RS specification error rather than a shape to model
     */
    public record Qualified(List<JaxrsRoot> roots, List<Locator> locators,
            List<JaxrsInheritance.Conflict> conflicts, List<String> multiDesignatorMethods) {

        public Qualified {
            roots = List.copyOf(roots);
            locators = List.copyOf(locators);
            conflicts = List.copyOf(conflicts);
            multiDesignatorMethods = List.copyOf(multiDesignatorMethods);
        }

        /** The count SC-002 compares the minted total against (FR-001). */
        public int predictedEndpointCount() {
            return roots.stream().mapToInt(r -> r.methods().size()).sum();
        }
    }

    /** A sub-resource locator: {@code @Path} on a root's method with no designator (FR-015). */
    public record Locator(String declaringTypeFqn, String methodSignature, Integer beginLine) {
    }

    private JaxrsQualification() {
    }

    /** Qualifies one compilation unit. Never throws on an unusual AST shape (FR-023). */
    public static Qualified qualify(CompilationUnit unit) {
        return qualify(unit, JaxrsPathValue.Folder.withoutTable());
    }

    /**
     * Feature 517: qualifies with {@code folder} reading every {@code @Path} value. The folder resolves
     * names in the scope of the type that DECLARES the annotation (an inherited {@code @Path} folds in its
     * interface's scope, never the implementing class's).
     */
    public static Qualified qualify(CompilationUnit unit, JaxrsPathValue.Folder folder) {
        String packageName = unit.getPackageDeclaration().map(d -> d.getName().asString()).orElse("");
        List<JaxrsRoot> roots = new ArrayList<>();
        List<Locator> locators = new ArrayList<>();
        List<JaxrsInheritance.Conflict> conflicts = new ArrayList<>();
        List<String> multiDesignator = new ArrayList<>();

        for (ClassOrInterfaceDeclaration type : unit.findAll(ClassOrInterfaceDeclaration.class)) {
            try {
                qualifyType(type, unit, packageName, roots, locators, conflicts, multiDesignator, folder);
            } catch (RuntimeException ex) {
                // FR-023: one malformed type must not lose the other types in its file. Per-TYPE
                // containment, deliberately — a per-FILE catch would discard every sibling type,
                // which is the silent-loss shape this guard exists to prevent.
                continue;
            }
        }
        return new Qualified(roots, locators, conflicts, multiDesignator);
    }

    private static void qualifyType(ClassOrInterfaceDeclaration type, CompilationUnit unit,
            String packageName, List<JaxrsRoot> roots, List<Locator> locators,
            List<JaxrsInheritance.Conflict> conflicts, List<String> multiDesignator, JaxrsPathValue.Folder folder) {
        // NOTE: there is deliberately no `isAnnotationDeclaration()` guard here. An earlier draft had
        // one and it was DEAD: the caller iterates findAll(ClassOrInterfaceDeclaration.class), and an
        // `@interface` parses as an AnnotationDeclaration, which is not a ClassOrInterfaceDeclaration
        // and never reaches this method. A guard that cannot fire reads as protection and provides
        // none. JaxrsMalformedTypeTest pins that an @interface sibling is skipped by the traversal.
        // FR-016: a @RegisterRestClient type is an HTTP CONSUMER, not a server route. It satisfies
        // "root + designator method" exactly, so the exclusion belongs HERE. Applied as a late
        // filter it would let the census predict endpoints the extractor drops — and, worse, if both
        // applied it the totals would match while the populations differed.
        if (JaxrsAnnotations.has(type, JaxrsAnnotations.REGISTER_REST_CLIENT)) {
            return;
        }
        // FR-003: no type-level @Path ⇒ not a root. A designator method on such a type mints nothing
        // in v1. This is also what keeps the FR-010 same-file bound narrow rather than lossy: an
        // impl class carrying no @Path of its own was never a root to begin with.
        Optional<AnnotationExpr> pathAnnotation = JaxrsAnnotations.find(type, JaxrsAnnotations.PATH);
        if (pathAnnotation.isEmpty()) {
            return;
        }
        String typeFqn = qualifiedName(type, packageName);
        JaxrsPathValue typePath = JaxrsAnnotations.valueOf(pathAnnotation.get(), folder);
        List<JaxrsDesignatorMethod> methods = new ArrayList<>();

        for (MethodDeclaration method : type.getMethods()) {
            // FR-010/FR-010b: the method's own annotations win; otherwise a same-file super-type's.
            MethodDeclaration source = method;
            String inheritedFrom = "";
            if (!JaxrsAnnotations.hasAnyJaxrs(method)) {
                Optional<JaxrsInheritance.Inherited> inherited =
                        JaxrsInheritance.resolve(method, type, typeFqn, unit, conflicts, folder);
                if (inherited.isPresent()) {
                    source = inherited.get().declaration();
                    inheritedFrom = inherited.get().declaringTypeName();
                }
            }
            List<String> verbs = designators(source);
            Optional<AnnotationExpr> methodPath = JaxrsAnnotations.find(source, JaxrsAnnotations.PATH);

            if (verbs.isEmpty()) {
                // FR-015: @Path with no designator is a sub-resource locator. Not minted in v1; the
                // static return type may be a lie (§3.4.1 dispatches on the DYNAMIC class), so any
                // future recursion is INFERRED at best. Published here so it can be counted.
                if (methodPath.isPresent()) {
                    locators.add(new Locator(typeFqn, JaxrsInheritance.signature(method),
                            method.getRange().map(r -> r.begin.line).orElse(null)));
                }
                continue;
            }
            if (verbs.size() > 1) {
                // FR-013: stacking designators is a SPECIFICATION ERROR. List them all as written
                // and diagnose; never choose among them.
                multiDesignator.add(typeFqn + "#" + JaxrsInheritance.signature(method));
            }
            // Evidence points at the DECLARING (annotated) method — that is where the fact is
            // written — while identity below belongs to the visited root (FR-010b).
            methods.add(new JaxrsDesignatorMethod(
                    method.getNameAsString(),
                    method.getParameters().stream().map(JaxrsQualification::parameterType).toList(),
                    methodPath.map(annotation -> JaxrsAnnotations.valueOf(annotation, folder)).orElse(null),
                    verbs,
                    inheritedFrom,
                    source.getRange().map(r -> r.begin.line).orElse(null),
                    source.getRange().map(r -> r.end.line).orElse(null)));
        }
        // Every qualifying root is published, including one whose designator methods all resolved
        // away (an FR-010a conflict, or annotations dropped by FR-010's all-or-nothing rule). An
        // earlier draft skipped "unproductive" roots; that made roots() quietly mean something other
        // than its name, and a consumer counting roots would have disagreed with the census for a
        // reason nothing recorded. Zero methods simply contributes zero endpoints.
        roots.add(new JaxrsRoot(typeFqn, typePath,
                type.isInterface() ? JaxrsRoot.Declaration.INTERFACE : JaxrsRoot.Declaration.CLASS,
                type.getRange().map(r -> r.begin.line).orElse(null),
                type.getRange().map(r -> r.end.line).orElse(null),
                methods));
    }

    /** The designators on a method, in source order (FR-002). */
    private static List<String> designators(MethodDeclaration method) {
        List<String> verbs = new ArrayList<>();
        for (AnnotationExpr annotation : method.getAnnotations()) {
            String name = JaxrsAnnotations.simpleName(annotation);
            if (JaxrsAnnotations.DESIGNATORS.contains(name)) {
                verbs.add(name);
            }
        }
        return verbs;
    }

    /**
     * The parameter type as {@code java.method}'s signature spells it — <b>including the varargs
     * ellipsis</b>.
     *
     * <p>The handler bridge matches on {@code java.method:<FQN>#<name>(<paramTypes>)}, and
     * {@code JavaDeclarationArtifactFactory} appends {@code "..."} for a varargs parameter. Without
     * this, {@code read(String... ids)} yields {@code …#read(String)} here against
     * {@code …#read(String...)} there, the ids never match, and
     * {@code JaxrsHandlerLinkExtractor} skips the bridge with no diagnostic — a route with no
     * reachable handler and nothing saying why. It cost zero endpoints on the eleven measured
     * corpora, which is precisely what makes it the kind of latent defect a corpus run cannot find.
     *
     * <p>{@code JaxrsInheritance.signature} delegates here rather than carrying a second copy: the
     * varargs fix originally had to be applied in two places, only one of which had a test.
     */
    static String parameterType(com.github.javaparser.ast.body.Parameter parameter) {
        return parameter.getType().asString() + (parameter.isVarArgs() ? "..." : "");
    }

    static String qualifiedName(ClassOrInterfaceDeclaration type, String packageName) {
        List<String> names = new ArrayList<>();
        Node current = type;
        while (current instanceof ClassOrInterfaceDeclaration declaration) {
            names.add(0, declaration.getNameAsString());
            Optional<Node> parent = declaration.getParentNode();
            if (parent.isEmpty() || !(parent.get() instanceof ClassOrInterfaceDeclaration)) {
                break;
            }
            current = parent.get();
        }
        String joined = String.join(".", names);
        return packageName.isBlank() ? joined : packageName + "." + joined;
    }
}
