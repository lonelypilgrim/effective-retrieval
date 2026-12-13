package io.effective.retrieval.plugin.spring;

import com.github.javaparser.ast.expr.AnnotationExpr;
import com.github.javaparser.ast.expr.ArrayInitializerExpr;
import com.github.javaparser.ast.expr.Expression;
import com.github.javaparser.ast.expr.MemberValuePair;
import com.github.javaparser.ast.expr.NormalAnnotationExpr;
import com.github.javaparser.ast.expr.SingleMemberAnnotationExpr;
import java.util.ArrayList;
import java.util.List;

final class SpringBeanNameResolver {
    private SpringBeanNameResolver() {
    }

    static String defaultName(String simpleName) {
        if (simpleName == null || simpleName.isBlank()) {
            throw new IllegalArgumentException("simpleName is required");
        }
        if (simpleName.length() > 1
                && Character.isUpperCase(simpleName.charAt(0))
                && Character.isUpperCase(simpleName.charAt(1))) {
            return simpleName;
        }
        return Character.toLowerCase(simpleName.charAt(0)) + simpleName.substring(1);
    }

    static BeanNames fromStereotype(AnnotationExpr annotation, String simpleName) {
        // Feature 486 (FR-006a): List.of, never new NodeList<>(annotation). A NodeList re-parents its
        // element, which detached the annotation from its type in the parse service's cached tree.
        BeanNames names = fromAnnotations(List.of(annotation), simpleName);
        // Spring's annotation bean name generator requires text before accepting a supplied name.
        return names.canonicalName().isBlank() ? new BeanNames(defaultName(simpleName), List.of()) : names;
    }

    static BeanNames fromAnnotations(List<? extends AnnotationExpr> annotations, String fallbackName) {
        for (AnnotationExpr annotation : annotations) {
            List<String> explicit = explicitNames(annotation);
            if (!explicit.isEmpty()) {
                return new BeanNames(explicit.getFirst(), explicit.subList(1, explicit.size()));
            }
        }
        return new BeanNames(defaultName(fallbackName), List.of());
    }

    private static List<String> explicitNames(AnnotationExpr annotation) {
        if (annotation instanceof SingleMemberAnnotationExpr singleMember) {
            return stringValues(singleMember.getMemberValue());
        }
        if (annotation instanceof NormalAnnotationExpr normal) {
            for (String member : List.of("value", "name")) {
                for (MemberValuePair pair : normal.getPairs()) {
                    if (member.equals(pair.getNameAsString())) {
                        List<String> values = stringValues(pair.getValue());
                        if (!values.isEmpty()) {
                            return values;
                        }
                    }
                }
            }
        }
        return List.of();
    }

    private static List<String> stringValues(Expression expression) {
        if (expression.isStringLiteralExpr()) {
            return List.of(expression.asStringLiteralExpr().asString());
        }
        if (expression instanceof ArrayInitializerExpr array) {
            List<String> values = new ArrayList<>();
            for (Expression value : array.getValues()) {
                if (value.isStringLiteralExpr()) {
                    values.add(value.asStringLiteralExpr().asString());
                }
            }
            return values;
        }
        return List.of();
    }

    record BeanNames(String canonicalName, List<String> aliases) {
        BeanNames {
            aliases = List.copyOf(aliases == null ? List.of() : aliases);
        }
    }
}
