package io.effective.retrieval.plugin.jaxrs;

import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.body.AnnotationDeclaration;
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration;
import com.github.javaparser.ast.expr.AnnotationExpr;
import com.github.javaparser.ast.expr.SingleMemberAnnotationExpr;
import com.github.javaparser.ast.expr.StringLiteralExpr;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Feature 350 — <b>census-only</b> detectors. Nothing here is on any minting path, and that is the
 * point: these measure populations production deliberately does not model, so the boundary between
 * "measured" and "minted" stays visible instead of blurring into a second implementation.
 *
 * <p>Sub-resource locators are deliberately NOT here — {@link JaxrsQualification} owns that
 * definition and the census calls {@code qualified.locators()}. Re-deriving it here would be the
 * feature-349 census defect exactly.
 */
final class JaxrsCensusDetectors {

    private JaxrsCensusDetectors() {
    }

    /**
     * {@code @interface} declarations meta-annotated {@code @HttpMethod} → the wire verb.
     *
     * <p>Census-only by FR-013a: recognising these at mint time would mean deriving one file's
     * artifact from another's, forfeiting {@code PER_FILE_SAFE}. This detector produces the number
     * that decision rests on.
     */
    static Map<String, String> customDesignatorDeclarations(CompilationUnit unit) {
        Map<String, String> declarations = new LinkedHashMap<>();
        for (AnnotationDeclaration declaration : unit.findAll(AnnotationDeclaration.class)) {
            for (AnnotationExpr annotation : declaration.getAnnotations()) {
                if (!"HttpMethod".equals(JaxrsAnnotations.simpleName(annotation))) {
                    continue;
                }
                String verb = declaration.getNameAsString();
                if (annotation instanceof SingleMemberAnnotationExpr single
                        && single.getMemberValue() instanceof StringLiteralExpr literal) {
                    verb = literal.asString();
                }
                declarations.put(declaration.getNameAsString(), verb);
            }
        }
        return declarations;
    }

    /** Usage sites of the custom designators, counted only inside types that carry a JAX-RS @Path. */
    static int customDesignatorUsages(List<CompilationUnit> units, Collection<String> names) {
        if (names.isEmpty()) {
            return 0;
        }
        int usages = 0;
        for (CompilationUnit unit : units) {
            for (ClassOrInterfaceDeclaration type : unit.findAll(ClassOrInterfaceDeclaration.class)) {
                if (!JaxrsAnnotations.has(type, JaxrsAnnotations.PATH)) {
                    continue;
                }
                for (var method : type.getMethods()) {
                    for (AnnotationExpr annotation : method.getAnnotations()) {
                        if (names.contains(JaxrsAnnotations.simpleName(annotation))) {
                            usages++;
                        }
                    }
                }
            }
        }
        return usages;
    }

    static int applicationPathCount(CompilationUnit unit) {
        return (int) unit.findAll(ClassOrInterfaceDeclaration.class).stream()
                .filter(t -> JaxrsAnnotations.has(t, JaxrsAnnotations.APPLICATION_PATH))
                .count();
    }

    static int nonDerivableApplicationPathCount(CompilationUnit unit) {
        return (int) unit.findAll(ClassOrInterfaceDeclaration.class).stream()
                .map(t -> JaxrsAnnotations.find(t, JaxrsAnnotations.APPLICATION_PATH))
                .filter(java.util.Optional::isPresent)
                .map(java.util.Optional::get)
                .map(JaxrsAnnotations::valueOf)
                .filter(v -> !v.derivable())
                .count();
    }

    /**
     * Roots that would gain a designator method if inheritance crossed a file boundary — the
     * published cost of the {@code PER_FILE_SAFE} bound in {@link JaxrsInheritance}.
     *
     * <p>Counts a root whose declared super-types are ALL absent from this compilation unit and
     * which has at least one method carrying no JAX-RS annotation of its own. That is an upper
     * bound, not a claim: the absent super-type may declare nothing relevant. It is reported as an
     * upper bound so nobody reads it as "this many endpoints were lost".
     */
    static int crossFileInheritanceCandidates(CompilationUnit unit) {
        int candidates = 0;
        for (ClassOrInterfaceDeclaration type : unit.findAll(ClassOrInterfaceDeclaration.class)) {
            if (!JaxrsAnnotations.has(type, JaxrsAnnotations.PATH)) {
                continue;
            }
            List<String> superTypeNames = new java.util.ArrayList<>();
            type.getExtendedTypes().forEach(t -> superTypeNames.add(t.getNameAsString()));
            type.getImplementedTypes().forEach(t -> superTypeNames.add(t.getNameAsString()));
            if (superTypeNames.isEmpty()) {
                continue;
            }
            boolean anySuperTypeInThisFile = unit.findAll(ClassOrInterfaceDeclaration.class).stream()
                    .anyMatch(c -> superTypeNames.contains(c.getNameAsString()));
            if (anySuperTypeInThisFile) {
                continue;
            }
            boolean hasUnannotatedMethod = type.getMethods().stream()
                    .anyMatch(m -> !JaxrsAnnotations.hasAnyJaxrs(m));
            if (hasUnannotatedMethod) {
                candidates++;
            }
        }
        return candidates;
    }
}
