package io.effective.retrieval.plugin.jaxrs;

import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration;
import com.github.javaparser.ast.body.MethodDeclaration;
import com.github.javaparser.ast.type.ClassOrInterfaceType;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Feature 350 (FR-009, FR-010, FR-010a, FR-010b) — JAX-RS §3.6 annotation inheritance.
 *
 * <p>The specification's rule, exactly:
 * <ul>
 *   <li>Annotations on a super-class or implemented interface <em>method</em> are inherited by the
 *       implementing method <b>only if</b> that method <b>and all of its parameters</b> carry no
 *       JAX-RS annotations of their own. A lone {@code @Produces} on the implementing method drops
 *       an inherited {@code @GET} entirely.</li>
 *   <li>A super-class declaration takes precedence over an implemented interface.</li>
 *   <li>Type-level annotations — including {@code @Path} — are <b>never</b> inherited. §3.6:
 *       "inheritance of class or interface annotations is not supported."</li>
 *   <li>Conflicts between two implemented interfaces are implementation-specific, so this feature
 *       refuses and diagnoses rather than picking one (FR-010a).</li>
 * </ul>
 *
 * <p><b>Resolution is bounded to the declaring {@link CompilationUnit}, and that bound is a
 * consequence of {@code PER_FILE_SAFE}, not a shortcut.</b> Reading a super-type declared in another
 * file to decide whether to mint <em>this</em> file's artifact is precisely the cross-file
 * derivation the incremental capability forbids: file X's cached artifact would go stale when file Y
 * changed, silently, with nothing failing.
 *
 * <p><b>The bound is narrow rather than vacuous, and the reason is FR-003.</b> A type with no
 * type-level {@code @Path} of its own is not a root at all, so the common cross-file shape — an impl
 * class in file B implementing an annotated interface in file A — is already excluded one rule
 * earlier. Syncope, whose API is 61 annotated interfaces, is unaffected: those interfaces are
 * themselves roots and are minted directly. The census publishes how many roots would gain a method
 * under cross-file inheritance, so what the bound gives up is a number rather than an assurance.
 */
final class JaxrsInheritance {

    /** One method's inherited annotations, or the refusal that says two interfaces disagreed. */
    record Inherited(MethodDeclaration declaration, String declaringTypeName) {
    }

    /**
     * FR-010a: two same-file interfaces declared <b>conflicting</b> annotations for one method.
     *
     * <p>Carries the implementing type as well as the signature, because a diagnostic naming only
     * {@code read()} is not actionable in a file that declares several types.
     */
    record Conflict(String implementingTypeFqn, String methodSignature, List<String> declaringTypeNames) {
    }

    private JaxrsInheritance() {
    }

    /**
     * Resolves the annotation source for {@code method}.
     *
     * @return empty when the method carries its own JAX-RS annotations (it is its own source), or
     *         when nothing in the same compilation unit declares it
     */
    static Optional<Inherited> resolve(MethodDeclaration method, ClassOrInterfaceDeclaration owner,
            String owningTypeFqn, CompilationUnit unit, List<Conflict> conflicts, JaxrsPathValue.Folder folder) {
        // FR-010: the method inherits ONLY when it and all of its parameters carry zero JAX-RS
        // annotations. A single @Produces is enough to drop everything inherited.
        //
        // The method's OWN annotations are checked by the caller, which only reaches this method when
        // `!hasAnyJaxrs(method)`. Re-checking here read as belt-and-braces and could not fire — the
        // same dead-guard shape `JaxrsQualification` documents having removed. What is checked here
        // is the half §3.6 makes easy to forget: the PARAMETERS.
        for (var parameter : method.getParameters()) {
            if (JaxrsAnnotations.hasAnyJaxrs(parameter)) {
                return Optional.empty();
            }
        }
        Map<String, MethodDeclaration> fromSuperClass = new LinkedHashMap<>();
        Map<String, MethodDeclaration> fromInterfaces = new LinkedHashMap<>();
        // `extends` on an INTERFACE names INTERFACES, not a super-class. Filing them under
        // fromSuperClass would give them super-class precedence — "first one wins, a conflict is
        // impossible" — and an interface root extending two disagreeing interfaces would silently
        // publish one of their routes. That is exactly the guess FR-010a forbids, on the declaration
        // shape this feature went out of its way to support (Syncope: 61 interface roots, 3 class
        // roots). A class may extend only one type, so for a class this split changes nothing.
        if (owner.isInterface()) {
            collect(owner.getExtendedTypes(), unit, method, fromInterfaces);
        } else {
            collect(owner.getExtendedTypes(), unit, method, fromSuperClass);
        }
        collect(owner.getImplementedTypes(), unit, method, fromInterfaces);

        // §3.6: a super-class declaration beats an implemented interface, so a super-class hit ends
        // the search and an interface conflict below it is not a conflict at all.
        if (!fromSuperClass.isEmpty()) {
            var entry = fromSuperClass.entrySet().iterator().next();
            return Optional.of(new Inherited(entry.getValue(), entry.getKey()));
        }
        if (fromInterfaces.isEmpty()) {
            return Optional.empty();
        }
        if (fromInterfaces.size() > 1 && !allDeclareTheSameAnnotations(fromInterfaces.values(), folder)) {
            // FR-010a: implementation-specific per §3.6. Refuse and name every conflicting type;
            // never pick one.
            conflicts.add(new Conflict(owningTypeFqn, signature(method),
                    List.copyOf(fromInterfaces.keySet())));
            return Optional.empty();
        }
        var entry = fromInterfaces.entrySet().iterator().next();
        return Optional.of(new Inherited(entry.getValue(), entry.getKey()));
    }

    /**
     * FR-010a says two interfaces <b>conflict</b>, not merely that two of them declare the method.
     * Two declarations that agree on <em>everything this plugin publishes</em> — the designators and
     * the resolved {@code @Path} — leave nothing to refuse: whichever the runtime picks, the route
     * and verb in the graph are the same. Refusing there would drop a fully determined endpoint and
     * diagnose a disagreement that does not exist.
     *
     * <p>Deliberately NOT "every conforming runtime resolves them the same way": two declarations
     * differing only in {@code @Produces} may well be dispatched differently, and this comparison
     * ignores that. It is sound because {@code jaxrs.endpoint} carries no {@code produces} field —
     * the difference is invisible in everything the graph asserts. Add such a field and this
     * comparison must widen with it.
     */
    private static boolean allDeclareTheSameAnnotations(java.util.Collection<MethodDeclaration> declarations,
            JaxrsPathValue.Folder folder) {
        java.util.Set<String> shapes = new java.util.LinkedHashSet<>();
        for (MethodDeclaration declaration : declarations) {
            shapes.add(jaxrsShapeOf(declaration, folder));
        }
        return shapes.size() == 1;
    }

    /**
     * The method's JAX-RS annotations, canonicalised — designators by name, {@code @Path} by its
     * <em>resolved value</em>.
     *
     * <p>Comparing raw {@code toString()} over ALL annotations was wrong in two directions that were
     * both reproduced. It made {@code @Deprecated @GET @Path("/a")} disagree with
     * {@code @GET @Path("/a")} — an unrelated annotation is not a JAX-RS disagreement — and it made
     * {@code @Path(value = "/a")} disagree with {@code @Path("/a")}, which are the same declaration
     * written two legal ways. Both spuriously refused a fully-determined endpoint and emitted a
     * conflict diagnostic naming a disagreement that does not exist.
     */
    private static String jaxrsShapeOf(MethodDeclaration declaration, JaxrsPathValue.Folder folder) {
        List<String> parts = new ArrayList<>();
        for (var annotation : declaration.getAnnotations()) {
            String name = JaxrsAnnotations.simpleName(annotation);
            if (JaxrsAnnotations.DESIGNATORS.contains(name)) {
                parts.add(name);
            } else if (JaxrsAnnotations.PATH.equals(name)) {
                // Feature 517: folded values compare by what they mean, so two interfaces writing
                // different constants of the same value are not a dispute.
                JaxrsPathValue value = JaxrsAnnotations.valueOf(annotation, folder);
                parts.add("Path=" + (value instanceof JaxrsPathValue.Literal literal
                        ? String.join(",", literal.templates())
                        : "?" + ((JaxrsPathValue.NotDerivable) value).asWritten()));
            }
            // Everything else — @Produces, @Consumes, @Deprecated, @Override — is deliberately NOT
            // part of the comparison. FR-010a asks whether the two declarations disagree about the
            // ROUTE, not whether their annotation lists are textually identical.
        }
        java.util.Collections.sort(parts);
        return String.join("|", parts);
    }

    private static void collect(List<ClassOrInterfaceType> superTypes, CompilationUnit unit,
            MethodDeclaration method, Map<String, MethodDeclaration> into) {
        for (ClassOrInterfaceType superType : superTypes) {
            String name = superType.getNameAsString();
            // Same-compilation-unit only — see the class javadoc.
            for (ClassOrInterfaceDeclaration candidate : unit.findAll(ClassOrInterfaceDeclaration.class)) {
                if (!candidate.getNameAsString().equals(name)) {
                    continue;
                }
                for (MethodDeclaration declared : candidate.getMethods()) {
                    if (signature(declared).equals(signature(method))
                            && JaxrsAnnotations.hasAnyJaxrs(declared)) {
                        into.put(name, declared);
                    }
                }
            }
        }
    }

    /**
     * Delegates to {@link JaxrsQualification#parameterType} so there is exactly ONE spelling of a
     * parameter type in this plugin.
     *
     * <p>This was two implementations, and the varargs fix had to be applied to both. That is the
     * duplicated-rule shape {@code JaxrsQualification}'s own javadoc calls out — and it bit
     * immediately: only one of the two copies got a test, so reverting this one left every test in
     * the feature green while the diagnostics named a different signature than the artifact ids, in
     * the same run.
     */
    static String signature(MethodDeclaration method) {
        List<String> params = new ArrayList<>();
        method.getParameters().forEach(p -> params.add(JaxrsQualification.parameterType(p)));
        return method.getNameAsString() + "(" + String.join(",", params) + ")";
    }
}
